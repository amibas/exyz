package net.exyz.app.data

import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.BadPaddingException
import javax.crypto.Cipher
import javax.crypto.IllegalBlockSizeException
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

private const val KDF = "PBKDF2WithHmacSHA256"
private const val ITERATIONS = 600_000
private const val CIPHER = "AES/GCM/NoPadding"
private const val SALT_BYTES = 16
private const val IV_BYTES = 12
private const val TAG_BYTES = 16
private val secureRandom by lazy { SecureRandom() }

internal fun encryptBackup(info: BackupFileInfo, payload: BackupJsonObject, passphrase: CharArray): BackupJsonObject {
    val salt = ByteArray(SALT_BYTES).also(secureRandom::nextBytes)
    val iv = ByteArray(IV_BYTES).also(secureRandom::nextBytes)
    val encoder = Base64.getEncoder()
    val envelope = EncryptedBackupHeader(info, KDF, ITERATIONS, encoder.encodeToString(salt), CIPHER, encoder.encodeToString(iv))
    val plaintext = writeBackupJson(payload).encodeToByteArray()
    val ciphertext = try {
        envelope.crypt(Cipher.ENCRYPT_MODE, passphrase, salt, iv, plaintext)
    } finally {
        plaintext.fill(0)
    }
    return backupObject(
        "schemaVersion" to info.schemaVersion,
        "exportedAt" to info.exportedAt,
        "encrypted" to true,
        "kdf" to envelope.kdf,
        "iterations" to envelope.iterations,
        "salt" to envelope.salt,
        "cipher" to envelope.cipher,
        "iv" to envelope.iv,
        "ciphertext" to encoder.encodeToString(ciphertext),
    )
}

internal fun decryptBackup(info: BackupFileInfo, envelope: BackupJsonObject, passphrase: CharArray): BackupJsonObject {
    val header = EncryptedBackupHeader(
        info, envelope.string("kdf"), envelope.int("iterations"), envelope.string("salt"),
        envelope.string("cipher"), envelope.string("iv"),
    )
    // Bound work requested by an unauthenticated file before deriving the key.
    if (header.kdf != KDF || header.cipher != CIPHER || header.iterations !in 210_000..1_000_000) {
        throw BackupException.WrongPassphraseOrTampered()
    }
    val decoder = Base64.getDecoder()
    val salt: ByteArray
    val iv: ByteArray
    val ciphertext: ByteArray
    try {
        salt = decoder.decode(header.salt)
        iv = decoder.decode(header.iv)
        ciphertext = decoder.decode(envelope.string("ciphertext"))
    } catch (_: IllegalArgumentException) {
        throw BackupException.WrongPassphraseOrTampered()
    }
    if (salt.size < SALT_BYTES || iv.size != IV_BYTES || ciphertext.size < TAG_BYTES) {
        throw BackupException.WrongPassphraseOrTampered()
    }
    val plaintext = header.crypt(Cipher.DECRYPT_MODE, passphrase, salt, iv, ciphertext)
    return try {
        val json = try {
            plaintext.decodeToString(throwOnInvalidSequence = true)
        } catch (_: java.nio.charset.CharacterCodingException) {
            malformedBackup()
        }
        readBackupJson(json)
    } finally {
        plaintext.fill(0)
    }
}

private data class EncryptedBackupHeader(
    val info: BackupFileInfo,
    val kdf: String,
    val iterations: Int,
    val salt: String,
    val cipher: String,
    val iv: String,
) {
    // Version 1 authenticates this ordered UTF-8 JSON array, independent of envelope field order and whitespace.
    private fun aad() = writeBackupJson(listOf(
        info.schemaVersion, info.exportedAt, info.encrypted, kdf, iterations, salt, cipher, iv,
    )).encodeToByteArray()

    fun crypt(mode: Int, passphrase: CharArray, saltBytes: ByteArray, ivBytes: ByteArray, input: ByteArray): ByteArray {
        val spec = PBEKeySpec(passphrase, saltBytes, iterations, 256)
        try {
            val key = SecretKeyFactory.getInstance(KDF).generateSecret(spec).encoded
            try {
                val aes = Cipher.getInstance(CIPHER)
                aes.init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BYTES * 8, ivBytes))
                aes.updateAAD(aad())
                return aes.doFinal(input)
            } finally {
                key.fill(0)
            }
        } catch (_: BadPaddingException) {
            throw BackupException.WrongPassphraseOrTampered()
        } catch (_: IllegalBlockSizeException) {
            throw BackupException.WrongPassphraseOrTampered()
        } catch (_: GeneralSecurityException) {
            throw BackupException.CryptographyUnavailable()
        } finally {
            spec.clearPassword()
        }
    }
}
