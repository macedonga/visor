package com.macedonga.visor.core.identity

import java.io.ByteArrayInputStream
import java.math.BigInteger
import java.security.cert.CertificateFactory
import java.security.interfaces.ECPublicKey

/** The 64 raw bytes, X then Y, of the EC key in a device certificate, as svc36's IdentityResponse carries it. */
fun devicePublicKey(certDer: ByteArray): ByteArray? = runCatching {
    val cert = CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(certDer))
    point64(cert.publicKey as ECPublicKey)
}.getOrNull()

internal fun point64(key: ECPublicKey): ByteArray = key.w.affineX.to32() + key.w.affineY.to32()

/** 32 bytes, big endian, left padded. */
internal fun BigInteger.to32(): ByteArray {
    val bytes = toByteArray()
    return when {
        bytes.size == 32 -> bytes
        bytes.size == 33 && bytes[0] == 0.toByte() -> bytes.copyOfRange(1, 33)
        bytes.size < 32 -> ByteArray(32 - bytes.size) + bytes
        else -> throw CredentialsException("the value does not fit a P-256 coordinate")
    }
}
