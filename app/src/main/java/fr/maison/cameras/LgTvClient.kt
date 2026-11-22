package fr.maison.cameras

import android.annotation.SuppressLint
import android.content.Context
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.io.DataInputStream
import java.io.IOException
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

data class TvInput(val id: String, val label: String)
data class TvApp(val id: String, val title: String)
data class TvState(
    val on: Boolean,
    val volume: Int?,
    val muted: Boolean,
    val foregroundApp: String?,
    val inputs: List<TvInput>,
    val apps: List<TvApp>,
)

/**
 * Pilotage d'une télé LG webOS sur le réseau local (protocole « SSAP » sur WebSocket chiffré, port 3001),
 * comme l'application LG ThinQ. La première connexion affiche une demande d'autorisation sur la télé ;
 * la clé obtenue est ensuite gardée (chiffrée) pour se reconnecter sans rien demander.
 * Allumage : « Wake-on-LAN » (option « Allumer via le Wi-Fi » à activer sur la télé).
 */
class LgTvClient(context: Context) {
    private val prefs = SecurePrefs.open(context, "lgtv")

    var host: String
        get() = prefs.getString("host", "") ?: ""
        set(v) = prefs.edit().putString("host", v.trim()).apply()
    private var clientKey: String
        get() = prefs.getString("key", "") ?: ""
        set(v) = prefs.edit().putString("key", v).apply()
    private var mac: String
        get() = prefs.getString("mac", "") ?: ""
        set(v) = prefs.edit().putString("mac", v).apply()

    val isPaired get() = host.isNotBlank() && clientKey.isNotBlank()
    fun forget() = prefs.edit().remove("key").apply()

    /** Ouvre une session ; [allowPrompt] = attendre l'acceptation sur la télé (première fois). */
    fun connect(allowPrompt: Boolean = false): Session {
        val s = Session(host)
        try {
            s.register(clientKey.ifBlank { null }, allowPrompt)?.let { clientKey = it }
            // Adresse matérielle, pour pouvoir rallumer la télé plus tard (Wake-on-LAN).
            runCatching {
                val info = s.call("ssap://com.webos.service.connectionmanager/getinfo")
                val m = info.optJSONObject("wiredInfo")?.optString("macAddress")?.takeIf { it.isNotBlank() }
                    ?: info.optJSONObject("wifiInfo")?.optString("macAddress")?.takeIf { it.isNotBlank() }
                if (m != null) mac = m
            }
            return s
        } catch (e: Exception) {
            s.close()
            throw e
        }
    }

    /** Petite commande ponctuelle (ouvre, exécute, ferme). */
    fun <T> oneShot(block: (Session) -> T): T = connect().use(block)

    /** Rallume la télé par Wake-on-LAN (paquet « magique » envoyé à tout le réseau local). */
    fun wake() {
        val m = mac.replace(":", "").replace("-", "")
        if (m.length != 12) throw IOException("Adresse de la télé inconnue : connectez-vous une fois quand elle est allumée")
        val macBytes = ByteArray(6) { m.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
        val packet = ByteArray(6) { 0xFF.toByte() } + ByteArray(16 * 6) { macBytes[it % 6] }
        DatagramSocket().use { s ->
            s.broadcast = true
            val target = InetAddress.getByName(host.substringBeforeLast('.') + ".255")
            repeat(3) { s.send(DatagramPacket(packet, packet.size, target, 9)) }
        }
    }

    /** Une connexion ouverte à la télé. */
    class Session(private val host: String) : Closeable {
        private val socket: SSLSocket
        private val input: DataInputStream
        private val out: OutputStream
        private var nextId = 1

        init {
            // Certificat de la télé auto-signé : accepté pour cette connexion locale uniquement.
            @SuppressLint("CustomX509TrustManager")
            val trustAll = object : X509TrustManager {
                @SuppressLint("TrustAllX509TrustManager")
                override fun checkClientTrusted(c: Array<out X509Certificate>?, a: String?) = Unit
                @SuppressLint("TrustAllX509TrustManager")
                override fun checkServerTrusted(c: Array<out X509Certificate>?, a: String?) = Unit
                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            }
            val ctx = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trustAll), SecureRandom()) }
            val raw = Socket().apply { connect(InetSocketAddress(host, 3001), 4_000) }
            socket = ctx.socketFactory.createSocket(raw, host, 3001, true) as SSLSocket
            socket.soTimeout = 6_000
            socket.startHandshake()
            out = socket.outputStream
            input = DataInputStream(socket.inputStream.buffered())
            val key = Base64.encodeToString(ByteArray(16).also { SecureRandom().nextBytes(it) }, Base64.NO_WRAP)
            out.write(
                ("GET / HTTP/1.1\r\nHost: $host:3001\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
                    "Sec-WebSocket-Key: $key\r\nSec-WebSocket-Version: 13\r\n\r\n").toByteArray(),
            )
            out.flush()
            val head = StringBuilder()
            while (!head.endsWith("\r\n\r\n")) {
                val b = input.read()
                if (b < 0) throw IOException("Télé : connexion refusée")
                head.append(b.toChar())
            }
            if (!head.startsWith("HTTP/1.1 101")) throw IOException("Télé : connexion refusée")
        }

        private fun sendText(text: String) {
            val data = text.toByteArray()
            val mask = ByteArray(4).also { SecureRandom().nextBytes(it) }
            val header = when {
                data.size < 126 -> byteArrayOf(0x81.toByte(), (0x80 or data.size).toByte())
                data.size < 65_536 -> byteArrayOf(0x81.toByte(), (0x80 or 126).toByte(), (data.size shr 8).toByte(), data.size.toByte())
                else -> throw IOException("Message trop long")
            }
            val masked = ByteArray(data.size) { (data[it].toInt() xor mask[it % 4].toInt()).toByte() }
            synchronized(out) { out.write(header + mask + masked); out.flush() }
        }

        private fun readMessage(): JSONObject {
            while (true) {
                val b0 = input.readUnsignedByte()
                val b1 = input.readUnsignedByte()
                var len = (b1 and 0x7F).toLong()
                if (len == 126L) len = input.readUnsignedShort().toLong()
                else if (len == 127L) len = input.readLong()
                val data = ByteArray(len.toInt()).also { input.readFully(it) }
                when (b0 and 0x0F) {
                    0x9 -> { // ping -> pong
                        val mask = ByteArray(4)
                        synchronized(out) {
                            out.write(byteArrayOf(0x8A.toByte(), (0x80 or data.size).toByte()) + mask + data)
                            out.flush()
                        }
                    }
                    0x8 -> throw IOException("La télé a fermé la connexion")
                    0x1, 0x0 -> if (data.isNotEmpty()) return JSONObject(String(data))
                }
            }
        }

        /** Enregistrement ; renvoie la nouvelle clé si la télé en a fourni une. */
        fun register(key: String?, allowPrompt: Boolean): String? {
            val perms = JSONArray(
                listOf(
                    "LAUNCH", "LAUNCH_WEBAPP", "APP_TO_APP", "CONTROL_AUDIO", "CONTROL_DISPLAY", "CONTROL_INPUT_TV",
                    "CONTROL_INPUT_MEDIA_PLAYBACK", "CONTROL_POWER", "READ_INSTALLED_APPS", "READ_INPUT_DEVICE_LIST",
                    "READ_CURRENT_CHANNEL", "READ_RUNNING_APPS", "WRITE_NOTIFICATION_TOAST", "READ_POWER_STATE",
                    "READ_NETWORK_STATE", "CONTROL_TV_SCREEN",
                ),
            )
            val payload = JSONObject().put("forcePairing", false).put("pairingType", "PROMPT")
                .put("manifest", JSONObject().put("manifestVersion", 1).put("appVersion", "1.0").put("permissions", perms))
            if (key != null) payload.put("client-key", key)
            sendText(JSONObject().put("type", "register").put("id", "reg").put("payload", payload).toString())
            val deadline = System.currentTimeMillis() + if (key == null || allowPrompt) 60_000 else 8_000
            while (System.currentTimeMillis() < deadline) {
                val m = try { readMessage() } catch (e: SocketTimeoutException) { continue }
                when (m.optString("type")) {
                    "registered" -> return m.optJSONObject("payload")?.optString("client-key")?.takeIf { it.isNotBlank() }
                    "error" -> throw IOException("Connexion refusée par la télé")
                }
            }
            throw IOException(if (key == null) "Demande non acceptée sur la télé" else "La télé ne répond pas")
        }

        /** Appel d'une commande ; renvoie la réponse (payload). */
        fun call(uri: String, payload: JSONObject? = null): JSONObject {
            val id = "c${nextId++}"
            val msg = JSONObject().put("type", "request").put("id", id).put("uri", uri)
            if (payload != null) msg.put("payload", payload)
            sendText(msg.toString())
            while (true) {
                val m = readMessage()
                if (m.optString("id") == id) {
                    if (m.optString("type") == "error") throw IOException("Télé : ${m.optString("error")}")
                    return m.optJSONObject("payload") ?: JSONObject()
                }
            }
        }

        fun state(): TvState {
            val vol = runCatching { call("ssap://audio/getVolume") }.getOrNull()
            val volStatus = vol?.optJSONObject("volumeStatus")
            val volume = (volStatus?.optInt("volume", -1) ?: vol?.optInt("volume", -1))?.takeIf { it >= 0 }
            val muted = volStatus?.optBoolean("muteStatus") ?: vol?.optBoolean("muted") ?: false
            val fg = runCatching { call("ssap://com.webos.applicationManager/getForegroundAppInfo").optString("appId") }.getOrNull()
            val inputs = runCatching {
                val arr = call("ssap://tv/getExternalInputList").optJSONArray("devices") ?: JSONArray()
                List(arr.length()) { arr.getJSONObject(it) }.map { TvInput(it.optString("id"), it.optString("label", it.optString("id"))) }
            }.getOrDefault(emptyList())
            val apps = runCatching {
                val arr = call("ssap://com.webos.applicationManager/listLaunchPoints").optJSONArray("launchPoints") ?: JSONArray()
                List(arr.length()) { arr.getJSONObject(it) }.map { TvApp(it.optString("id"), it.optString("title")) }
            }.getOrDefault(emptyList())
            return TvState(true, volume, muted, fg, inputs, apps)
        }

        fun turnOff() { call("ssap://system/turnOff") }
        fun volumeUp() { call("ssap://audio/volumeUp") }
        fun volumeDown() { call("ssap://audio/volumeDown") }
        fun setMute(m: Boolean) { call("ssap://audio/setMute", JSONObject().put("mute", m)) }
        fun switchInput(id: String) { call("ssap://tv/switchInput", JSONObject().put("inputId", id)) }
        fun launch(appId: String) { call("ssap://system.launcher/launch", JSONObject().put("id", appId)) }
        fun toast(message: String) { call("ssap://system.notifications/createToast", JSONObject().put("message", message)) }

        override fun close() { runCatching { socket.close() } }
    }
}
