@file:OptIn(ExperimentalForeignApi::class)

package com.macedonga.visor.core.identity.token

import com.macedonga.visor.core.identity.IdentityStore
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import platform.CoreFoundation.CFDataCreate
import platform.CoreFoundation.CFDataGetBytePtr
import platform.CoreFoundation.CFDataGetLength
import platform.CoreFoundation.CFDataRef
import platform.CoreFoundation.CFDictionaryCreateMutable
import platform.CoreFoundation.CFDictionarySetValue
import platform.CoreFoundation.CFMutableDictionaryRef
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFStringCreateWithCString
import platform.CoreFoundation.CFTypeRefVar
import platform.CoreFoundation.kCFBooleanTrue
import platform.CoreFoundation.kCFStringEncodingUTF8
import platform.CoreFoundation.kCFTypeDictionaryKeyCallBacks
import platform.CoreFoundation.kCFTypeDictionaryValueCallBacks
import platform.Security.SecItemAdd
import platform.Security.SecItemCopyMatching
import platform.Security.SecItemDelete
import platform.Security.errSecItemNotFound
import platform.Security.errSecSuccess
import platform.Security.kSecAttrAccessible
import platform.Security.kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
import platform.Security.kSecAttrAccount
import platform.Security.kSecAttrService
import platform.Security.kSecClass
import platform.Security.kSecClassGenericPassword
import platform.Security.kSecMatchLimit
import platform.Security.kSecMatchLimitOne
import platform.Security.kSecReturnData
import platform.Security.kSecValueData
import platform.posix.memcpy

/** A [WebLoginSource] keeping the Meta FRLA in the iPhone Keychain. */
fun WebLoginSource(service: String = IdentityStore.DEFAULT_SERVICE): WebLoginSource =
    WebLoginSource(KeychainTokenCache(service))

private class KeychainTokenCache(private val service: String) : TokenCache {

    override fun read(): String? {
        val query = query()
        CFDictionarySetValue(query, kSecReturnData, kCFBooleanTrue)
        CFDictionarySetValue(query, kSecMatchLimit, kSecMatchLimitOne)
        try {
            return memScoped {
                val result = alloc<CFTypeRefVar>()
                val status = SecItemCopyMatching(query, result.ptr)
                if (status == errSecItemNotFound || status != errSecSuccess) return@memScoped null
                val data: CFDataRef = result.value?.reinterpret() ?: return@memScoped null
                try {
                    val out = ByteArray(CFDataGetLength(data).toInt())
                    if (out.isNotEmpty()) out.usePinned { memcpy(it.addressOf(0), CFDataGetBytePtr(data), out.size.convert()) }
                    out.decodeToString().trim().ifEmpty { null }
                } finally {
                    CFRelease(data)
                }
            }
        } finally {
            CFRelease(query)
        }
    }

    override fun write(frla: String) {
        val query = query()
        try {
            SecItemDelete(query)
            val blob = frla.encodeToByteArray()
            val data = blob.usePinned { CFDataCreate(null, it.addressOf(0).reinterpret(), blob.size.convert()) }
            CFDictionarySetValue(query, kSecValueData, data)
            CFRelease(data)
            CFDictionarySetValue(query, kSecAttrAccessible, kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly)
            val status = SecItemAdd(query, null)
            check(status == errSecSuccess) { "the Keychain would not keep the Meta login ($status)" }
        } finally {
            CFRelease(query)
        }
    }

    override fun clear() {
        val query = query()
        try {
            SecItemDelete(query)
        } finally {
            CFRelease(query)
        }
    }

    private fun query(): CFMutableDictionaryRef {
        val query = checkNotNull(
            CFDictionaryCreateMutable(null, 8.convert(), kCFTypeDictionaryKeyCallBacks.ptr, kCFTypeDictionaryValueCallBacks.ptr),
        )
        CFDictionarySetValue(query, kSecClass, kSecClassGenericPassword)
        val serviceName = CFStringCreateWithCString(null, service, kCFStringEncodingUTF8)
        val account = CFStringCreateWithCString(null, ACCOUNT, kCFStringEncodingUTF8)
        CFDictionarySetValue(query, kSecAttrService, serviceName)
        CFDictionarySetValue(query, kSecAttrAccount, account)
        CFRelease(serviceName)
        CFRelease(account)
        return query
    }

    private companion object {
        const val ACCOUNT = "meta_login"
    }
}
