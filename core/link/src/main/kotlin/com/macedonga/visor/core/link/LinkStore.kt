package com.macedonga.visor.core.link

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions
import java.security.MessageDigest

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
    fun holds(keyHash: ByteArray): Boolean = key.unbase64()?.let { MessageDigest.isEqual(it, keyHash) } == true
}

/** This end's identity and the ends it is linked with, in [dir]. */
class LinkStore(private val dir: File) {
    val identity: LinkIdentity by lazy {
        val file = File(dir, IDENTITY)
        file.takeIf { it.isFile }
            ?.let { runCatching { LinkJson.decodeFromString(LinkIdentity.Stored.serializer(), it.readText()) }.getOrNull() }
            ?.let(LinkIdentity::of)
            ?: LinkIdentity.create().also { save(file, LinkJson.encodeToString(LinkIdentity.Stored.serializer(), it.stored())) }
    }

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
        gone { all -> all.filter { it.id != id } + peer.copy(seen = System.currentTimeMillis()) }
        remove(id)
    }

    /** [id] heard that it is gone: nothing more is kept of it. */
    fun told(id: String) = gone { all -> all.filter { it.id != id } }

    @Synchronized
    private fun gone(edit: (List<Peer>) -> List<Peer>) {
        val next = edit(_gone.value)
        if (next == _gone.value) return
        _gone.value = next
        save(File(dir, GONE), LinkJson.encodeToString(LIST, next))
    }

    // A peer that never comes back is not waited for longer than this.
    private fun readGone(): List<Peer> = File(dir, GONE).takeIf { it.isFile }
        ?.let { runCatching { LinkJson.decodeFromString(LIST, it.readText()) }.getOrNull() }
        .orEmpty()
        .filter { System.currentTimeMillis() - it.seen < GONE_MS }

    /** Notes that [id] was just there, with what it said of itself and where it answered. */
    fun seen(id: String, name: String? = null, app: String? = null, os: String? = null, address: String? = null) = change { all ->
        all.map { peer ->
            if (peer.id != id) return@map peer
            peer.copy(
                name = name ?: peer.name,
                app = app ?: peer.app,
                os = os ?: peer.os,
                seen = System.currentTimeMillis(),
                addresses = if (address == null) peer.addresses else (listOf(address) + (peer.addresses - address)).take(ADDRESSES),
            )
        }
    }

    @Synchronized
    private fun change(edit: (List<Peer>) -> List<Peer>) {
        val next = edit(_peers.value)
        if (next == _peers.value) return
        _peers.value = next
        save(File(dir, PEERS), LinkJson.encodeToString(LIST, next))
    }

    private fun read(): List<Peer> = File(dir, PEERS).takeIf { it.isFile }
        ?.let { runCatching { LinkJson.decodeFromString(LIST, it.readText()) }.getOrNull() }
        .orEmpty()

    // A whole file or the old one: the key must not be lost to a write cut short.
    private fun save(file: File, text: String) {
        dir.mkdirs()
        val fresh = File(dir, file.name + ".new")
        fresh.writeText(text)
        runCatching { Files.setPosixFilePermissions(fresh.toPath(), PosixFilePermissions.fromString("rw-------")) }
        try {
            Files.move(fresh.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (e: Exception) {
            Files.move(fresh.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private companion object {
        const val IDENTITY = "identity.json"
        const val PEERS = "peers.json"
        const val GONE = "gone.json"
        const val GONE_MS = 14L * 24 * 60 * 60 * 1000
        const val ADDRESSES = 4
        val LIST = ListSerializer(Peer.serializer())
    }
}
