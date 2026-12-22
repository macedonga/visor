package com.macedonga.visor.core.identity.token

import com.macedonga.visor.core.identity.IdentityStore
import com.macedonga.visor.core.identity.KeychainItem
import com.macedonga.visor.core.identity.KeychainLocked

/** A [WebLoginSource] keeping the Meta FRLA in the iPhone Keychain. */
fun WebLoginSource(service: String = IdentityStore.DEFAULT_SERVICE): WebLoginSource =
    WebLoginSource(KeychainTokenCache(service))

private class KeychainTokenCache(service: String) : TokenCache {
    private val item = KeychainItem(service, ACCOUNT)

    // Before the first unlock the login is there but unread: no answer, for now.
    override var readable = true
        private set

    override fun read(): String? = try {
        item.read()?.decodeToString()?.trim()?.ifEmpty { null }.also { readable = true }
    } catch (_: KeychainLocked) {
        readable = false
        null
    } catch (_: IllegalStateException) {
        null
    }

    override fun write(frla: String) = item.write(frla.encodeToByteArray())

    override fun clear() = item.delete()

    private companion object {
        const val ACCOUNT = "meta_login"
    }
}
