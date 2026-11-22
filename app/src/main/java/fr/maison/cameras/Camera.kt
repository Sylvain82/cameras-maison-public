package fr.maison.cameras

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Façon de récupérer l'image : vidéo RTSP, ou photos rafraîchies (interphones sans RTSP). */
/** HIIPCAM : flux vidéo maison des interphones HiSilicon (TMEZON), traduit en RTSP par l'app. */
enum class CameraKind { RTSP, SNAPSHOT, HIIPCAM }

/**
 * Une caméra du réseau local.
 * - RTSP : flux vidéo (EZVIZ : utilisateur "admin", mot de passe = code de vérification).
 * - SNAPSHOT : photos demandées en HTTP ; [mainPath] est l'adresse de la photo et [port] le port HTTP.
 */
data class Camera(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val host: String,
    val port: Int = 554,
    val user: String = "admin",
    val code: String,
    val mainPath: String = DEFAULT_MAIN_PATH,
    val subPath: String = DEFAULT_SUB_PATH,
    val kind: CameraKind = CameraKind.RTSP,
    /** Désactivée : n'apparaît pas dans la mosaïque et ne reçoit aucune requête. */
    val enabled: Boolean = true,
    /** Interphone : adresse HTTP qui ouvre la porte (vide = pas de bouton). */
    val doorPath: String = "",
    /** Portail : application Android à ouvrir (ex. YouCare Home), prioritaire sur [doorPath]. */
    val doorApp: String = "",
) {
    val hasDoor: Boolean get() = doorApp.isNotBlank() || doorPath.isNotBlank()

    /** Adresse HTTP d'ouverture de porte, sans identifiants. */
    fun doorUrl(): String {
        val path = if (doorPath.startsWith("/")) doorPath else "/$doorPath"
        return "http://$host:$port$path"
    }

    /** Adresse HTTP de la photo (mode SNAPSHOT), sans identifiants. */
    fun snapshotUrl(): String {
        val path = if (mainPath.startsWith("/")) mainPath else "/$mainPath"
        return "http://$host:$port$path"
    }

    /** Adresse RTSP : flux principal (haute qualité) ou secondaire (léger, pour la mosaïque). */
    fun url(sub: Boolean, host: String = this.host, port: Int = this.port): String {
        val raw = if (sub) subPath else mainPath
        val path = if (raw.startsWith("/")) raw else "/$raw"
        return "rtsp://${Uri.encode(user)}:${Uri.encode(code)}@$host:$port$path"
    }

    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("name", name).put("host", host).put("port", port)
        .put("user", user).put("code", code).put("mainPath", mainPath).put("subPath", subPath)
        .put("kind", kind.name).put("enabled", enabled).put("doorPath", doorPath)
        .put("doorApp", doorApp)

    companion object {
        const val DEFAULT_MAIN_PATH = "/h264/ch1/main/av_stream"
        const val DEFAULT_SUB_PATH = "/h264/ch1/sub/av_stream"
        const val DEFAULT_SNAPSHOT_PATH = "/cgi-bin/hi3510/snap.cgi"
        const val HIIPCAM_MAIN_PATH = "/livestream/11"
        const val HIIPCAM_SUB_PATH = "/livestream/12"
        const val DEFAULT_DOOR_PATH = "/cgi-bin/hi3510/doorUnlock.cgi"
        /** Application YouCare Home (interphones TMEZON). */
        const val YOUCARE_APP = "com.langtao.ucarehome"

        fun fromJson(o: JSONObject): Camera {
            val main = o.optString("mainPath", DEFAULT_MAIN_PATH)
            val sub = o.optString("subPath", DEFAULT_SUB_PATH)
            return Camera(
                id = o.getString("id"),
                name = o.optString("name", "Caméra"),
                host = o.getString("host"),
                port = o.optInt("port", 554),
                user = o.optString("user", "admin"),
                code = o.getString("code"),
                mainPath = main,
                subPath = sub,
                kind = runCatching { CameraKind.valueOf(o.optString("kind", "RTSP")) }
                    .getOrDefault(CameraKind.RTSP),
                enabled = o.optBoolean("enabled", true),
                doorPath = o.optString("doorPath", ""),
                doorApp = o.optString("doorApp", ""),
            )
        }
    }
}

/** Liste des caméras, enregistrée uniquement sur le téléphone. */
class CameraStore(context: Context) {
    private val prefs = SecurePrefs.open(context, "cameras")

    fun load(): List<Camera> = try {
        val arr = JSONArray(prefs.getString("list", "[]"))
        List(arr.length()) { Camera.fromJson(arr.getJSONObject(it)) }
    } catch (e: Exception) {
        emptyList()
    }

    fun save(cameras: List<Camera>) {
        val arr = JSONArray()
        cameras.forEach { arr.put(it.toJson()) }
        prefs.edit().putString("list", arr.toString()).apply()
    }
}
