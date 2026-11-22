package fr.maison.cameras

import android.util.Base64
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * Corrige l'annonce (SDP) des flux H.265 de certaines caméras (EZVIZ C8C…).
 *
 * Elles annoncent leurs paramètres de décodage sous le nom H.264 « sprop-parameter-sets »
 * et oublient le VPS, alors que le lecteur Android exige « sprop-vps / sprop-sps / sprop-pps ».
 * Ces paramètres circulent dans la vidéo : on ouvre une courte session à part pour les
 * capturer (une seule fois par flux, ensuite gardés en mémoire), puis on réécrit le SDP.
 */
object H265Fix {
    private data class Params(val vps: String, val sps: String, val pps: String)

    private val cache = ConcurrentHashMap<String, Params>()

    /** Renvoie le SDP corrigé, ou le SDP d'origine si rien à faire ou en cas d'échec. */
    fun fixSdp(sdp: String, host: String, port: Int, user: String, code: String): String {
        val rtpmap = Regex("(?m)^a=rtpmap:(\\d+) H265/").find(sdp) ?: return sdp
        val pt = rtpmap.groupValues[1]
        val fmtp = Regex("(?m)^a=fmtp:$pt [^\\r\\n]*").find(sdp)
        if (fmtp != null && fmtp.value.contains("sprop-vps")) return sdp

        val sessionPart = sdp.substringBefore("\nm=")
        val baseUrl = Regex("(?m)^a=control:(rtsp://\\S+)").find(sessionPart)?.groupValues?.get(1)?.trimEnd('/')
            ?: return sdp
        // Section média de la vidéo : du « m= » qui précède le rtpmap jusqu'au « m= » suivant.
        val mStart = sdp.lastIndexOf("\nm=", rtpmap.range.first)
        val mEnd = sdp.indexOf("\nm=", rtpmap.range.first).let { if (it < 0) sdp.length else it }
        val ctl = Regex("(?m)^a=control:(\\S+)").find(sdp.substring(mStart.coerceAtLeast(0), mEnd))
            ?.groupValues?.get(1) ?: return sdp
        val trackUrl = if (ctl.startsWith("rtsp://")) ctl else "$baseUrl/$ctl"

        val params = cache[baseUrl] ?: runCatching { probe(host, port, user, code, baseUrl, trackUrl) }
            .getOrNull()?.also { cache[baseUrl] = it } ?: return sdp

        val newFmtp = "a=fmtp:$pt sprop-vps=${params.vps};sprop-sps=${params.sps};sprop-pps=${params.pps}"
        return if (fmtp != null) {
            sdp.replaceRange(fmtp.range, newFmtp)
        } else {
            val lineEnd = sdp.indexOf('\n', rtpmap.range.last).let { if (it < 0) sdp.length else it + 1 }
            sdp.substring(0, lineEnd) + newFmtp + "\r\n" + sdp.substring(lineEnd)
        }
    }

    // ---------- Petite session RTSP pour capturer VPS / SPS / PPS ----------

    private fun md5(s: String) = MessageDigest.getInstance("MD5").digest(s.toByteArray())
        .joinToString("") { "%02x".format(it) }

    private fun probe(host: String, port: Int, user: String, code: String, base: String, track: String): Params {
        Socket().use { sock ->
            sock.connect(InetSocketAddress(host, port), 5_000)
            sock.soTimeout = 6_000
            val input = DataInputStream(BufferedInputStream(sock.getInputStream(), 64 * 1024))
            val out = sock.getOutputStream()
            var cseq = 0
            var realm: String? = null
            var nonce: String? = null

            fun readResponse(): Pair<String, String> {
                val head = ByteArrayOutputStream()
                var last4 = 0
                while (true) {
                    val b = input.read()
                    if (b < 0) throw IOException("fin de flux")
                    if (head.size() == 0 && b == '$'.code) { // paquet entrelacé avant la réponse
                        input.readUnsignedByte(); input.skipBytes(input.readUnsignedShort()); continue
                    }
                    head.write(b)
                    last4 = (last4 shl 8) or b
                    if (last4 == 0x0D0A0D0A) break
                }
                val h = head.toString(Charsets.ISO_8859_1.name())
                val len = Regex("(?im)^Content-Length:\\s*(\\d+)").find(h)?.groupValues?.get(1)?.toInt() ?: 0
                val body = ByteArray(len).also { input.readFully(it) }
                return h to String(body, Charsets.ISO_8859_1)
            }

            fun request(method: String, uri: String, extra: String = ""): String {
                repeat(2) {
                    cseq++
                    val auth = if (realm != null) {
                        val r = md5("${md5("$user:$realm:$code")}:$nonce:${md5("$method:$uri")}")
                        "Authorization: Digest username=\"$user\", realm=\"$realm\", nonce=\"$nonce\", uri=\"$uri\", response=\"$r\"\r\n"
                    } else ""
                    out.write("$method $uri RTSP/1.0\r\nCSeq: $cseq\r\n$auth$extra\r\n".toByteArray())
                    out.flush()
                    val (h, _) = readResponse()
                    val status = h.substringBefore("\r\n")
                    if ((status.contains(" 401") || status.contains(" 404")) && realm == null &&
                        h.contains("WWW-Authenticate", ignoreCase = true)
                    ) {
                        realm = Regex("realm=\"([^\"]+)\"").find(h)?.groupValues?.get(1)
                        nonce = Regex("nonce=\"([^\"]+)\"").find(h)?.groupValues?.get(1)
                        return@repeat
                    }
                    if (!status.contains(" 200")) throw IOException(status)
                    return h
                }
                throw IOException("authentification refusée")
            }

            request("DESCRIBE", base, "Accept: application/sdp\r\n")
            val setup = request("SETUP", track, "Transport: RTP/AVP/TCP;unicast;interleaved=0-1\r\n")
            val session = Regex("(?im)^Session:\\s*([^;\\r\\n]+)").find(setup)?.groupValues?.get(1)?.trim()
                ?: throw IOException("pas de session")
            request("PLAY", base, "Session: $session\r\nRange: npt=0.000-\r\n")

            val found = HashMap<Int, ByteArray>()
            val deadline = System.currentTimeMillis() + 6_000
            while (found.size < 3 && System.currentTimeMillis() < deadline) {
                val b = input.read()
                if (b < 0) break
                if (b != '$'.code) continue
                val channel = input.readUnsignedByte()
                val pkt = ByteArray(input.readUnsignedShort()).also { input.readFully(it) }
                if (channel != 0 || pkt.size < 14) continue
                val payload = pkt.copyOfRange(12 + 4 * (pkt[0].toInt() and 0x0F), pkt.size)
                val type = (payload[0].toInt() shr 1) and 0x3F
                val nals = mutableListOf<ByteArray>()
                if (type == 48) { // paquet d'agrégation
                    var i = 2
                    while (i + 2 <= payload.size) {
                        val n = ((payload[i].toInt() and 0xFF) shl 8) or (payload[i + 1].toInt() and 0xFF)
                        if (i + 2 + n > payload.size) break
                        nals += payload.copyOfRange(i + 2, i + 2 + n)
                        i += 2 + n
                    }
                } else {
                    nals += payload
                }
                for (nal in nals) {
                    val t = (nal[0].toInt() shr 1) and 0x3F
                    if (t in 32..34 && t !in found) found[t] = nal
                }
            }
            runCatching { request("TEARDOWN", base, "Session: $session\r\n") }
            if (found.size < 3) throw IOException("paramètres H.265 introuvables")
            fun b64(t: Int) = Base64.encodeToString(found[t], Base64.NO_WRAP)
            return Params(b64(32), b64(33), b64(34))
        }
    }
}
