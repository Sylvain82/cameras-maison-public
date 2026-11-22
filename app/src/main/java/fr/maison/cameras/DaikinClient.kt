package fr.maison.cameras

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.UUID

/**
 * Accès aux climatiseurs Daikin par l'API cloud officielle « Onecta ».
 *
 * - Connexion OAuth2 (code d'autorisation) avec l'application créée par l'utilisateur
 *   sur https://developer.cloud.daikineurope.com (Client ID + Client Secret).
 * - Daikin limite chaque application à 200 requêtes par jour : on ne lit l'état
 *   qu'à la demande, et jamais plus d'une fois toutes les 2 minutes.
 */
object Daikin {
    const val AUTHORIZE_URL = "https://idp.onecta.daikineurope.com/v1/oidc/authorize"
    const val TOKEN_URL = "https://idp.onecta.daikineurope.com/v1/oidc/token"
    const val API_URL = "https://api.onecta.daikineurope.com"
    const val SCOPE = "openid onecta:basic.integration"

    /**
     * Adresse de retour à déclarer sur le portail Daikin. Elle n'est jamais chargée :
     * la page de connexion de l'app intercepte la redirection pour lire le code.
     */
    const val REDIRECT_URI = "https://example.com/cameras-maison/daikin"

    /** Délai minimal entre deux lectures de l'état (quota de 200 requêtes / jour). */
    const val MIN_REFRESH_MS = 2 * 60_000L

    /** Modes Daikin et leur nom affiché. */
    val MODE_LABELS = linkedMapOf(
        "auto" to "Auto",
        "cooling" to "Froid",
        "heating" to "Chaud",
        "dry" to "Déshum.",
        "fanOnly" to "Ventil.",
    )
}

class RateLimitException(val retryAfterSec: Long?) : IOException("429")
class NotConnectedException : IOException("non connecté")

/** Un climatiseur (point de gestion « climateControl » d'un appareil Daikin). */
data class AcUnit(
    val deviceId: String,
    val pointId: String,
    val name: String,
    val on: Boolean,
    val mode: String,
    val modes: List<String>,
    val setpoint: Double?,
    val minTemp: Double,
    val maxTemp: Double,
    val step: Double,
    val roomTemp: Double?,
    val outdoorTemp: Double?,
    /** Ventilation : mode actuel (auto / quiet / fixed), modes possibles, vitesse fixe 1..5. */
    val fanMode: String? = null,
    val fanModes: List<String> = emptyList(),
    val fanSpeed: Int? = null,
    val fanMin: Int = 1,
    val fanMax: Int = 5,
    /** Modes spéciaux, null si l'appareil ne les propose pas. */
    val powerful: Boolean? = null,
    val econo: Boolean? = null,
)

class DaikinClient(context: Context) {
    private val prefs = SecurePrefs.open(context, "daikin")

    var clientId: String
        get() = prefs.getString("clientId", "") ?: ""
        set(v) = prefs.edit().putString("clientId", v.trim()).apply()
    var clientSecret: String
        get() = prefs.getString("clientSecret", "") ?: ""
        set(v) = prefs.edit().putString("clientSecret", v.trim()).apply()

    val hasCredentials get() = clientId.isNotBlank() && clientSecret.isNotBlank()
    val isConnected get() = (prefs.getString("refreshToken", "") ?: "").isNotBlank()

    /** Dernière réponse connue (pour afficher sans consommer de requête). */
    val cachedAt: Long get() = prefs.getLong("cacheAt", 0)
    var remainingToday: Int?
        get() = prefs.getInt("remaining", -1).takeIf { it >= 0 }
        private set(v) = prefs.edit().putInt("remaining", v ?: -1).apply()

    fun cachedUnits(): List<AcUnit> =
        prefs.getString("cache", null)?.let { runCatching { parseUnits(JSONArray(it)) }.getOrNull() } ?: emptyList()

    fun disconnect() {
        prefs.edit().remove("accessToken").remove("refreshToken").remove("expiresAt")
            .remove("cache").remove("cacheAt").remove("state").apply()
    }

    // ---------- Connexion OAuth ----------

    fun authorizeUrl(): String {
        val state = UUID.randomUUID().toString()
        prefs.edit().putString("state", state).apply()
        return Uri.parse(Daikin.AUTHORIZE_URL).buildUpon()
            .appendQueryParameter("response_type", "code")
            .appendQueryParameter("client_id", clientId)
            .appendQueryParameter("redirect_uri", Daikin.REDIRECT_URI)
            .appendQueryParameter("scope", Daikin.SCOPE)
            .appendQueryParameter("state", state)
            .build().toString()
    }

    /** Échange le code reçu sur l'adresse de retour contre des jetons. Appel réseau. */
    fun completeLogin(redirectUrl: String) {
        val uri = Uri.parse(redirectUrl)
        uri.getQueryParameter("error")?.let { throw IOException("Connexion refusée : $it") }
        val code = uri.getQueryParameter("code") ?: throw IOException("Pas de code de connexion")
        if (uri.getQueryParameter("state") != prefs.getString("state", null)) {
            throw IOException("Réponse de connexion inattendue")
        }
        tokenRequest(
            "grant_type" to "authorization_code",
            "code" to code,
            "redirect_uri" to Daikin.REDIRECT_URI,
        )
    }

    private fun tokenRequest(vararg params: Pair<String, String>) {
        val body = (params.toList() + listOf("client_id" to clientId, "client_secret" to clientSecret))
            .joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, "UTF-8")}" }
        val c = URL(Daikin.TOKEN_URL).openConnection() as HttpURLConnection
        try {
            c.requestMethod = "POST"
            c.connectTimeout = 10_000
            c.readTimeout = 10_000
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            c.outputStream.use { it.write(body.toByteArray()) }
            val code = c.responseCode
            val text = (if (code in 200..299) c.inputStream else c.errorStream)?.use { it.readBytes().decodeToString() } ?: ""
            if (code !in 200..299) {
                if (code == 400 || code == 401) disconnect()
                throw IOException("Connexion Daikin refusée ($code)")
            }
            val j = JSONObject(text)
            prefs.edit()
                .putString("accessToken", j.getString("access_token"))
                .putString("refreshToken", j.optString("refresh_token", prefs.getString("refreshToken", "")))
                .putLong("expiresAt", System.currentTimeMillis() + j.optLong("expires_in", 3600) * 1000)
                .apply()
        } finally {
            c.disconnect()
        }
    }

    private fun accessToken(): String {
        if (!isConnected) throw NotConnectedException()
        val expiresAt = prefs.getLong("expiresAt", 0)
        if (System.currentTimeMillis() > expiresAt - 60_000) {
            tokenRequest("grant_type" to "refresh_token", "refresh_token" to prefs.getString("refreshToken", "")!!)
        }
        return prefs.getString("accessToken", "")!!
    }

    // ---------- API ----------

    private fun api(method: String, path: String, json: JSONObject? = null): String {
        val c = URL(Daikin.API_URL + path).openConnection() as HttpURLConnection
        try {
            c.requestMethod = method
            c.connectTimeout = 10_000
            c.readTimeout = 15_000
            c.setRequestProperty("Authorization", "Bearer ${accessToken()}")
            c.setRequestProperty("Accept", "application/json")
            if (json != null) {
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.outputStream.use { it.write(json.toString().toByteArray()) }
            }
            val code = c.responseCode
            c.getHeaderField("X-RateLimit-Remaining-day")?.toIntOrNull()?.let { remainingToday = it }
            val text = (if (code in 200..299) c.inputStream else c.errorStream)?.use { it.readBytes().decodeToString() } ?: ""
            when {
                code == 429 -> throw RateLimitException(c.getHeaderField("Retry-After")?.toLongOrNull())
                code == 401 -> {
                    prefs.edit().putLong("expiresAt", 0).apply() // forcera un renouvellement
                    throw IOException("Session Daikin expirée, réessayez")
                }
                code !in 200..299 -> throw IOException("Erreur Daikin ($code)")
            }
            return text
        } finally {
            c.disconnect()
        }
    }

    /** Lit l'état de tous les climatiseurs (1 requête). Utilise le cache si trop récent. */
    fun units(force: Boolean = false): List<AcUnit> {
        if (!force && System.currentTimeMillis() - cachedAt < Daikin.MIN_REFRESH_MS) {
            return cachedUnits()
        }
        val text = api("GET", "/v1/gateway-devices")
        val units = parseUnits(JSONArray(text))
        prefs.edit().putString("cache", text).putLong("cacheAt", System.currentTimeMillis()).apply()
        return units
    }

    private fun patch(u: AcUnit, characteristic: String, value: Any, path: String? = null) {
        val body = JSONObject().put("value", value)
        if (path != null) body.put("path", path)
        api("PATCH", "/v1/gateway-devices/${u.deviceId}/management-points/${u.pointId}/characteristics/$characteristic", body)
    }

    fun setPower(u: AcUnit, on: Boolean) = patch(u, "onOffMode", if (on) "on" else "off")
    fun setMode(u: AcUnit, mode: String) = patch(u, "operationMode", mode)
    fun setFanMode(u: AcUnit, m: String) =
        patch(u, "fanControl", m, "/operationModes/${u.mode}/fanSpeed/currentMode")
    fun setFanSpeed(u: AcUnit, n: Int) =
        patch(u, "fanControl", n, "/operationModes/${u.mode}/fanSpeed/modes/fixed")
    fun setPowerful(u: AcUnit, on: Boolean) = patch(u, "powerfulMode", if (on) "on" else "off")
    fun setEcono(u: AcUnit, on: Boolean) = patch(u, "econoMode", if (on) "on" else "off")

    fun setTemperature(u: AcUnit, t: Double) =
        patch(u, "temperatureControl", t, "/operationModes/${u.mode}/setpoints/roomTemperature")

    // ---------- Lecture du JSON Onecta ----------

    private fun parseUnits(devices: JSONArray): List<AcUnit> {
        val out = mutableListOf<AcUnit>()
        for (i in 0 until devices.length()) {
            val dev = devices.getJSONObject(i)
            val points = dev.optJSONArray("managementPoints") ?: continue
            for (k in 0 until points.length()) {
                val mp = points.getJSONObject(k)
                if (mp.optString("managementPointType") != "climateControl") continue
                val mode = mp.optJSONObject("operationMode")?.optString("value") ?: "auto"
                val modes = mp.optJSONObject("operationMode")?.optJSONArray("values")
                    ?.let { arr -> List(arr.length()) { arr.getString(it) } }
                    ?.filter { it in Daikin.MODE_LABELS }
                    ?: Daikin.MODE_LABELS.keys.toList()
                val sp = mp.optJSONObject("temperatureControl")?.optJSONObject("value")
                    ?.optJSONObject("operationModes")?.optJSONObject(mode)
                    ?.optJSONObject("setpoints")?.optJSONObject("roomTemperature")
                val sensors = mp.optJSONObject("sensoryData")?.optJSONObject("value")
                val fan = mp.optJSONObject("fanControl")?.optJSONObject("value")
                    ?.optJSONObject("operationModes")?.optJSONObject(mode)?.optJSONObject("fanSpeed")
                val fixed = fan?.optJSONObject("modes")?.optJSONObject("fixed")
                out += AcUnit(
                    deviceId = dev.getString("id"),
                    pointId = mp.getString("embeddedId"),
                    name = mp.optJSONObject("name")?.optString("value")?.takeIf { it.isNotBlank() }
                        ?: "Climatiseur ${out.size + 1}",
                    on = mp.optJSONObject("onOffMode")?.optString("value") == "on",
                    mode = mode,
                    modes = modes,
                    setpoint = sp?.optDouble("value")?.takeUnless { it.isNaN() },
                    minTemp = sp?.optDouble("minValue", 16.0) ?: 16.0,
                    maxTemp = sp?.optDouble("maxValue", 30.0) ?: 30.0,
                    step = sp?.optDouble("stepValue", 0.5)?.takeIf { it > 0 } ?: 0.5,
                    roomTemp = sensors?.optJSONObject("roomTemperature")?.optDouble("value")?.takeUnless { it.isNaN() },
                    outdoorTemp = sensors?.optJSONObject("outdoorTemperature")?.optDouble("value")?.takeUnless { it.isNaN() },
                    fanMode = fan?.optJSONObject("currentMode")?.optString("value")?.takeIf { it.isNotBlank() },
                    fanModes = fan?.optJSONObject("currentMode")?.optJSONArray("values")
                        ?.let { a -> List(a.length()) { a.getString(it) } } ?: emptyList(),
                    fanSpeed = fixed?.optInt("value")?.takeIf { fixed.has("value") },
                    fanMin = fixed?.optInt("minValue", 1) ?: 1,
                    fanMax = fixed?.optInt("maxValue", 5) ?: 5,
                    powerful = mp.optJSONObject("powerfulMode")?.optString("value")?.let { it == "on" },
                    econo = mp.optJSONObject("econoMode")?.optString("value")?.let { it == "on" },
                )
            }
        }
        return out
    }
}
