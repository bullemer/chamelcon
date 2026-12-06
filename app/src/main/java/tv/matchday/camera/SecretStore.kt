package tv.matchday.camera

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Stream keys and storage secrets, encrypted with a key that never leaves the Android Keystore
 * (AES-256-GCM). Values live in their own preferences file, excluded from backups.
 */
class SecretStore(ctx: Context) {
    private val prefs = ctx.applicationContext.getSharedPreferences("secrets", Context.MODE_PRIVATE)

    fun get(name: String): String = prefs.getString(name, null)?.let { runCatching { decrypt(it) }.getOrNull() } ?: ""

    /** A value is saved for [name] but cannot be read right now (Keystore not available yet). */
    fun unreadable(name: String): Boolean = prefs.contains(name) && get(name).isEmpty()

    fun put(name: String, value: String) {
        val v = value.trim()
        prefs.edit().apply { if (v.isEmpty()) remove(name) else putString(name, encrypt(v)) }.apply()
    }

    /** Moves a plain-text value from [plain] (older versions) into this store once. */
    fun migrate(plain: android.content.SharedPreferences, oldKey: String, name: String) {
        val old = plain.getString(oldKey, null) ?: return
        if (old.isNotBlank() && !prefs.contains(name)) put(name, old)
        plain.edit().remove(oldKey).apply()
    }

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build())
        }.generateKey()
    }

    private fun encrypt(v: String): String {
        val c = Cipher.getInstance(AES)
        c.init(Cipher.ENCRYPT_MODE, key())
        return Base64.encodeToString(c.iv + c.doFinal(v.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
    }

    private fun decrypt(s: String): String {
        val b = Base64.decode(s, Base64.NO_WRAP)
        val c = Cipher.getInstance(AES)
        c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, b, 0, 12))
        return String(c.doFinal(b, 12, b.size - 12), Charsets.UTF_8)
    }

    companion object {
        private const val ALIAS = "matchday-camera-secrets"
        private const val AES = "AES/GCM/NoPadding"
    }
}
