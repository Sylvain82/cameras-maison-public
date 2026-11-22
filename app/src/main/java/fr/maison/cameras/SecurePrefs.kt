package fr.maison.cameras

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Réglages chiffrés : les textes (mots de passe des caméras, jetons Daikin / Hue…) sont
 * chiffrés en AES-GCM avec une clé gardée dans le coffre-fort matériel d'Android (Keystore).
 * La clé ne quitte jamais le téléphone et n'est pas lisible, même par l'application.
 *
 * Les anciens réglages en clair sont migrés automatiquement à la première ouverture.
 */
object SecurePrefs {
    private const val ALIAS = "cameras_maison_prefs"
    private const val PREFIX = "enc1:"

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return gen.generateKey()
    }

    fun encrypt(plain: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key())
        val out = c.iv + c.doFinal(plain.toByteArray(Charsets.UTF_8))
        return PREFIX + Base64.encodeToString(out, Base64.NO_WRAP)
    }

    /** Déchiffre ; une valeur sans préfixe est un ancien réglage en clair, rendu tel quel. */
    fun decrypt(stored: String): String {
        if (!stored.startsWith(PREFIX)) return stored
        val raw = Base64.decode(stored.removePrefix(PREFIX), Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, raw, 0, 12))
        return String(c.doFinal(raw, 12, raw.size - 12), Charsets.UTF_8)
    }

    /** Ouvre un fichier de réglages chiffré (et migre ses textes encore en clair). */
    fun open(context: Context, name: String): SharedPreferences {
        val base = context.getSharedPreferences(name, Context.MODE_PRIVATE)
        val prefs = Wrapper(base)
        val plain = base.all.filter { (_, v) -> v is String && !v.startsWith(PREFIX) }
        if (plain.isNotEmpty()) {
            val e = prefs.edit()
            plain.forEach { (k, v) -> e.putString(k, v as String) }
            e.apply()
        }
        return prefs
    }

    private class Wrapper(private val base: SharedPreferences) : SharedPreferences by base {
        override fun getString(key: String?, defValue: String?): String? =
            base.getString(key, null)?.let { runCatching { decrypt(it) }.getOrNull() } ?: defValue

        override fun edit(): SharedPreferences.Editor = EditorWrapper(base.edit())
    }

    private class EditorWrapper(private val e: SharedPreferences.Editor) : SharedPreferences.Editor by e {
        override fun putString(key: String?, value: String?): SharedPreferences.Editor {
            e.putString(key, value?.let { encrypt(it) })
            return this
        }
        override fun putInt(key: String?, value: Int): SharedPreferences.Editor { e.putInt(key, value); return this }
        override fun putLong(key: String?, value: Long): SharedPreferences.Editor { e.putLong(key, value); return this }
        override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor { e.putBoolean(key, value); return this }
        override fun remove(key: String?): SharedPreferences.Editor { e.remove(key); return this }
        override fun clear(): SharedPreferences.Editor { e.clear(); return this }
    }
}
