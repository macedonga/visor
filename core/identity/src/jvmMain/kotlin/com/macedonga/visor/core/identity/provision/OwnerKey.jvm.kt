package com.macedonga.visor.core.identity.provision

import com.macedonga.visor.core.identity.point64
import com.macedonga.visor.core.identity.publicKeyOf
import com.macedonga.visor.core.identity.readPrivateKeyPem
import java.security.KeyPairGenerator
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.util.Base64

actual fun generateOwnerKey(): OwnerKey {
    val generator = KeyPairGenerator.getInstance("EC")
    generator.initialize(ECGenParameterSpec("secp256r1"))
    val pair = generator.generateKeyPair()
    val body = Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(pair.private.encoded)
    val pem = "-----BEGIN PRIVATE KEY-----\n$body\n-----END PRIVATE KEY-----\n".toByteArray(Charsets.US_ASCII)
    return OwnerKey(pem, point64(pair.public as ECPublicKey))
}

actual fun ownerKeyFromPem(pem: ByteArray): OwnerKey = OwnerKey(pem, publicKeyOf(readPrivateKeyPem(pem)))
