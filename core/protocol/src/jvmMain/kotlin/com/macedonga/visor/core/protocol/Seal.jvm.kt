package com.macedonga.visor.core.protocol

import java.security.GeneralSecurityException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

actual fun pbkdf2Sha256(passphrase: CharArray, salt: ByteArray, iterations: Int, bytes: Int): ByteArray {
    val spec = PBEKeySpec(passphrase, salt, iterations, bytes * 8)
    return try {
        SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
    } finally {
        spec.clearPassword()
    }
}

private fun gcm(mode: Int, key: ByteArray, iv: ByteArray, aad: ByteArray): Cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
    init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
    updateAAD(aad)
}

actual fun aesGcmSeal(key: ByteArray, iv: ByteArray, aad: ByteArray, plain: ByteArray): ByteArray =
    gcm(Cipher.ENCRYPT_MODE, key, iv, aad).doFinal(plain)

actual fun aesGcmOpen(key: ByteArray, iv: ByteArray, aad: ByteArray, sealed: ByteArray): ByteArray? = try {
    gcm(Cipher.DECRYPT_MODE, key, iv, aad).doFinal(sealed)
} catch (_: GeneralSecurityException) {
    null
}
