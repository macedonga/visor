package com.macedonga.visor.programs

import com.macedonga.visor.core.assistant.Prefs
import com.macedonga.visor.core.protocol.Monitor
import com.macedonga.visor.core.protocol.secureRandomBytes
import com.macedonga.visor.core.protocol.sha256
import com.macedonga.visor.kit.protocol.Scope
import kotlin.io.encoding.Base64
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/** A client of the kit's network door: the name the person gave it, its scopes, and the hash of its token. */
data class NetworkClient(
    val name: String,
    val scopes: Set<Scope>,
    val tokenHash: String,
    /** Where Visor posts the events of [topics], or null for a client that connects itself. */
    val webhook: String? = null,
    val topics: List<String> = emptyList(),
)

/** The network door's switches and clients. A client's token is shown once, when it is made, and kept only as a hash. */
class NetworkClients(private val prefs: Prefs) {
    private val monitor = Monitor()

    private val _on = MutableStateFlow(prefs.getBoolean(ON, false))
    val on: StateFlow<Boolean> = _on.asStateFlow()

    private val _lan = MutableStateFlow(prefs.getBoolean(LAN, false))

    /** True when other devices on the local network reach the door too, not only this phone. */
    val lan: StateFlow<Boolean> = _lan.asStateFlow()

    private val _all = MutableStateFlow(read())
    val all: StateFlow<List<NetworkClient>> = _all.asStateFlow()

    fun setOn(on: Boolean) {
        prefs.edit().putBoolean(ON, on).apply()
        _on.value = on
    }

    fun setLan(lan: Boolean) {
        prefs.edit().putBoolean(LAN, lan).apply()
        _lan.value = lan
    }

    /**
     * Makes a client named [name], or replaces the one of that name, and returns its token. With a [webhook], Visor
     * posts the events of [topics] there.
     */
    fun add(name: String, scopes: Set<Scope>, webhook: String?, topics: List<String>): String = monitor.locked {
        val token = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT).encode(secureRandomBytes(TOKEN_BYTES))
        val client = NetworkClient(name, scopes, hash(token), webhook?.takeIf { it.isNotBlank() }, if (webhook.isNullOrBlank()) emptyList() else topics)
        _all.value = _all.value.filter { it.name != name } + client
        write()
        token
    }

    /** What [name] may do from now on; its token stays. */
    fun setScopes(name: String, scopes: Set<Scope>) = monitor.locked {
        _all.value = _all.value.map { if (it.name == name) it.copy(scopes = scopes) else it }
        write()
    }

    fun remove(name: String) = monitor.locked {
        _all.value = _all.value.filter { it.name != name }
        write()
    }

    /** The switches and the clients, as JSON for an encrypted backup; null when there is nothing to keep. */
    fun toBackup(): String? {
        if (!on.value && !lan.value && _all.value.isEmpty()) return null
        return JSON.encodeToString(Backup.serializer(), Backup(on.value, lan.value, entries()))
    }

    /**
     * Restores the switches and merges the clients by name. On a phone with one switch for both, [lanOnly], a door that
     * was open to its own phone alone stays shut.
     */
    fun restoreBackup(json: String, lanOnly: Boolean = false) = monitor.locked {
        val kept = JSON.decodeFromString(Backup.serializer(), json)
        setOn(if (lanOnly) kept.on && kept.lan else kept.on)
        setLan(if (lanOnly) kept.on && kept.lan else kept.lan)
        val clients = kept.clients.filter { it.name.isNotBlank() && it.hash.isNotBlank() }.map(Entry::client)
        if (clients.isEmpty()) return@locked
        val incoming = clients.map { it.name }.toSet()
        _all.value = _all.value.filter { it.name !in incoming } + clients
        write()
    }

    /** The client whose token is [token], or null. Hashes are compared, so how long that takes tells nothing of a token. */
    fun byToken(token: String): NetworkClient? {
        val given = hash(token)
        return _all.value.firstOrNull { it.tokenHash == given }
    }

    fun scopesOf(name: String): Set<Scope> = _all.value.firstOrNull { it.name == name }?.scopes.orEmpty()

    private fun hash(token: String) = sha256(token.encodeToByteArray()).toHexString()

    private fun read(): List<NetworkClient> {
        val text = prefs.getString(CLIENTS, null) ?: return emptyList()
        return JSON.decodeFromString(ListSerializer(Entry.serializer()), text).map(Entry::client)
    }

    private fun entries() = _all.value.map { c -> Entry(c.name, c.tokenHash, c.scopes.map { it.id }, c.webhook.orEmpty(), c.topics) }

    private fun write() = prefs.edit().putString(CLIENTS, JSON.encodeToString(ListSerializer(Entry.serializer()), entries())).apply()

    @Serializable
    private class Entry(
        val name: String = "", val hash: String = "", val scopes: List<String> = emptyList(), val webhook: String = "", val topics: List<String> = emptyList(),
    ) {
        fun client() = NetworkClient(name, scopes.mapTo(LinkedHashSet()) { Scope(it) }, hash, webhook.ifEmpty { null }, topics)
    }

    @Serializable
    private class Backup(val on: Boolean = false, val lan: Boolean = false, val clients: List<Entry> = emptyList())

    private companion object {
        const val ON = "on"
        const val LAN = "lan"
        const val CLIENTS = "clients"
        const val TOKEN_BYTES = 24
        val JSON = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
    }
}
