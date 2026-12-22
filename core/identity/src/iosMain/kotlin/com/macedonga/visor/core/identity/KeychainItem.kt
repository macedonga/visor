@file:OptIn(ExperimentalForeignApi::class)

package com.macedonga.visor.core.identity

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
import platform.Security.errSecInteractionNotAllowed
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

/**
 * The Keychain cannot be read yet: iOS started Visor after a restart, before the person first unlocked the iPhone.
 * Read again once iOS posts UIApplicationProtectedDataDidBecomeAvailable.
 */
class KeychainLocked : IllegalStateException("the Keychain opens once the iPhone is first unlocked")

/** One generic password in the Keychain, readable after the first unlock and never restored to another device. */
class KeychainItem(private val service: String, private val account: String) {

    /** What it holds, null when nothing is kept; [KeychainLocked] before the first unlock. */
    fun read(): ByteArray? {
        val query = query()
        CFDictionarySetValue(query, kSecReturnData, kCFBooleanTrue)
        CFDictionarySetValue(query, kSecMatchLimit, kSecMatchLimitOne)
        try {
            return memScoped {
                val result = alloc<CFTypeRefVar>()
                val status = SecItemCopyMatching(query, result.ptr)
                if (status == errSecItemNotFound) return@memScoped null
                if (status == errSecInteractionNotAllowed) throw KeychainLocked()
                check(status == errSecSuccess) { "the Keychain would not read $account ($status)" }
                val data: CFDataRef = checkNotNull(result.value).reinterpret()
                try {
                    val out = ByteArray(CFDataGetLength(data).toInt())
                    if (out.isNotEmpty()) out.usePinned { memcpy(it.addressOf(0), CFDataGetBytePtr(data), out.size.convert()) }
                    out
                } finally {
                    CFRelease(data)
                }
            }
        } finally {
            CFRelease(query)
        }
    }

    /** Keeps [bytes] in place of what it held; [KeychainLocked] before the first unlock. */
    fun write(bytes: ByteArray) {
        val query = query()
        try {
            val deleted = SecItemDelete(query)
            if (deleted == errSecInteractionNotAllowed) throw KeychainLocked()
            val data = bytes.usePinned { CFDataCreate(null, if (bytes.isEmpty()) null else it.addressOf(0).reinterpret(), bytes.size.convert()) }
            CFDictionarySetValue(query, kSecValueData, data)
            CFRelease(data)
            CFDictionarySetValue(query, kSecAttrAccessible, kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly)
            val status = SecItemAdd(query, null)
            if (status == errSecInteractionNotAllowed) throw KeychainLocked()
            check(status == errSecSuccess) { "the Keychain would not keep $account ($status)" }
        } finally {
            CFRelease(query)
        }
    }

    fun delete() {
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
        val accountName = CFStringCreateWithCString(null, account, kCFStringEncodingUTF8)
        CFDictionarySetValue(query, kSecAttrService, serviceName)
        CFDictionarySetValue(query, kSecAttrAccount, accountName)
        CFRelease(serviceName)
        CFRelease(accountName)
        return query
    }
}
