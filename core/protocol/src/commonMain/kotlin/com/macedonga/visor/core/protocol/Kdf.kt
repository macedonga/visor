package com.macedonga.visor.core.protocol

/** AirShield key schedule. */
object Kdf {

    private val AIRSHIELD_INFO: ByteArray = "AirShield".encodeToByteArray()
    private val HMAC_DERIVE_LABEL: ByteArray = "hmac_derive".encodeToByteArray()

    // QCS7 info: "AirShield" in a 128-byte label, then u32 32 and u32 256 (libairshield HKDF::getQcs7HkdfInfo).
    private val QCS7_INFO: ByteArray = AIRSHIELD_INFO.copyOf(128) + byteArrayOf(32, 0, 0, 0, 0, 1, 0, 0)

    /** EncryptionParameters flag 0x04: a separate HMAC key. The Neural Band offers 27, without it. */
    const val MULTIKEY: Int = 4

    /**
     * EncryptionParameters flags 0x02, 0x08 and 0x10: the raw secret as key material, the frame byte and the MAC word.
     * Firmware from before them, such as 52320470040500100, offers 5 and has none of the three (#152).
     */
    const val MODERN: Int = 0x02 or 0x08 or 0x10

    /** QuirksMode 1 (QCS7), sent by Ray-Ban Meta Burbank Audio: the HKDF expand takes [QCS7_INFO], the MAC word ends in 1. */
    const val QUIRKS_QCS7: Int = 1

    /** One direction's key set. */
    fun deriveDirectionKeys(
        ecdhSecret: ByteArray,
        nonce: ByteArray,
        seed: ByteArray,
        preambleIv: ByteArray,
        // Without Multikey on both ends the AES key is the HMAC key too.
        multikey: Boolean = true,
        quirks: Int = 0,
        // Without [MODERN] the key material is the secret's hash, which also joins both salts (libairshield-securer).
        legacy: Boolean = false,
    ): SessionKeys {
        require(ecdhSecret.size == 32) { "ECDH secret must be 32 bytes, got ${ecdhSecret.size}" }
        require(preambleIv.size == 16) { "preamble IV must be 16 bytes, got ${preambleIv.size}" }

        val info = if (quirks == QUIRKS_QCS7) QCS7_INFO else AIRSHIELD_INFO
        val ikm = if (legacy) sha256(ecdhSecret) else ecdhSecret
        val salted = if (legacy) ikm else ByteArray(0)
        val aesSalt = sha256(salted, nonce, seed)
        val aesKey = hkdfExpand(hkdfExtract(aesSalt, ikm), info)
        if (!multikey) return SessionKeys(aesKey = aesKey, hmacKey = aesKey, iv = preambleIv)
        val hmacSalt = sha256(seed, nonce, HMAC_DERIVE_LABEL, salted)
        val hmacKey = hkdfExpand(hkdfExtract(hmacSalt, ikm), info)
        return SessionKeys(aesKey = aesKey, hmacKey = hmacKey, iv = preambleIv)
    }

    private fun hkdfExtract(salt: ByteArray, ikm: ByteArray): ByteArray = hmacSha256(salt, ikm)

    // RFC 5869 T(1): one HMAC-SHA256 block is the whole 32-byte key.
    private fun hkdfExpand(prk: ByteArray, info: ByteArray): ByteArray = hmacSha256(prk, info + byteArrayOf(1))
}

/** One direction's key set: AES-256, HMAC-SHA256, and the initial CBC IV. */
class SessionKeys(
    /** 32 bytes. */
    val aesKey: ByteArray,
    /** 32 bytes. */
    val hmacKey: ByteArray,
    /** 16 bytes, the preamble nonce, which is this direction's initial CBC IV. */
    val iv: ByteArray,
)
