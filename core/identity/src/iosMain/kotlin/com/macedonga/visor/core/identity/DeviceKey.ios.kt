@file:OptIn(ExperimentalForeignApi::class)

package com.macedonga.visor.core.identity

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import platform.CoreFoundation.CFDataCreate
import platform.CoreFoundation.CFDataGetBytePtr
import platform.CoreFoundation.CFDataGetLength
import platform.CoreFoundation.CFRelease
import platform.Security.SecCertificateCopyKey
import platform.Security.SecCertificateCreateWithData
import platform.Security.SecKeyCopyExternalRepresentation
import platform.posix.memcpy

/** The 64 raw bytes, X then Y, of the EC key in a device certificate, as svc36's IdentityResponse carries it. */
fun devicePublicKey(certDer: ByteArray): ByteArray? {
    if (certDer.isEmpty()) return null
    val data = certDer.usePinned { CFDataCreate(null, it.addressOf(0).reinterpret(), certDer.size.convert()) } ?: return null
    try {
        val cert = SecCertificateCreateWithData(null, data) ?: return null
        try {
            val key = SecCertificateCopyKey(cert) ?: return null
            try {
                val point = SecKeyCopyExternalRepresentation(key, null) ?: return null
                try {
                    val out = ByteArray(CFDataGetLength(point).toInt())
                    if (out.isNotEmpty()) out.usePinned { memcpy(it.addressOf(0), CFDataGetBytePtr(point), out.size.convert()) }
                    // An EC public key exports as 04 ‖ x ‖ y.
                    return if (out.size == 65 && out[0] == 4.toByte()) out.copyOfRange(1, 65) else null
                } finally {
                    CFRelease(point)
                }
            } finally {
                CFRelease(key)
            }
        } finally {
            CFRelease(cert)
        }
    } finally {
        CFRelease(data)
    }
}
