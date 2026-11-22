package fr.maison.cameras

import android.content.Context
import android.net.Uri
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.UUID

/** Une pièce (ou zone) Hue et ses lampes. */
data class HueRoom(
    val id: String,
    val name: String,
    val anyOn: Boolean,
    val brightness: Int, // 1..254
    val lights: List<HueLight>,
    val scenes: List<HueScene> = emptyList(),
)

data class HueScene(val id: String, val name: String)

/** Couleurs proposées : blancs (température en mireds) ou teintes (0..65535). */
data class ColorPreset(val label: String, val argb: Long, val ct: Int? = null, val hue: Int? = null, val sat: Int = 254)

val COLOR_PRESETS = listOf(
    ColorPreset("Blanc chaud", 0xFFFFC98A, ct = 454),
    ColorPreset("Blanc neutre", 0xFFFFF1DC, ct = 300),
    ColorPreset("Blanc froid", 0xFFE3F0FF, ct = 175),
    ColorPreset("Rouge", 0xFFFF4D4D, hue = 0),
    ColorPreset("Orange", 0xFFFF9A3C, hue = 5500),
    ColorPreset("Vert", 0xFF4ADE80, hue = 25500),
    ColorPreset("Bleu", 0xFF4F7BFF, hue = 46920),
    ColorPreset("Violet", 0xFFB46BFF, hue = 50000),
    ColorPreset("Rose", 0xFFFF6FB5, hue = 58000),
)

data class HueLight(
    val id: String,
    val name: String,
    val on: Boolean,
    val brightness: Int?, // null = lampe sans variation
    val reachable: Boolean,
    val color: Boolean = false,  // couleurs possibles
    val whites: Boolean = false, // blancs chaud/froid possibles
)

class LinkButtonException : IOException("Bouton du pont non pressé")

/**
 * Pilotage du pont Philips Hue (API v1).
 * - À la maison : directement sur le pont (rapide, sans Internet).
 * - Ailleurs : par le cloud Philips (« Remote API »), si l'accès à distance est configuré.
 * Le choix est automatique : on essaie le pont local, puis le cloud.
 */
class HueClient(context: Context) {
    private val prefs = SecurePrefs.open(context, "hue")

    companion object {
        const val CLOUD = "https://api.meethue.com"
        /** Adresse de retour à déclarer sur le portail Hue (jamais chargée, copiée par l'utilisateur). */
        const val REDIRECT_URI = "https://example.com/cameras-maison/hue"
    }

    // ---------- Réglages ----------

    var bridgeIp: String
        get() = prefs.getString("ip", "") ?: ""
        set(v) = prefs.edit().putString("ip", v.trim()).apply()
    private var username: String
        get() = prefs.getString("user", "") ?: ""
        set(v) = prefs.edit().putString("user", v).apply()

    var clientId: String
        get() = prefs.getString("clientId", "") ?: ""
        set(v) = prefs.edit().putString("clientId", v.trim()).apply()
    var clientSecret: String
        get() = prefs.getString("clientSecret", "") ?: ""
        set(v) = prefs.edit().putString("clientSecret", v.trim()).apply()
    var appId: String
        get() = prefs.getString("appId", "") ?: ""
        set(v) = prefs.edit().putString("appId", v.trim()).apply()
    private var remoteUser: String
        get() = prefs.getString("remoteUser", "") ?: ""
        set(v) = prefs.edit().putString("remoteUser", v).apply()

    val isPaired get() = bridgeIp.isNotBlank() && username.isNotBlank()
    val hasRemote get() = (prefs.getString("refresh", "") ?: "").isNotBlank() && remoteUser.isNotBlank()

    /** Dernière voie utilisée, pour l'affichage. */
    @Volatile
    var lastViaCloud = false
        private set

    fun forget() = prefs.edit().remove("user").apply()
    fun forgetRemote() = prefs.edit().remove("access").remove("refresh").remove("expires")
        .remove("remoteUser").remove("state").apply()

    // ---------- Requêtes ----------

    private class Resp(val code: Int, val text: String, val wwwAuth: String?)

    private fun http(method: String, url: String, body: String?, headers: Map<String, String>, timeout: Int): Resp {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.requestMethod = method
            c.connectTimeout = timeout
            c.readTimeout = timeout + 4_000
            headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
            if (body != null) {
                c.doOutput = true
                c.outputStream.use { it.write(body.toByteArray()) }
            }
            val code = c.responseCode
            val text = (if (code in 200..299) c.inputStream else c.errorStream)
                ?.use { it.readBytes().decodeToString() } ?: ""
            return Resp(code, text, c.getHeaderField("WWW-Authenticate"))
        } finally {
            c.disconnect()
        }
    }

    /**
     * Appel de l'API v1. [path] commence après le nom d'utilisateur (ex. « /lights »).
     * Essaie le pont local, puis le cloud Philips si l'accès à distance est configuré.
     */
    private fun call(method: String, path: String, body: JSONObject? = null): String {
        val json = mapOf("Content-Type" to "application/json")
        if (isPaired) {
            try {
                val r = http(method, "http://$bridgeIp/api/$username$path", body?.toString(), json, 2_500)
                if (r.code in 200..299) {
                    lastViaCloud = false
                    return r.text
                }
            } catch (e: IOException) {
                if (!hasRemote) throw IOException("Pont Hue injoignable", e)
            }
        }
        if (!hasRemote) throw IOException(if (isPaired) "Pont Hue injoignable" else "Pont Hue non associé")
        val r = try {
            http(method, "$CLOUD/bridge/$remoteUser$path", body?.toString(), json + bearer(), 6_000)
        } catch (e: IOException) {
            throw IOException("Cloud Philips injoignable", e)
        }
        if (r.code == 401) {
            prefs.edit().putLong("expires", 0).apply()
            throw IOException("Session Philips expirée, réessayez")
        }
        if (r.code == 429) throw IOException("Trop de requêtes vers le cloud Philips, patientez un peu")
        if (r.code !in 200..299) throw IOException("Cloud Philips : erreur ${r.code}")
        lastViaCloud = true
        return r.text
    }

    /** Vérifie qu'une réponse ne contient pas d'erreur Hue (le pont répond 200 même en cas d'erreur). */
    private fun checkErrors(text: String) {
        val arr = runCatching { JSONArray(text) }.getOrNull() ?: return
        for (i in 0 until arr.length()) {
            val err = arr.optJSONObject(i)?.optJSONObject("error") ?: continue
            when (err.optInt("type")) {
                1 -> throw IOException("Le pont a refusé l'accès : refaites l'association")
                101 -> throw LinkButtonException()
                else -> throw IOException("Pont Hue : ${err.optString("description")}")
            }
        }
    }

    // ---------- Appairage local ----------

    /** Appairage : à appeler dans les 30 s suivant l'appui sur le bouton du pont. */
    fun pair() {
        val r = http(
            "POST", "http://$bridgeIp/api",
            JSONObject().put("devicetype", "cameras_maison#android").toString(),
            mapOf("Content-Type" to "application/json"), 4_000,
        )
        checkErrors(r.text)
        username = JSONArray(r.text).getJSONObject(0).getJSONObject("success").getString("username")
    }

    // ---------- Accès à distance (cloud Philips) ----------

    fun remoteAuthorizeUrl(): String {
        val state = UUID.randomUUID().toString().replace("-", "")
        prefs.edit().putString("state", state).apply()
        return Uri.parse("$CLOUD/v2/oauth2/authorize").buildUpon()
            .appendQueryParameter("client_id", clientId)
            .appendQueryParameter("response_type", "code")
            .appendQueryParameter("state", state)
            .appendQueryParameter("appid", appId)
            .appendQueryParameter("deviceid", "cameras-maison")
            .build().toString()
    }

    /** Termine la connexion au cloud à partir de l'adresse de retour copiée par l'utilisateur. */
    fun completeRemoteLogin(redirectUrl: String) {
        val uri = Uri.parse(redirectUrl.trim())
        uri.getQueryParameter("error")?.let { throw IOException("Connexion refusée : $it") }
        val code = uri.getQueryParameter("code") ?: throw IOException("Pas de code dans l'adresse")
        val state = uri.getQueryParameter("state")
        if (state != null && state != prefs.getString("state", null)) throw IOException("Adresse d'une ancienne tentative")
        tokenRequest("grant_type" to "authorization_code", "code" to code)
        createRemoteUser()
    }

    private fun md5(s: String) = MessageDigest.getInstance("MD5").digest(s.toByteArray())
        .joinToString("") { "%02x".format(it) }

    /** Échange auprès de Philips (authentification Basic, ou Digest si le serveur l'exige). */
    private fun tokenRequest(vararg params: Pair<String, String>) {
        val form = params.joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, "UTF-8")}" }
        val url = "$CLOUD/v2/oauth2/token"
        val formHeader = mapOf("Content-Type" to "application/x-www-form-urlencoded")
        val basic = "Basic " + Base64.encodeToString("$clientId:$clientSecret".toByteArray(), Base64.NO_WRAP)
        var r = http("POST", url, form, formHeader + ("Authorization" to basic), 8_000)
        if (r.code == 401 && r.wwwAuth?.startsWith("Digest", ignoreCase = true) == true) {
            val realm = Regex("realm=\"([^\"]+)\"").find(r.wwwAuth!!)?.groupValues?.get(1) ?: ""
            val nonce = Regex("nonce=\"([^\"]+)\"").find(r.wwwAuth!!)?.groupValues?.get(1) ?: ""
            val path = "/v2/oauth2/token"
            val resp = md5("${md5("$clientId:$realm:$clientSecret")}:$nonce:${md5("POST:$path")}")
            val digest = "Digest username=\"$clientId\", realm=\"$realm\", nonce=\"$nonce\", uri=\"$path\", response=\"$resp\""
            r = http("POST", url, form, formHeader + ("Authorization" to digest), 8_000)
        }
        if (r.code !in 200..299) {
            if (r.code == 400 || r.code == 401) forgetRemote()
            throw IOException("Connexion Philips refusée (${r.code})")
        }
        val j = JSONObject(r.text)
        prefs.edit()
            .putString("access", j.getString("access_token"))
            .putString("refresh", j.optString("refresh_token", prefs.getString("refresh", "")))
            .putLong("expires", System.currentTimeMillis() + j.optLong("expires_in", 3600) * 1000)
            .apply()
    }

    private fun bearer(): Map<String, String> {
        if (System.currentTimeMillis() > prefs.getLong("expires", 0) - 60_000) {
            tokenRequest("grant_type" to "refresh_token", "refresh_token" to (prefs.getString("refresh", "") ?: ""))
        }
        return mapOf("Authorization" to "Bearer ${prefs.getString("access", "")}")
    }

    /** Crée l'utilisateur « à distance » : bouton du pont activé à distance, puis enregistrement. */
    private fun createRemoteUser() {
        val h = mapOf("Content-Type" to "application/json") + bearer()
        val r1 = http("PUT", "$CLOUD/bridge/0/config", JSONObject().put("linkbutton", true).toString(), h, 8_000)
        if (r1.code !in 200..299) throw IOException("Cloud Philips : accès au pont refusé (${r1.code})")
        checkErrors(r1.text)
        val r2 = http("POST", "$CLOUD/bridge", JSONObject().put("devicetype", "cameras_maison#distance").toString(), h, 8_000)
        if (r2.code !in 200..299) throw IOException("Cloud Philips : création de l'accès refusée (${r2.code})")
        checkErrors(r2.text)
        remoteUser = JSONArray(r2.text).getJSONObject(0).getJSONObject("success").getString("username")
    }

    // ---------- Pièces et lampes ----------

    /** Lit les pièces et lampes. Les lampes hors pièce sont regroupées dans « Autres lampes ». */
    fun rooms(): List<HueRoom> {
        val lightsText = call("GET", "/lights")
        checkErrors(lightsText)
        val groupsText = call("GET", "/groups")
        checkErrors(groupsText)
        val lightsJson = JSONObject(lightsText)
        val lights = lightsJson.keys().asSequence().associateWith { id ->
            val l = lightsJson.getJSONObject(id)
            val st = l.getJSONObject("state")
            HueLight(
                id = id,
                name = l.optString("name", "Lampe $id"),
                on = st.optBoolean("on"),
                brightness = if (st.has("bri")) st.getInt("bri") else null,
                reachable = st.optBoolean("reachable", true),
                color = st.has("hue"),
                whites = st.has("ct"),
            )
        }
        val groups = JSONObject(groupsText)
        // Scènes Hue (créées dans l'app Philips), rangées par pièce. Non bloquant si indisponible.
        val scenesByGroup = runCatching {
            val sc = JSONObject(call("GET", "/scenes"))
            sc.keys().asSequence().mapNotNull { id ->
                val o = sc.getJSONObject(id)
                if (o.optString("type") != "GroupScene") null
                else o.optString("group") to HueScene(id, o.optString("name", "Scène"))
            }.groupBy({ it.first }, { it.second })
        }.getOrDefault(emptyMap())
        val used = mutableSetOf<String>()
        val rooms = groups.keys().asSequence().mapNotNull { id ->
            val g = groups.getJSONObject(id)
            if (g.optString("type") != "Room") return@mapNotNull null
            val ids = g.optJSONArray("lights") ?: JSONArray()
            val members = List(ids.length()) { ids.getString(it) }.mapNotNull { lights[it] }
            used += members.map { it.id }
            HueRoom(
                id = id,
                name = g.optString("name", "Pièce $id"),
                anyOn = g.optJSONObject("state")?.optBoolean("any_on") ?: members.any { it.on },
                brightness = g.optJSONObject("action")?.optInt("bri", 254) ?: 254,
                lights = members.sortedBy { it.name },
                scenes = scenesByGroup[id].orEmpty().sortedBy { it.name },
            )
        }.sortedBy { it.name }.toMutableList()
        val others = lights.values.filter { it.id !in used }
        if (others.isNotEmpty()) {
            rooms += HueRoom("0", "Autres lampes", others.any { it.on }, 254, others.sortedBy { it.name })
        }
        return rooms
    }

    fun setRoom(room: HueRoom, on: Boolean? = null, brightness: Int? = null) {
        val body = JSONObject()
        on?.let { body.put("on", it) }
        brightness?.let { body.put("bri", it.coerceIn(1, 254)).put("on", true) }
        if (room.id == "0") {
            room.lights.forEach { setLight(it, on, brightness) }
        } else {
            checkErrors(call("PUT", "/groups/${room.id}/action", body))
        }
    }

    private fun colorBody(p: ColorPreset): JSONObject {
        val b = JSONObject().put("on", true)
        if (p.ct != null) b.put("ct", p.ct) else b.put("hue", p.hue).put("sat", p.sat)
        return b
    }

    fun setRoomColor(room: HueRoom, p: ColorPreset) {
        if (room.id == "0") {
            room.lights.filter { if (p.ct != null) it.whites else it.color }.forEach { setLightColor(it, p) }
        } else {
            checkErrors(call("PUT", "/groups/${room.id}/action", colorBody(p)))
        }
    }

    fun setLightColor(light: HueLight, p: ColorPreset) =
        checkErrors(call("PUT", "/lights/${light.id}/state", colorBody(p)))

    fun recallScene(room: HueRoom, scene: HueScene) =
        checkErrors(call("PUT", "/groups/${room.id}/action", JSONObject().put("scene", scene.id)))

    fun setLight(light: HueLight, on: Boolean? = null, brightness: Int? = null) {
        val body = JSONObject()
        on?.let { body.put("on", it) }
        if (brightness != null && light.brightness != null) body.put("bri", brightness.coerceIn(1, 254)).put("on", true)
        checkErrors(call("PUT", "/lights/${light.id}/state", body))
    }
}
