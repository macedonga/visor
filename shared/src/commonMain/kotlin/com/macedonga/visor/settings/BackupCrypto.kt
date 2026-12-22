package com.macedonga.visor.settings

import com.macedonga.visor.core.protocol.aesGcmOpen
import com.macedonga.visor.core.protocol.aesGcmSeal
import com.macedonga.visor.core.protocol.pbkdf2Sha256
import com.macedonga.visor.core.protocol.secureRandomBytes
import kotlin.io.encoding.Base64
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/** Wrong passphrase or tampered ciphertext when opening an encrypted backup. */
class WrongPassphraseException(cause: Throwable? = null) : Exception("wrong passphrase or damaged backup", cause)

/** The encrypted backup envelope is malformed or uses unsupported parameters. */
class InvalidBackupException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Passphrase-based encryption for backups that carry keys and credentials, the same bytes on both phones.
 * Uses PBKDF2-HMAC-SHA256 (600,000 iterations) and AES-256-GCM with the envelope parameters bound as AAD.
 */
object BackupCrypto {
    const val MIN_PASSPHRASE_LENGTH = 8

    private const val VERSION = 1
    private const val KDF = "PBKDF2WithHmacSHA256"
    private const val CIPHER = "AES/GCM/NoPadding"
    private const val ITERATIONS = 600_000
    private const val MIN_ITERATIONS = 10_000
    private const val MAX_ITERATIONS = 5_000_000
    private const val KEY_BYTES = 32
    private const val SALT_BYTES = 16
    private const val IV_BYTES = 12
    private const val TAG_BYTES = 16

    // Padding is written and, as java.util.Base64 does, not required.
    private val base64 = Base64.Default.withPadding(Base64.PaddingOption.PRESENT_OPTIONAL)

    fun isEncrypted(json: JsonObject): Boolean = json.optFlag("encrypted")

    /** The envelope for [payload], the backup's JSON as text; [saved] is its time, kept outside. */
    fun encrypt(payload: String, saved: String, passphrase: CharArray): JsonObject {
        require(passphrase.size >= MIN_PASSPHRASE_LENGTH) { "passphrase too short" }
        val salt = secureRandomBytes(SALT_BYTES)
        val iv = secureRandomBytes(IV_BYTES)
        val saltB64 = base64.encode(salt)
        val ivB64 = base64.encode(iv)
        val keyBytes = pbkdf2Sha256(passphrase, salt, ITERATIONS, KEY_BYTES)
        val plaintext = payload.encodeToByteArray()
        return try {
            val ciphertext = aesGcmSeal(keyBytes, iv, aad(KDF, ITERATIONS, saltB64), plaintext)
            buildJsonObject {
                put("visor", VERSION)
                put("encrypted", true)
                put("saved", saved)
                put("kdf", KDF)
                put("iterations", ITERATIONS)
                put("salt", saltB64)
                put("cipher", CIPHER)
                put("iv", ivB64)
                put("ciphertext", base64.encode(ciphertext))
            }
        } finally {
            keyBytes.fill(0)
            plaintext.fill(0)
        }
    }

    /** The backup inside [envelope], as JSON text. */
    fun decrypt(envelope: JsonObject, passphrase: CharArray): String {
        if (!isEncrypted(envelope)) throw InvalidBackupException("backup is not encrypted")
        val version = envelope.optInt("visor") ?: -1
        if (version != VERSION) throw InvalidBackupException("unsupported backup version: $version")
        val kdf = envelope.optText("kdf")
        val cipherName = envelope.optText("cipher")
        val iterations = envelope.optInt("iterations") ?: -1
        if (kdf != KDF) throw InvalidBackupException("unsupported KDF: $kdf")
        if (cipherName != CIPHER) throw InvalidBackupException("unsupported cipher: $cipherName")
        if (iterations !in MIN_ITERATIONS..MAX_ITERATIONS) throw InvalidBackupException("invalid KDF iterations: $iterations")

        val saltB64 = envelope.optText("salt")
        val salt = decodeBase64(saltB64, "salt")
        val iv = decodeBase64(envelope.optText("iv"), "iv")
        val ciphertext = decodeBase64(envelope.optText("ciphertext"), "ciphertext")
        if (salt.size != SALT_BYTES) throw InvalidBackupException("invalid salt length")
        if (iv.size != IV_BYTES) throw InvalidBackupException("invalid IV length")
        if (ciphertext.size <= TAG_BYTES) throw InvalidBackupException("invalid ciphertext length")

        val keyBytes = pbkdf2Sha256(passphrase, salt, iterations, KEY_BYTES)
        var plaintext: ByteArray? = null
        try {
            plaintext = aesGcmOpen(keyBytes, iv, aad(kdf, iterations, saltB64), ciphertext) ?: throw WrongPassphraseException()
            val text = plaintext.decodeToString()
            val parsed = runCatching { Json.parseToJsonElement(text).jsonObject }
                .getOrElse { throw InvalidBackupException("decrypted payload is not valid JSON", it) }
            if ("visor" !in parsed) throw InvalidBackupException("decrypted payload is not a Visor backup")
            return text
        } finally {
            keyBytes.fill(0)
            plaintext?.fill(0)
        }
    }

    private fun aad(kdf: String, iterations: Int, saltB64: String): ByteArray =
        "visor-backup:$VERSION:$kdf:$iterations:$saltB64".encodeToByteArray()

    private fun decodeBase64(text: String, field: String): ByteArray {
        if (text.isEmpty()) throw InvalidBackupException("missing $field")
        return try {
            base64.decode(text)
        } catch (error: IllegalArgumentException) {
            throw InvalidBackupException("invalid base64 in $field", error)
        }
    }
}

// Read the way org.json's optString, optInt and optBoolean read, so both phones take the same files.

internal fun JsonObject.optText(name: String): String = (this[name] as? JsonPrimitive)?.content.orEmpty()

internal fun JsonObject.optInt(name: String): Int? = (this[name] as? JsonPrimitive)?.content?.toDoubleOrNull()?.toInt()

internal fun JsonObject.optFlag(name: String, default: Boolean = false): Boolean =
    (this[name] as? JsonPrimitive)?.content?.lowercase()?.let { if (it == "true") true else if (it == "false") false else null } ?: default
