package fr.maison.cameras

import android.util.Base64
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

/**
 * Traducteur vidéo pour les interphones « HiIpcam » (TMEZON, puces HiSilicon hi3510).
 *
 * Ces appareils n'ont pas de RTSP, mais cachent un flux vidéo sur leur port web
 * (`/livestream/11` principal, `/livestream/12` léger), dans un format maison :
 * chaque paquet contient une image H.264 entière, avec ses codes de début.
 *
 * Ce relais local se présente au lecteur Android comme une caméra RTSP ordinaire
 * (rtsp://127.0.0.1:port/live) et redécoupe la vidéo en paquets RTP standard (RFC 6184).
 * Le son (G.711) est ignoré.
 */
class HiIpcamBridge(
    private val host: String,
    private val port: Int,
    private val path: String,
    private val user: String,
    private val code: String,
) : Closeable {
    private val server = ServerSocket(0, 2, InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)))

    @Volatile
    private var closed = false
    private val open = mutableSetOf<Socket>()

    val url: String get() = "rtsp://127.0.0.1:${server.localPort}/live"

    init {
        thread(isDaemon = true, name = "hiipcam-bridge") {
            while (!closed) {
                val client = try {
                    server.accept()
                } catch (e: IOException) {
                    break
                }
                thread(isDaemon = true) { serve(client) }
            }
        }
    }

    override fun close() {
        closed = true
        runCatching { server.close() }
        synchronized(open) { open.toList() }.forEach { runCatching { it.close() } }
    }

    private fun track(s: Socket) = synchronized(open) { open += s }

    // ---------- Côté interphone ----------

    /** Connexion au flux maison de l'interphone ; renvoie le flux positionné sur les paquets vidéo. */
    private fun openSource(): Pair<Socket, DataInputStream> {
        val sock = Socket()
        track(sock)
        sock.connect(InetSocketAddress(host, port), 5_000)
        sock.soTimeout = 10_000
        val body = "Cseq: 1\r\nTransport: RTP/AVP/TCP;unicast;interleaved=0-1\r\n\r\n"
        val req = "GET $path?action=play&media=video_audio_data HTTP/1.1\r\n" +
            "User-Agent: HiIpcam/V100R003 VodClient/1.0.0\r\nConnection: Keep-Alive\r\n" +
            "Cache-Control: no-cache\r\nAuthorization: $user $code\r\n" +
            "Content-Length: ${body.length}\r\n\r\n$body"
        sock.getOutputStream().apply { write(req.toByteArray()); flush() }
        val input = DataInputStream(BufferedInputStream(sock.getInputStream(), 256 * 1024))
        val status = readBlock(input)
        if (!status.contains(" 200 ")) {
            sock.close()
            throw IOException(if (status.contains(" 401")) "Mot de passe refusé par l'interphone" else "Flux refusé")
        }
        readBlock(input) // 2e bloc : Session, description des pistes, Transport
        return sock to input
    }

    /** Lit un bloc d'en-têtes texte jusqu'à la ligne vide. */
    private fun readBlock(input: InputStream): String {
        val buf = ByteArrayOutputStream()
        var last4 = 0
        while (true) {
            val b = input.read()
            if (b < 0) throw IOException("Fin du flux")
            buf.write(b)
            last4 = (last4 shl 8) or b
            if (last4 == 0x0D0A0D0A) return buf.toString(Charsets.ISO_8859_1.name())
            if (buf.size() > 16_384) throw IOException("En-tête trop long")
        }
    }

    private class Frame(val timestamp: Long, val nals: List<ByteArray>)

    /** Lit le prochain paquet vidéo (type 96) : `$`, canal, 2 octets réservés, longueur sur 4 octets, RTP. */
    private fun nextVideoFrame(input: DataInputStream): Frame {
        while (true) {
            if (input.readUnsignedByte() != '$'.code) continue
            input.readUnsignedByte()
            input.skipBytes(2)
            val len = input.readInt()
            if (len <= 12 || len > 4_000_000) throw IOException("Paquet invalide")
            val pkt = ByteArray(len).also { input.readFully(it) }
            if ((pkt[1].toInt() and 0x7F) != 96) continue // son ou autre
            val ts = ((pkt[4].toLong() and 0xFF) shl 24) or ((pkt[5].toLong() and 0xFF) shl 16) or
                ((pkt[6].toLong() and 0xFF) shl 8) or (pkt[7].toLong() and 0xFF)
            val hl = 12 + 4 * (pkt[0].toInt() and 0x0F)
            // L'interphone horodate en millisecondes ; la vidéo RTP attend une horloge à 90 kHz.
            return Frame((ts * 90) and 0xFFFFFFFFL, splitAnnexB(pkt, hl))
        }
    }

    /** Découpe un flux H.264 « Annex B » (codes 00 00 01 / 00 00 00 01) en unités NAL. */
    private fun splitAnnexB(b: ByteArray, from: Int): List<ByteArray> {
        val starts = mutableListOf<Pair<Int, Int>>() // (début du code, début de la NAL)
        var i = from
        while (i + 3 <= b.size) {
            if (b[i].toInt() == 0 && b[i + 1].toInt() == 0) {
                if (b[i + 2].toInt() == 1) { starts += i to i + 3; i += 3; continue }
                if (i + 4 <= b.size && b[i + 2].toInt() == 0 && b[i + 3].toInt() == 1) { starts += i to i + 4; i += 4; continue }
            }
            i++
        }
        if (starts.isEmpty()) return listOf(b.copyOfRange(from, b.size))
        return starts.mapIndexed { k, (_, nalStart) ->
            val end = if (k + 1 < starts.size) starts[k + 1].first else b.size
            b.copyOfRange(nalStart, end)
        }.filter { it.isNotEmpty() }
    }

    // ---------- Côté lecteur (petit serveur RTSP) ----------

    private fun serve(client: Socket) {
        track(client)
        var source: Pair<Socket, DataInputStream>? = null
        var firstFrame: Frame? = null
        val out = client.getOutputStream()
        val input = BufferedInputStream(client.getInputStream())
        val session = (10_000_000..99_999_999).random().toString()
        try {
            while (!closed) {
                val req = readBlock(input)
                val firstLine = req.substringBefore("\r\n")
                val method = firstLine.substringBefore(' ')
                val cseq = Regex("(?im)^CSeq:\\s*(\\d+)").find(req)?.groupValues?.get(1) ?: "0"
                val len = Regex("(?im)^Content-Length:\\s*(\\d+)").find(req)?.groupValues?.get(1)?.toInt() ?: 0
                if (len > 0) input.skip(len.toLong())
                when (method) {
                    "OPTIONS" -> reply(out, cseq, "Public: OPTIONS, DESCRIBE, SETUP, PLAY, TEARDOWN, GET_PARAMETER\r\n")
                    "DESCRIBE" -> {
                        // On ouvre le flux et on attend une image clé pour connaître SPS / PPS.
                        val src = openSource().also { source = it }
                        var f = nextVideoFrame(src.second)
                        var guard = 0
                        while (f.nals.none { (it[0].toInt() and 0x1F) == 7 } && guard++ < 200) f = nextVideoFrame(src.second)
                        firstFrame = f
                        val sps = f.nals.firstOrNull { (it[0].toInt() and 0x1F) == 7 } ?: throw IOException("Pas de SPS")
                        val pps = f.nals.firstOrNull { (it[0].toInt() and 0x1F) == 8 } ?: throw IOException("Pas de PPS")
                        val b64 = { a: ByteArray -> Base64.encodeToString(a, Base64.NO_WRAP) }
                        val profile = "%02x%02x%02x".format(sps[1].toInt() and 0xFF, sps[2].toInt() and 0xFF, sps[3].toInt() and 0xFF)
                        val sdp = "v=0\r\no=- 0 0 IN IP4 127.0.0.1\r\ns=Interphone\r\nc=IN IP4 0.0.0.0\r\nt=0 0\r\n" +
                            "a=control:*\r\nm=video 0 RTP/AVP 96\r\na=rtpmap:96 H264/90000\r\n" +
                            "a=fmtp:96 packetization-mode=1;profile-level-id=$profile;" +
                            "sprop-parameter-sets=${b64(sps)},${b64(pps)}\r\na=control:track1\r\n"
                        reply(
                            out, cseq,
                            "Content-Base: $url/\r\nContent-Type: application/sdp\r\nContent-Length: ${sdp.length}\r\n",
                            sdp,
                        )
                    }
                    "SETUP" -> reply(
                        out, cseq,
                        "Transport: RTP/AVP/TCP;unicast;interleaved=0-1\r\nSession: $session;timeout=60\r\n",
                    )
                    "PLAY" -> {
                        val src = source ?: openSource().also { source = it }
                        val f0 = firstFrame ?: nextVideoFrame(src.second)
                        reply(
                            out, cseq,
                            "Session: $session\r\nRange: npt=0.000-\r\n" +
                                "RTP-Info: url=$url/track1;seq=1;rtptime=${f0.timestamp}\r\n",
                        )
                        thread(isDaemon = true, name = "hiipcam-pump") { pump(src.second, f0, out, client) }
                    }
                    "TEARDOWN" -> { reply(out, cseq, "Session: $session\r\n"); break }
                    else -> reply(out, cseq, "Session: $session\r\n") // GET_PARAMETER (maintien de session)…
                }
            }
        } catch (_: IOException) {
        } finally {
            runCatching { client.close() }
            source?.first?.let { runCatching { it.close() } }
        }
    }

    private fun reply(out: OutputStream, cseq: String, headers: String, body: String = "") {
        synchronized(out) {
            out.write("RTSP/1.0 200 OK\r\nCSeq: $cseq\r\n$headers\r\n$body".toByteArray(Charsets.ISO_8859_1))
            out.flush()
        }
    }

    /** Envoie la vidéo au lecteur en paquets RTP H.264 standard, entrelacés sur la connexion RTSP. */
    private fun pump(input: DataInputStream, first: Frame, out: OutputStream, client: Socket) {
        var seq = 1
        val ssrc = 0x48495043 // « HIPC »
        val maxPayload = 1_400

        fun sendRtp(payload: ByteArray, off: Int, len: Int, ts: Long, marker: Boolean, prefix: ByteArray? = null) {
            val total = 12 + (prefix?.size ?: 0) + len
            val p = ByteArray(4 + total)
            p[0] = '$'.code.toByte(); p[1] = 0
            p[2] = (total shr 8).toByte(); p[3] = total.toByte()
            p[4] = 0x80.toByte(); p[5] = ((if (marker) 0x80 else 0) or 96).toByte()
            p[6] = (seq shr 8).toByte(); p[7] = seq.toByte()
            p[8] = (ts shr 24).toByte(); p[9] = (ts shr 16).toByte(); p[10] = (ts shr 8).toByte(); p[11] = ts.toByte()
            p[12] = (ssrc shr 24).toByte(); p[13] = (ssrc shr 16).toByte(); p[14] = (ssrc shr 8).toByte(); p[15] = ssrc.toByte()
            var o = 16
            prefix?.let { System.arraycopy(it, 0, p, o, it.size); o += it.size }
            System.arraycopy(payload, off, p, o, len)
            seq = (seq + 1) and 0xFFFF
            synchronized(out) { out.write(p) }
        }

        fun sendFrame(f: Frame) {
            val nals = f.nals.filter { (it[0].toInt() and 0x1F) != 9 } // délimiteurs inutiles
            nals.forEachIndexed { k, nal ->
                val last = k == nals.lastIndex
                if (nal.size <= maxPayload) {
                    sendRtp(nal, 0, nal.size, f.timestamp, last)
                } else {
                    // Fragmentation FU-A
                    val indicator = ((nal[0].toInt() and 0xE0) or 28).toByte()
                    val type = nal[0].toInt() and 0x1F
                    var off = 1
                    while (off < nal.size) {
                        val n = minOf(maxPayload - 2, nal.size - off)
                        val start = off == 1
                        val end = off + n >= nal.size
                        val fuHeader = ((if (start) 0x80 else 0) or (if (end) 0x40 else 0) or type).toByte()
                        sendRtp(nal, off, n, f.timestamp, last && end, byteArrayOf(indicator, fuHeader))
                        off += n
                    }
                }
            }
            synchronized(out) { out.flush() }
        }

        try {
            sendFrame(first)
            while (!closed && !client.isClosed) sendFrame(nextVideoFrame(input))
        } catch (_: IOException) {
        } finally {
            runCatching { client.close() }
        }
    }
}
