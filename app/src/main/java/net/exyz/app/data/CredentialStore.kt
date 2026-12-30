package net.exyz.app.data

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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

internal class UnconfirmedCredentialCommit : java.io.IOException("storage")

class CredentialStore(context: Context, private val site: Site) {
    private val prefsName = "${site.id}_credentials"
    private val keyAlias = "${site.id}_credentials"
    private val prefs = context.applicationContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE)

    fun load(): Credentials? = loadForBackup()

    // Only a genuinely absent record is a guest. A read never repairs or deletes storage.
    internal fun loadForBackup(): Credentials? = synchronized(prefs) {
        if (unconfirmed[site.ordinal]) throw java.io.IOException("storage")
        val encrypted = prefs.getString(KEY_DATA, null)
        val iv = prefs.getString(KEY_IV, null)
        if (encrypted == null && iv == null) return@synchronized null
        if (encrypted == null || iv == null) throw java.io.IOException("storage")
        val secretKey = existingKey() ?: throw java.io.IOException("storage")
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(
            Cipher.DECRYPT_MODE,
            secretKey,
            GCMParameterSpec(GCM_TAG_BITS, Base64.decode(iv, Base64.NO_WRAP)),
        )
        val plain = cipher.doFinal(Base64.decode(encrypted, Base64.NO_WRAP))
        val json = JSONObject(String(plain, Charsets.UTF_8))
        Credentials(
            username = json.getString("username"),
            key = json.getString("key"),
            accountId = json.optString("accountId", "").takeIf { it.isNotBlank() },
        ).also { if (!it.isSignedIn) throw java.io.IOException("storage") }
    }

    // Sign-in verifies the session epoch and activates the account synchronously around save.
    // Acquire the suspending lock before entering that section, never inside it.
    internal class Writer private constructor() {
        fun save(store: CredentialStore, credentials: Credentials) = synchronized(store.prefs) {
            store.saveLocked(credentials)
        }

        fun clear(store: CredentialStore) = synchronized(store.prefs) {
            store.clearLocked()
        }

        companion object {
            private val lock = Mutex()
            private val writer = Writer()

            suspend fun <T> withLock(action: suspend Writer.() -> T): T = lock.withLock { writer.action() }
        }
    }

    suspend fun save(credentials: Credentials) = Writer.withLock { save(this@CredentialStore, credentials) }

    internal suspend fun restore(credentials: Credentials, expected: BackupAccount?) = Writer.withLock {
        if (loadForBackup()?.let { BackupAccount.fromCredentials(site, it) } != expected) throw RestoreConflict()
        save(this@CredentialStore, credentials)
    }

    private fun saveLocked(credentials: Credentials) {
        if (!credentials.isSignedIn) {
            clearLocked()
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
            commitLocked(prefs.edit()
                .putString(KEY_IV, Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
                .putString(KEY_DATA, Base64.encodeToString(ciphertext, Base64.NO_WRAP)))
        } catch (e: java.security.GeneralSecurityException) {
            throw java.io.IOException("storage", e)
        }
    }

    suspend fun clear() = Writer.withLock { synchronized(prefs) { clearLocked() } }

    private fun clearLocked() {
        commitLocked(prefs.edit().clear())
    }

    private fun commitLocked(editor: SharedPreferences.Editor) {
        // Even a failed commit can publish its in-memory map to every instance in this process.
        unconfirmed[site.ordinal] = true
        val saved = try {
            editor.commit()
        } catch (_: Exception) {
            throw UnconfirmedCredentialCommit()
        }
        if (!saved) throw UnconfirmedCredentialCommit()
        unconfirmed[site.ordinal] = false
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
        val unconfirmed = BooleanArray(Site.entries.size)
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val KEY_DATA = "data"
        const val KEY_IV = "iv"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val GCM_TAG_BITS = 128
    }
}
