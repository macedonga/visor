@file:OptIn(ExperimentalForeignApi::class)

package com.macedonga.visor.core.link

import com.macedonga.visor.core.protocol.secureRandomBytes
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import kotlinx.serialization.Serializable
import platform.CoreFoundation.CFArrayGetCount
import platform.CoreFoundation.CFArrayGetValueAtIndex
import platform.CoreFoundation.CFArrayRef
import platform.CoreFoundation.CFDataCreate
import platform.CoreFoundation.CFDataGetBytePtr
import platform.CoreFoundation.CFDataGetLength
import platform.CoreFoundation.CFDataRef
import platform.CoreFoundation.CFDictionaryCreateMutable
import platform.CoreFoundation.CFDictionarySetValue
import platform.CoreFoundation.CFMutableDictionaryRef
import platform.CoreFoundation.CFNumberCreate
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFRetain
import platform.CoreFoundation.CFStringCreateWithCString
import platform.CoreFoundation.CFTypeRef
import platform.CoreFoundation.CFTypeRefVar
import platform.CoreFoundation.kCFBooleanTrue
import platform.CoreFoundation.kCFNumberIntType
import platform.CoreFoundation.kCFStringEncodingUTF8
import platform.CoreFoundation.kCFTypeDictionaryKeyCallBacks
import platform.CoreFoundation.kCFTypeDictionaryValueCallBacks
import platform.Security.SecCertificateCopyData
import platform.Security.SecCertificateCreateWithData
import platform.Security.SecCertificateRefVar
import platform.Security.SecIdentityCopyCertificate
import platform.Security.SecIdentityRef
import platform.Security.SecItemAdd
import platform.Security.SecItemCopyMatching
import platform.Security.SecItemDelete
import platform.Security.SecKeyCopyExternalRepresentation
import platform.Security.SecKeyCopyPublicKey
import platform.Security.SecKeyCreateRandomKey
import platform.Security.SecKeyCreateSignature
import platform.Security.errSecInteractionNotAllowed
import platform.Security.errSecItemNotFound
import platform.Security.errSecSuccess
import platform.Security.kSecAttrAccessible
import platform.Security.kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
import platform.Security.kSecAttrAccount
import platform.Security.kSecAttrApplicationTag
import platform.Security.kSecAttrIsPermanent
import platform.Security.kSecAttrKeySizeInBits
import platform.Security.kSecAttrKeyType
import platform.Security.kSecAttrKeyTypeECSECPrimeRandom
import platform.Security.kSecAttrLabel
import platform.Security.kSecAttrService
import platform.Security.kSecClass
import platform.Security.kSecClassCertificate
import platform.Security.kSecClassGenericPassword
import platform.Security.kSecClassIdentity
import platform.Security.kSecClassKey
import platform.Security.kSecKeyAlgorithmECDSASignatureMessageX962SHA256
import platform.Security.kSecMatchLimit
import platform.Security.kSecMatchLimitAll
import platform.Security.kSecMatchLimitOne
import platform.Security.kSecPrivateKeyAttrs
import platform.Security.kSecReturnData
import platform.Security.kSecReturnRef
import platform.Security.kSecValueData
import platform.Security.kSecValueRef
import platform.posix.memcpy

/** The iPhone's identity: its key in the Keychain, the certificate over it, and the two as iOS hands them to TLS. */
actual class LinkIdentity internal constructor(actual val id: String, val certificate: ByteArray, internal val tls: SecIdentityRef) {
    actual val keyHash: ByteArray = sha256(spkiOf(certificate))
}

/** The Keychain cannot be read yet: iOS started Visor after a restart, before the iPhone was first unlocked. */
class LinkKeychainLocked : IllegalStateException("the Keychain opens once the iPhone is first unlocked")

/**
 * Where the identity lives on an iPhone: a P-256 key made in the Keychain and never leaving it, the certificate it
 * signed beside it, so iOS pairs them as an identity, and the id with the certificate's bytes as a generic password.
 * All readable after the first unlock, and never restored to another device.
 */
internal object KeychainIdentity {
    private const val SERVICE = "com.macedonga.visor.link"
    private const val ACCOUNT = "identity"
    private const val TAG = "com.macedonga.visor.link.key"
    private const val LABEL = "Visor link"

    @Serializable
    private class Stored(val id: String, val certificate: String)

    fun load(): LinkIdentity {
        val stored = readStored()?.let { runCatching { LinkJson.decodeFromString(Stored.serializer(), it.decodeToString()) }.getOrNull() }
        val certificate = stored?.certificate?.unbase64()
        if (stored != null && certificate != null) find(certificate)?.let { return LinkIdentity(stored.id, certificate, it) }
        return create()
    }

    private fun create(): LinkIdentity {
        forget()
        val key = dictionary().let { attributes ->
            val private = dictionary()
            CFDictionarySetValue(private, kSecAttrIsPermanent, kCFBooleanTrue)
            withData(TAG.encodeToByteArray()) { CFDictionarySetValue(private, kSecAttrApplicationTag, it) }
            CFDictionarySetValue(private, kSecAttrAccessible, kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly)
            CFDictionarySetValue(attributes, kSecAttrKeyType, kSecAttrKeyTypeECSECPrimeRandom)
            val bits = memScoped {
                val value = alloc<IntVar>()
                value.value = 256
                CFNumberCreate(null, kCFNumberIntType, value.ptr)
            }
            CFDictionarySetValue(attributes, kSecAttrKeySizeInBits, bits)
            CFRelease(bits)
            CFDictionarySetValue(attributes, kSecPrivateKeyAttrs, private)
            CFRelease(private)
            try {
                SecKeyCreateRandomKey(attributes, null)
            } finally {
                CFRelease(attributes)
            }
        } ?: throw locked() ?: error("the Keychain would not make a key")
        val certificate = try {
            val public = checkNotNull(SecKeyCopyPublicKey(key)) { "a key without its public half" }
            val point = try {
                bytes(checkNotNull(SecKeyCopyExternalRepresentation(public, null)) { "the public key would not export" })
            } finally {
                CFRelease(public)
            }
            check(point.size == 65 && point[0] == 4.toByte()) { "not a P-256 point" }
            val body = certificateBody(point.copyOfRange(1, 65), serial(secureRandomBytes(8)))
            val signature = withData(body) { data ->
                bytes(checkNotNull(SecKeyCreateSignature(key, kSecKeyAlgorithmECDSASignatureMessageX962SHA256, data, null)) { "could not sign" })
            }
            certificate(body, signature)
        } finally {
            CFRelease(key)
        }
        val added = withData(certificate) { SecCertificateCreateWithData(null, it) } ?: error("iOS read no certificate in what it signed")
        try {
            val query = dictionary(kSecClassCertificate)
            CFDictionarySetValue(query, kSecValueRef, added)
            label(query)
            CFDictionarySetValue(query, kSecAttrAccessible, kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly)
            status(SecItemAdd(query, null).also { CFRelease(query) }, "keep the certificate")
        } finally {
            CFRelease(added)
        }
        val id = random(6).base64()
        writeStored(LinkJson.encodeToString(Stored.serializer(), Stored(id, certificate.base64())).encodeToByteArray())
        val tls = find(certificate) ?: error("iOS made no identity of the key and its certificate")
        return LinkIdentity(id, certificate, tls)
    }

    /** The identity whose certificate is [certificate], kept for the app's life. */
    private fun find(certificate: ByteArray): SecIdentityRef? {
        val query = dictionary(kSecClassIdentity)
        CFDictionarySetValue(query, kSecReturnRef, kCFBooleanTrue)
        CFDictionarySetValue(query, kSecMatchLimit, kSecMatchLimitAll)
        try {
            return memScoped {
                val result = alloc<CFTypeRefVar>()
                val status = SecItemCopyMatching(query, result.ptr)
                if (status == errSecItemNotFound) return@memScoped null
                status(status, "read the identities")
                val all: CFArrayRef = checkNotNull(result.value).reinterpret()
                try {
                    (0 until CFArrayGetCount(all)).firstNotNullOfOrNull { i ->
                        val identity: SecIdentityRef = checkNotNull(CFArrayGetValueAtIndex(all, i)).reinterpret()
                        identity.takeIf { certificateOf(it)?.contentEquals(certificate) == true }?.also { CFRetain(it) }
                    }
                } finally {
                    CFRelease(all)
                }
            }
        } finally {
            CFRelease(query)
        }
    }

    private fun certificateOf(identity: SecIdentityRef): ByteArray? = memScoped {
        val certificate = alloc<SecCertificateRefVar>()
        if (SecIdentityCopyCertificate(identity, certificate.ptr) != errSecSuccess) return@memScoped null
        val ref = certificate.value ?: return@memScoped null
        try {
            SecCertificateCopyData(ref)?.let(::bytes)
        } finally {
            CFRelease(ref)
        }
    }

    // What an earlier identity left, so a new one is not paired with an old key.
    private fun forget() {
        dictionary(kSecClassKey).let { query ->
            withData(TAG.encodeToByteArray()) { CFDictionarySetValue(query, kSecAttrApplicationTag, it) }
            locking(SecItemDelete(query))
            CFRelease(query)
        }
        dictionary(kSecClassCertificate).let { query ->
            label(query)
            locking(SecItemDelete(query))
            CFRelease(query)
        }
        password().let { query ->
            locking(SecItemDelete(query))
            CFRelease(query)
        }
    }

    private fun readStored(): ByteArray? {
        val query = password()
        CFDictionarySetValue(query, kSecReturnData, kCFBooleanTrue)
        CFDictionarySetValue(query, kSecMatchLimit, kSecMatchLimitOne)
        try {
            return memScoped {
                val result = alloc<CFTypeRefVar>()
                val status = SecItemCopyMatching(query, result.ptr)
                if (status == errSecItemNotFound) return@memScoped null
                status(status, "read the identity")
                bytes(checkNotNull(result.value).reinterpret())
            }
        } finally {
            CFRelease(query)
        }
    }

    private fun writeStored(value: ByteArray) {
        val query = password()
        try {
            withData(value) { CFDictionarySetValue(query, kSecValueData, it) }
            CFDictionarySetValue(query, kSecAttrAccessible, kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly)
            status(SecItemAdd(query, null), "keep the identity")
        } finally {
            CFRelease(query)
        }
    }

    private fun password(): CFMutableDictionaryRef = dictionary(kSecClassGenericPassword).also { query ->
        string(SERVICE) { CFDictionarySetValue(query, kSecAttrService, it) }
        string(ACCOUNT) { CFDictionarySetValue(query, kSecAttrAccount, it) }
    }

    private fun label(query: CFMutableDictionaryRef) = string(LABEL) { CFDictionarySetValue(query, kSecAttrLabel, it) }

    private fun dictionary(kind: CFTypeRef? = null): CFMutableDictionaryRef = checkNotNull(
        CFDictionaryCreateMutable(null, 8.convert(), kCFTypeDictionaryKeyCallBacks.ptr, kCFTypeDictionaryValueCallBacks.ptr),
    ).also { if (kind != null) CFDictionarySetValue(it, kSecClass, kind) }

    private fun status(status: Int, what: String) {
        if (status == errSecInteractionNotAllowed) throw LinkKeychainLocked()
        check(status == errSecSuccess) { "the Keychain would not $what ($status)" }
    }

    private fun locking(status: Int) {
        if (status == errSecInteractionNotAllowed) throw LinkKeychainLocked()
    }

    // SecKeyCreateRandomKey says no more than null; before the first unlock that is the Keychain still shut.
    private fun locked(): LinkKeychainLocked? = runCatching { readStored() }.exceptionOrNull() as? LinkKeychainLocked

    private inline fun <T> withData(value: ByteArray, use: (CFDataRef?) -> T): T {
        val data = value.usePinned { CFDataCreate(null, if (value.isEmpty()) null else it.addressOf(0).reinterpret(), value.size.convert()) }
        try {
            return use(data)
        } finally {
            if (data != null) CFRelease(data)
        }
    }

    private inline fun string(value: String, use: (CPointer<*>?) -> Unit) {
        val text = CFStringCreateWithCString(null, value, kCFStringEncodingUTF8)
        try {
            use(text)
        } finally {
            if (text != null) CFRelease(text)
        }
    }

    /** The bytes, and the CFData released. */
    private fun bytes(data: CFDataRef): ByteArray {
        try {
            val out = ByteArray(CFDataGetLength(data).toInt())
            if (out.isNotEmpty()) out.usePinned { memcpy(it.addressOf(0), CFDataGetBytePtr(data), out.size.convert()) }
            return out
        } finally {
            CFRelease(data)
        }
    }
}
