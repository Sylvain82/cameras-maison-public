package fr.maison.cameras

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.IOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import javax.net.SocketFactory
import kotlin.concurrent.thread

/**
 * Relais RTSP local (127.0.0.1) entre le lecteur et la caméra.
 *
 * Sans identifiants, les EZVIZ répondent « 404 Not Found » (avec un en-tête
 * WWW-Authenticate) au lieu de « 401 Unauthorized ». Media3 n'envoie le code
 * qu'après un 401 : il abandonne donc avant de s'authentifier. Ce relais
 * transforme ces réponses en 401 ; tout le reste (dont la vidéo, entrelacée
 * dans la même connexion TCP) passe sans modification.
 */
class RtspAuthProxy(
    private val host: String,
    private val port: Int,
    private val user: String = "",
    private val code: String = "",
) : Closeable {
    private val server = ServerSocket(0, 4, InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)))
    private val sockets: MutableSet<Socket> = Collections.synchronizedSet(mutableSetOf())

    @Volatile
    private var closed = false

    val localPort: Int get() = server.localPort

    /** Fabrique de sockets qui redirige toute connexion du lecteur vers ce relais. */
    val socketFactory: SocketFactory = object : SocketFactory() {
        private fun relay() = Socket(server.inetAddress, server.localPort)
        override fun createSocket(host: String?, port: Int) = relay()
        override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int) = relay()
        override fun createSocket(host: InetAddress?, port: Int) = relay()
        override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int) = relay()
    }

    init {
        thread(isDaemon = true, name = "rtsp-proxy-$host") {
            while (!closed) {
                val client = try {
                    server.accept()
                } catch (e: IOException) {
                    break
                }
                thread(isDaemon = true) { handle(client) }
            }
        }
    }

    private fun handle(client: Socket) {
        val camera = Socket()
        sockets += client
        sockets += camera
        try {
            camera.connect(InetSocketAddress(host, port), 8_000)
            camera.tcpNoDelay = true
            client.tcpNoDelay = true
            // Requêtes du lecteur → caméra : copiées telles quelles.
            thread(isDaemon = true) {
                try {
                    client.getInputStream().copyTo(camera.getOutputStream())
                } catch (_: IOException) {
                } finally {
                    closeQuietly(client, camera)
                }
            }
            // Réponses et vidéo caméra → lecteur.
            pipeResponses(
                DataInputStream(BufferedInputStream(camera.getInputStream(), 64 * 1024)),
                BufferedOutputStream(client.getOutputStream(), 64 * 1024),
            )
        } catch (_: IOException) {
        } finally {
            closeQuietly(client, camera)
        }
    }

    private fun pipeResponses(input: DataInputStream, out: OutputStream) {
        var h265Pt = -1 // type de charge RTP de la vidéo H.265, s'il y en a une
        var fuType = -1 // type NAL du fragment H.265 en cours
        while (true) {
            val first = input.read()
            if (first < 0) return
            if (first == '$'.code) {
                // Paquet RTP/RTCP entrelacé : '$', canal, longueur sur 2 octets, données.
                val channel = input.readUnsignedByte()
                val length = input.readUnsignedShort()
                val data = ByteArray(length)
                input.readFully(data)
                if (h265Pt >= 0 && channel % 2 == 0 && length > 14 && (data[1].toInt() and 0x7F) == h265Pt) {
                    fuType = fixH265Fragment(data, fuType)
                }
                out.write(first)
                out.write(channel)
                out.write(length shr 8)
                out.write(length and 0xFF)
                out.write(data)
            } else {
                val head = readHead(first, input)
                val text = String(head, Charsets.ISO_8859_1)
                val contentLength = Regex("(?im)^Content-Length:\\s*(\\d+)")
                    .find(text)?.groupValues?.get(1)?.toInt() ?: 0
                val body = ByteArray(contentLength)
                input.readFully(body)
                var newText = text
                if (text.startsWith("RTSP/1.0 404") && text.contains("WWW-Authenticate", ignoreCase = true)) {
                    newText = text.replaceFirst(Regex("^RTSP/1.0 404[^\r\n]*"), "RTSP/1.0 401 Unauthorized")
                }
                var newBody = body
                // Annonce H.265 incomplète (EZVIZ…) : on ajoute les paramètres de décodage manquants.
                if (body.isNotEmpty() && text.contains("application/sdp", ignoreCase = true)) {
                    val sdp = String(body, Charsets.ISO_8859_1)
                    h265Pt = Regex("(?m)^a=rtpmap:(\\d+) H265/").find(sdp)?.groupValues?.get(1)?.toInt() ?: -1
                    val fixedSdp = H265Fix.fixSdp(sdp, host, port, user, code)
                    if (fixedSdp != sdp) {
                        newBody = fixedSdp.toByteArray(Charsets.ISO_8859_1)
                        newText = newText.replaceFirst(
                            Regex("(?im)^Content-Length:\\s*\\d+"), "Content-Length: ${newBody.size}",
                        )
                    }
                }
                out.write(if (newText === text) head else newText.toByteArray(Charsets.ISO_8859_1))
                out.write(newBody)
            }
            if (input.available() == 0) out.flush()
        }
    }

    /**
     * Fragments H.265 (FU, type 49) : certaines caméras (EZVIZ C8C) ne remettent le bon type
     * d'image que dans le premier fragment. On recopie ce type dans les fragments suivants,
     * comme l'exige la norme (RFC 7798). Renvoie le type du fragment en cours.
     */
    private fun fixH265Fragment(pkt: ByteArray, currentType: Int): Int {
        var hl = 12 + 4 * (pkt[0].toInt() and 0x0F)
        if (pkt[0].toInt() and 0x10 != 0 && pkt.size > hl + 4) { // extension d'en-tête RTP
            hl += 4 + 4 * (((pkt[hl + 2].toInt() and 0xFF) shl 8) or (pkt[hl + 3].toInt() and 0xFF))
        }
        if (pkt.size < hl + 3) return currentType
        if (((pkt[hl].toInt() shr 1) and 0x3F) != 49) return currentType
        val fu = pkt[hl + 2].toInt() and 0xFF
        val start = fu and 0x80 != 0
        if (start) return fu and 0x3F
        if (currentType >= 0) pkt[hl + 2] = ((fu and 0x40) or currentType).toByte()
        return if (fu and 0x40 != 0) -1 else currentType
    }

    /** Lit l'en-tête d'une réponse RTSP jusqu'à la ligne vide incluse. */
    private fun readHead(first: Int, input: DataInputStream): ByteArray {
        val buf = ByteArrayOutputStream(512)
        buf.write(first)
        var last4 = first
        while (true) {
            val b = input.read()
            if (b < 0) throw IOException("Fin de flux dans un en-tête RTSP")
            buf.write(b)
            last4 = (last4 shl 8) or b
            if (last4 == 0x0D0A0D0A) return buf.toByteArray()
            if (buf.size() > 64 * 1024) throw IOException("En-tête RTSP trop long")
        }
    }

    private fun closeQuietly(vararg s: Socket) {
        s.forEach {
            try {
                it.close()
            } catch (_: IOException) {
            }
            sockets -= it
        }
    }

    override fun close() {
        closed = true
        try {
            server.close()
        } catch (_: IOException) {
        }
        synchronized(sockets) { sockets.toList() }.forEach {
            try {
                it.close()
            } catch (_: IOException) {
            }
        }
        sockets.clear()
    }
}
