package com.macedonga.visor.core.link

import com.macedonga.visor.core.protocol.Monitor
import com.macedonga.visor.core.protocol.currentTimeMillis
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer

/** The other end of a link, as this end keeps it: a computer on the phone, the phone on a computer. */
@Serializable
data class Peer(
    val id: String,
    val name: String,
    /** [keyHash] of its certificate, base64. */
    val key: String,
    val os: String = "",
    val app: String = "",
    val added: Long = 0,
    val seen: Long = 0,
    /** Where it last answered, newest first. Only the computer fills this in. */
    val addresses: List<String> = emptyList(),
) {
    fun holds(keyHash: ByteArray): Boolean = key.unbase64()?.let { sameBytes(it, keyHash) } == true
}

/** This end's identity and the ends it is linked with, in [dir]. */
class LinkStore(private val dir: StoreDir) {
    val identity: LinkIdentity by lazy { dir.identity() }
    private val monitor = Monitor()

    private val _peers = MutableStateFlow(read())
    val peers: StateFlow<List<Peer>> = _peers

    // Peers removed on this end that have not heard it yet, each with the time it was removed as its [Peer.seen].
    private val _gone = MutableStateFlow(readGone())

    /** Peers removed here that are still to be told. Whoever answers them stays reachable until they have asked. */
    val gone: StateFlow<List<Peer>> = _gone

    fun peer(id: String): Peer? = _peers.value.firstOrNull { it.id == id }

    /** Adds [peer], in place of the one with its id. */
    fun put(peer: Peer) {
        told(peer.id)
        change { all -> all.filter { it.id != peer.id } + peer }
    }

    fun remove(id: String) = change { all -> all.filter { it.id != id } }

    /** Removes [id] and keeps it as [gone], so that it hears it is no longer linked the next time it asks. */
    fun dismiss(id: String) {
        val peer = peer(id) ?: return
        // Gone first: whoever watches both never sees a moment with neither.
        gone { all -> all.filter { it.id != id } + peer.copy(seen = currentTimeMillis()) }
        remove(id)
    }

    /** [id] heard that it is gone: nothing more is kept of it. */
    fun told(id: String) = gone { all -> all.filter { it.id != id } }

    private fun gone(edit: (List<Peer>) -> List<Peer>) = monitor.locked {
        val next = edit(_gone.value)
        if (next == _gone.value) return@locked
        _gone.value = next
        dir.save(GONE, LinkJson.encodeToString(LIST, next))
    }

    // A peer that never comes back is not waited for longer than this.
    private fun readGone(): List<Peer> = dir.read(GONE)
        ?.let { runCatching { LinkJson.decodeFromString(LIST, it) }.getOrNull() }
        .orEmpty()
        .filter { currentTimeMillis() - it.seen < GONE_MS }

    /** Notes that [id] was just there, with what it said of itself and where it answered. */
    fun seen(id: String, name: String? = null, app: String? = null, os: String? = null, address: String? = null) = change { all ->
        all.map { peer ->
            if (peer.id != id) return@map peer
            peer.copy(
                name = name ?: peer.name,
                app = app ?: peer.app,
                os = os ?: peer.os,
                seen = currentTimeMillis(),
                addresses = if (address == null) peer.addresses else (listOf(address) + (peer.addresses - address)).take(ADDRESSES),
            )
        }
    }

    private fun change(edit: (List<Peer>) -> List<Peer>) = monitor.locked {
        val next = edit(_peers.value)
        if (next == _peers.value) return@locked
        _peers.value = next
        dir.save(PEERS, LinkJson.encodeToString(LIST, next))
    }

    private fun read(): List<Peer> = dir.read(PEERS)
        ?.let { runCatching { LinkJson.decodeFromString(LIST, it) }.getOrNull() }
        .orEmpty()

    private companion object {
        const val PEERS = "peers.json"
        const val GONE = "gone.json"
        const val GONE_MS = 14L * 24 * 60 * 60 * 1000
        const val ADDRESSES = 4
        val LIST = ListSerializer(Peer.serializer())
    }
}
