package com.macedonga.visor.core.link

import com.macedonga.visor.kit.KitException
import com.macedonga.visor.kit.protocol.Hello
import com.macedonga.visor.kit.protocol.KitProtocol
import com.macedonga.visor.kit.protocol.Methods
import com.macedonga.visor.kit.protocol.Welcome
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.net.InetSocketAddress
import kotlin.coroutines.coroutineContext
import kotlin.random.Random

/** Where the computer's link to the phone stands. */
sealed interface LinkState {
    /** No phone is linked: the computer shows its code. */
    data object Unlinked : LinkState

    /** Looking for the phone since [since]. After a while the screen says where to look. */
    data class Searching(val phone: Peer, val since: Long) : LinkState

    /** The phone answers. [kit] says which of the kit's methods and topics it serves. */
    data class Connected(val phone: Peer, val session: LinkSession, val kit: Welcome) : LinkState

    /** The phone answered and turned this computer away: [refusal] says why, and so which end has to act. */
    data class Refused(val phone: Peer, val refusal: Refusal) : LinkState
}

/**
 * Keeps the computer linked to its phone: dials where the phone last was, then looks around, and dials again
 * whenever the link drops, the network changes or someone asks. The phone holds the truth, so each connection starts
 * from nothing.
 */
class PhoneLink(
    private val store: LinkStore,
    private val dialer: Dialer,
    private val app: String,
    /** Where the phone may be when its last addresses are silent. A fake gives its own door. */
    private val look: suspend (Peer?) -> List<InetSocketAddress> = Discovery::look,
    private val networks: () -> String = Discovery::networks,
) {
    private val _state = MutableStateFlow<LinkState>(LinkState.Unlinked)
    val state: StateFlow<LinkState> = _state

    private val kicks = Channel<Unit>(Channel.CONFLATED)

    val phone: Peer? get() = store.peers.value.firstOrNull()

    /** Runs the link in [scope] until it is cancelled. */
    fun start(scope: CoroutineScope): Job = scope.launch {
        launch {
            var last = networks()
            while (true) {
                delay(NETWORK_MS)
                val now = networks()
                if (now != last) {
                    last = now
                    retry()
                }
            }
        }
        store.peers.map { it.firstOrNull() }.distinctUntilChanged { a, b -> a?.id == b?.id && a?.key == b?.key }.collectLatest { phone ->
            if (phone == null) _state.value = LinkState.Unlinked else keep(phone)
        }
    }

    /** Dials now instead of waiting out the pause. */
    fun retry() {
        kicks.trySend(Unit)
    }

    /**
     * Looks for the phone that read [code] until it links. Returns once the phone is stored; the link then comes up
     * on its own. Runs until cancelled: the screen with the code decides how long.
     */
    suspend fun pair(code: LinkCode): Peer {
        while (true) {
            for (address in look(null)) {
                coroutineContext.ensureActive()
                // Not cancellable: a phone that just linked must not be dropped half way.
                val phone = try {
                    withContext(NonCancellable) { dialer.pair(address, code) }
                } catch (e: IOException) {
                    // Another phone, a phone that has not read the code yet, or nothing of ours at all.
                    continue
                }
                store.peers.value.filter { it.id != phone.id }.forEach { store.remove(it.id) }
                store.put(phone)
                return phone
            }
            delay(PAIR_PAUSE_MS)
        }
    }

    /** Unlinks: tells the phone when it is there, then forgets it. */
    suspend fun unlink() {
        val connected = _state.value as? LinkState.Connected
        if (connected != null) {
            try {
                connected.session.call(Link.FORGET, timeoutMs = FORGET_MS)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The phone keeps the computer in its list until it is removed there.
            }
        }
        store.peers.value.forEach { store.remove(it.id) }
    }

    private suspend fun keep(phone: Peer) {
        // Where the phone last was is one dial, so it is tried every few seconds for as long as it takes: a phone that
        // comes home is back at once. Looking around the network costs more and backs off.
        var pause = FIRST_PAUSE_MS
        var lookPause = FIRST_PAUSE_MS
        var lookAt = 0L
        var since = System.currentTimeMillis()
        _state.value = LinkState.Searching(phone, since)
        while (true) {
            val around = System.currentTimeMillis() >= lookAt
            val session = try {
                dial(phone, around)
            } catch (e: LinkRefused) {
                _state.value = LinkState.Refused(phone, e.refusal)
                withTimeoutOrNull(REFUSED_PAUSE_MS) { kicks.receive() }
                continue
            }
            if (session == null) {
                if (_state.value is LinkState.Refused) _state.value = LinkState.Searching(phone, since)
                if (around) {
                    lookAt = System.currentTimeMillis() + lookPause
                    lookPause = (lookPause * 2).coerceAtMost(LONGEST_PAUSE_MS)
                }
                val asked = withTimeoutOrNull(pause + Random.nextLong(pause / 4 + 1)) { kicks.receive() } != null
                if (asked) {
                    pause = FIRST_PAUSE_MS
                    lookPause = FIRST_PAUSE_MS
                    lookAt = 0L
                } else {
                    pause = (pause * 2).coerceAtMost(KNOWN_PAUSE_MS)
                }
                continue
            }
            try {
                val kit = try {
                    session.call(Methods.HELLO, Hello(KitProtocol.VERSION, "desktop $app"))
                } catch (e: KitException) {
                    null
                } catch (e: IOException) {
                    null
                }
                if (kit != null) {
                    store.seen(phone.id, name = session.answer.name, app = session.answer.app, address = session.address.text())
                    _state.value = LinkState.Connected(store.peer(phone.id) ?: phone, session, kit)
                    pause = FIRST_PAUSE_MS
                    lookPause = FIRST_PAUSE_MS
                    lookAt = 0L
                    session.closed.join()
                }
            } finally {
                session.close()
            }
            since = System.currentTimeMillis()
            _state.value = LinkState.Searching(phone, since)
        }
    }

    /** A session with [phone], from its last addresses or, with [around], from a look around. Null when it is nowhere. */
    private suspend fun dial(phone: Peer, around: Boolean): LinkSession? {
        val last = (store.peer(phone.id) ?: phone).addresses.mapNotNull { it.toSocketAddress() }
        first(last, phone)?.let { return it }
        if (!around) return null
        return first(look(phone) - last.toSet(), phone)
    }

    /**
     * Dials every one of [addresses] at once. Only the linked phone passes the handshake, so at most one answers, or
     * the same phone twice by two roads. Its refusal is thrown when no session came of it.
     */
    private suspend fun first(addresses: List<InetSocketAddress>, phone: Peer): LinkSession? = withContext(NonCancellable) {
        // Not cancellable, and short: a dial that is dropped half way would leave its session open behind it.
        if (addresses.isEmpty()) return@withContext null
        val results = Channel<Any?>(addresses.size)
        addresses.forEach { address ->
            launch {
                results.send(
                    try {
                        dialer.rpc(address, phone)
                    } catch (e: LinkRefused) {
                        e
                    } catch (e: IOException) {
                        null
                    },
                )
            }
        }
        var session: LinkSession? = null
        var refused: LinkRefused? = null
        repeat(addresses.size) {
            when (val result = results.receive()) {
                is LinkSession -> if (session == null) session = result else result.close()
                is LinkRefused -> refused = result
            }
        }
        session ?: refused?.let { throw it }
    }

    private companion object {
        const val NETWORK_MS = 2_000L
        const val FIRST_PAUSE_MS = 1_000L
        const val KNOWN_PAUSE_MS = 4_000L
        const val LONGEST_PAUSE_MS = 30_000L
        const val REFUSED_PAUSE_MS = 60_000L
        const val PAIR_PAUSE_MS = 1_500L
        const val FORGET_MS = 3_000L
    }
}
