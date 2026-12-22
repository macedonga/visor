package com.macedonga.visor.core.protocol

// A passphrase's key and AES-GCM: PBKDF2WithHmacSHA256 and "AES/GCM/NoPadding" as JCA has them, on both phones.

/** PBKDF2 with HMAC-SHA256 over [passphrase] as UTF-8: [bytes] of key. */
expect fun pbkdf2Sha256(passphrase: CharArray, salt: ByteArray, iterations: Int, bytes: Int): ByteArray

/** AES-GCM with a 12-byte [iv]: the ciphertext and its 16-byte tag after it. */
expect fun aesGcmSeal(key: ByteArray, iv: ByteArray, aad: ByteArray, plain: ByteArray): ByteArray

/** [aesGcmSeal] undone, or null when the tag does not match. */
expect fun aesGcmOpen(key: ByteArray, iv: ByteArray, aad: ByteArray, sealed: ByteArray): ByteArray?
