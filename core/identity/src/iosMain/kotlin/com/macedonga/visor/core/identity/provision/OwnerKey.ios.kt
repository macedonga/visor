package com.macedonga.visor.core.identity.provision

import com.macedonga.visor.core.identity.privateScalar
import com.macedonga.visor.core.protocol.P256
import com.macedonga.visor.core.protocol.secureRandomBytes
import kotlin.io.encoding.Base64

actual fun generateOwnerKey(): OwnerKey {
    while (true) {
        val scalar = secureRandomBytes(32)
        val publicKey = runCatching { P256.publicKey(scalar) }.getOrNull() ?: continue
        val der = PKCS8_P256_PREFIX + scalar
        val body = Base64.encode(der).chunked(64).joinToString("\n")
        val pem = "-----BEGIN PRIVATE KEY-----\n$body\n-----END PRIVATE KEY-----\n".encodeToByteArray()
        return OwnerKey(pem, publicKey)
    }
}

actual fun ownerKeyFromPem(pem: ByteArray): OwnerKey = OwnerKey(pem, P256.publicKey(privateScalar(pem)))

// RFC 5208 PrivateKeyInfo + RFC 5915 ECPrivateKey (id-ecPublicKey, prime256v1) up to the 32-byte scalar.
private val PKCS8_P256_PREFIX = byteArrayOf(
    0x30, 0x41,
    0x02, 0x01, 0x00,
    0x30, 0x13,
    0x06, 0x07, 0x2A, 0x86.toByte(), 0x48, 0xCE.toByte(), 0x3D, 0x02, 0x01,
    0x06, 0x08, 0x2A, 0x86.toByte(), 0x48, 0xCE.toByte(), 0x3D, 0x03, 0x01, 0x07,
    0x04, 0x27,
    0x30, 0x25,
    0x02, 0x01, 0x01,
    0x04, 0x20,
)
