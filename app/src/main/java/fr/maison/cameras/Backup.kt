package fr.maison.cameras

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Sauvegarde / restauration de toute la configuration (caméras, accès Hue et Daikin,
 * préférences) dans un fichier chiffré par un mot de passe choisi par l'utilisateur
 * (PBKDF2 + AES-GCM). Le fichier peut ainsi être gardé dans un cloud sans risque.
 */
object Backup {
    private val MAGIC = "CMBK1".toByteArray()
    private val SECURE_FILES = listOf("hue", "daikin", "lgtv")

    private fun keyFrom(password: String, salt: ByteArray): SecretKeySpec {
        val f = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        val k = f.generateSecret(PBEKeySpec(password.toCharArray(), salt, 120_000, 256)).encoded
        return SecretKeySpec(k, "AES")
    }

    /** Lit un fichier de réglages chiffré et renvoie ses valeurs en clair, avec leur type. */
    private fun dump(context: Context, name: String): JSONObject {
        val out = JSONObject()
        context.getSharedPreferences(name, Context.MODE_PRIVATE).all.forEach { (k, v) ->
            when (v) {
                is String -> out.put(k, JSONObject().put("t", "s").put("v", SecurePrefs.decrypt(v)))
                is Long -> out.put(k, JSONObject().put("t", "l").put("v", v))
                is Int -> out.put(k, JSONObject().put("t", "i").put("v", v))
                is Boolean -> out.put(k, JSONObject().put("t", "b").put("v", v))
            }
        }
        return out
    }

    fun export(context: Context, cameras: List<Camera>, ui: UiPrefs, password: String): ByteArray {
        val root = JSONObject()
            .put("version", 1)
            .put("cameras", JSONArray().apply { cameras.forEach { put(it.toJson()) } })
            .put("ui", JSONObject(ui.toMap()))
        SECURE_FILES.forEach { root.put(it, dump(context, it)) }
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, keyFrom(password, salt))
        return MAGIC + salt + c.iv + c.doFinal(root.toString().toByteArray(Charsets.UTF_8))
    }

    /** Restaure et renvoie la nouvelle liste de caméras. */
    fun import(context: Context, data: ByteArray, password: String, store: CameraStore, ui: UiPrefs): List<Camera> {
        if (data.size < 34 || !data.copyOfRange(0, 5).contentEquals(MAGIC)) throw IOException("Ce n'est pas une sauvegarde Caméras Maison")
        val salt = data.copyOfRange(5, 21)
        val iv = data.copyOfRange(21, 33)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, keyFrom(password, salt), GCMParameterSpec(128, iv))
        val plain = try {
            c.doFinal(data, 33, data.size - 33)
        } catch (e: Exception) {
            throw IOException("Mot de passe incorrect")
        }
        val root = JSONObject(String(plain, Charsets.UTF_8))
        val arr = root.getJSONArray("cameras")
        val cams = List(arr.length()) { Camera.fromJson(arr.getJSONObject(it)) }
        store.save(cams)
        SECURE_FILES.forEach { name ->
            val obj = root.optJSONObject(name) ?: return@forEach
            val e = SecurePrefs.open(context, name).edit().clear()
            obj.keys().forEach { k ->
                val item = obj.getJSONObject(k)
                when (item.getString("t")) {
                    "s" -> e.putString(k, item.getString("v"))
                    "l" -> e.putLong(k, item.getLong("v"))
                    "i" -> e.putInt(k, item.getInt("v"))
                    "b" -> e.putBoolean(k, item.getBoolean("v"))
                }
            }
            e.apply()
        }
        root.optJSONObject("ui")?.let { ui.restore(it.optBoolean("lock", true), it.optInt("columns", 1)) }
        return cams
    }
}
