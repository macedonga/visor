package com.macedonga.visor.core.identity

import com.macedonga.visor.core.protocol.Monitor
import platform.Foundation.NSUserDefaults

/**
 * Where bundles live on an iPhone: one Keychain item, readable after the first unlock so the link can come back in the
 * background, and never restored to another device. The chosen serial is no secret and sits in the user defaults.
 * Before the first unlock the store reads as empty, and changes to it throw [KeychainLocked]: read it again once iOS
 * says protected data is available.
 */
actual class IdentityStore(private val service: String = DEFAULT_SERVICE) {

    private val monitor = Monitor()
    private val item = KeychainItem(service, ACCOUNT)

    actual fun all(): List<IdentityBundle> = try {
        kept()
    } catch (_: KeychainLocked) {
        emptyList()
    }

    actual fun load(serial: String): IdentityBundle? = all().firstOrNull { it.serial == serial }

    actual fun chosen(): IdentityBundle? {
        val bundles = all()
        val current = currentSerial()
        return bundles.firstOrNull { it.serial == current } ?: bundles.maxByOrNull { it.createdAt }
    }

    actual fun currentSerial(): String? = NSUserDefaults.standardUserDefaults.stringForKey(currentKey)?.trim()?.takeIf { it.isNotEmpty() }

    actual fun choose(serial: String) {
        NSUserDefaults.standardUserDefaults.setObject(serial, currentKey)
    }

    actual fun ownerKeyPem(): ByteArray? = all().firstOrNull()?.privateKeyPem

    // Each change starts from what the Keychain holds; a locked one throws rather than be rewritten from nothing.
    actual fun save(bundle: IdentityBundle) = monitor.locked {
        write(kept().filter { it.serial != bundle.serial } + bundle)
    }

    actual fun update(serial: String, change: (IdentityBundle) -> IdentityBundle): Boolean = monitor.locked {
        val bundles = kept()
        val old = bundles.firstOrNull { it.serial == serial } ?: return@locked false
        val new = change(old)
        if (new == old) return@locked false
        write(bundles.map { if (it.serial == serial) new else it })
        true
    }

    actual fun remove(serial: String) = monitor.locked {
        write(kept().filter { it.serial != serial })
        if (currentSerial() == serial) NSUserDefaults.standardUserDefaults.removeObjectForKey(currentKey)
        Unit
    }

    private val currentKey get() = "$service.current"

    private fun kept(): List<IdentityBundle> = monitor.locked { item.read()?.let { bundlesFromJson(it.decodeToString()) } ?: emptyList() }

    private fun write(bundles: List<IdentityBundle>) {
        if (bundles.isEmpty()) item.delete() else item.write(bundlesToJson(bundles).encodeToByteArray())
    }

    companion object {
        const val DEFAULT_SERVICE = "com.macedonga.visor.identity"
        private const val ACCOUNT = "identities"
    }
}
