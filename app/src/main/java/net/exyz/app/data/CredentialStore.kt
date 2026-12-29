package net.exyz.app.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.core.content.edit
import net.exyz.app.model.IdentityMode
import net.exyz.app.model.Site
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class Credentials(
    val username: String = "",
    val key: String = "",
    val accountId: String? = null,
) {
    val isSignedIn: Boolean get() = username.isNotEmpty() && key.isNotEmpty()

    companion object {
        val ANONYMOUS = Credentials()
    }
}

private fun Credentials.normalizedUsername() = username.trim().lowercase(java.util.Locale.ROOT)

internal fun Credentials.scopeId(): String = accountId?.let { "id:$it" } ?: normalizedUsername()

// Legacy Backups may lack a canonical ID. Keep that username distinct from an ID with the same text.
internal fun Credentials.identityFor(site: Site): String = when {
    !isSignedIn -> ""
    site.identityPolicy.identityMode == IdentityMode.SERVER_CANONICAL_WITH_ID && accountId != null -> "id:$accountId"
    else -> "user:${normalizedUsername()}"
}

internal fun Credentials.accountScope(): String? = if (isSignedIn) scopeId().takeIf { it.isNotBlank() } else null

class CredentialStore(context: Context, private val site: Site) {
    private val prefsName = "${site.id}_credentials"
    private val keyAlias = "${site.id}_credentials"
    private val prefs = context.applicationContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE)

    fun load(): Credentials? {
        val encrypted = prefs.getString(KEY_DATA, null) ?: return null
        val iv = prefs.getString(KEY_IV, null) ?: return null
        return try {
            val secretKey = existingKey()
            if (secretKey == null) {
                clear()
                return null
            }
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(
                Cipher.DECRYPT_MODE,
                secretKey,
                GCMParameterSpec(GCM_TAG_BITS, Base64.decode(iv, Base64.NO_WRAP)),
            )
            val plain = cipher.doFinal(Base64.decode(encrypted, Base64.NO_WRAP))
            val json = JSONObject(String(plain, Charsets.UTF_8))
            val credentials = Credentials(
                username = json.optString("username", ""),
                key = json.optString("key", ""),
                accountId = json.optString("accountId", "").takeIf { it.isNotBlank() },
            )
            if (credentials.isSignedIn) credentials else null
        } catch (_: Exception) {
            clear()
            null
        }
    }

    fun save(credentials: Credentials) {
        if (!credentials.isSignedIn) {
            clear()
            return
        }
        try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
            val payload = JSONObject()
                .put("username", credentials.username)
                .put("key", credentials.key)
                .apply { credentials.accountId?.takeIf { it.isNotBlank() }?.let { put("accountId", it) } }
                .toString()
            val ciphertext = cipher.doFinal(payload.toByteArray(Charsets.UTF_8))
            val saved = prefs.edit()
                .putString(KEY_IV, Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
                .putString(KEY_DATA, Base64.encodeToString(ciphertext, Base64.NO_WRAP))
                .commit()
            if (!saved) throw java.io.IOException("storage")
        } catch (e: java.security.GeneralSecurityException) {
            clear()
            throw java.io.IOException("storage", e)
        }
    }

    fun clear() {
        // Flush logout before returning so process death cannot restore the previous session.
        prefs.edit(commit = true) { clear() }
    }

    private fun existingKey(): SecretKey? {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        return (keyStore.getEntry(keyAlias, null) as? KeyStore.SecretKeyEntry)?.secretKey
    }

    private fun getOrCreateKey(): SecretKey {
        existingKey()?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                keyAlias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build(),
        )
        return generator.generateKey()
    }

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val KEY_DATA = "data"
        const val KEY_IV = "iv"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val GCM_TAG_BITS = 128
    }
}
