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
import java.util.concurrent.ConcurrentHashMap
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
    /** A line for the computer's own log: what was found, what failed and why. Never the code. */
    private val log: (String) -> Unit = {},
) {
    // A phone that is kept is looked for from the first moment: nobody sees "unlinked" on the way to it.
    private val _state = MutableStateFlow<LinkState>(store.peers.value.firstOrNull()?.let { LinkState.Searching(it, System.currentTimeMillis()) } ?: LinkState.Unlinked)
    val state: StateFlow<LinkState> = _state

    private val _left = MutableStateFlow<String?>(null)

    /** The phone that removed this computer from its list, until another one links. */
    val left: StateFlow<String?> = _left

    private val kicks = Channel<Unit>(Channel.CONFLATED)

    private val _asking = MutableStateFlow(false)

    /** True from [ask] until the dial it asked for has ended, with the phone or without it. */
    val asking: StateFlow<Boolean> = _asking

    // What was already said since the link last stood, so a dial that fails every few seconds is one line.
    private val said = ConcurrentHashMap.newKeySet<String>()

    private fun once(line: String) {
        if (said.add(line)) log(line)
    }

    private fun set(state: LinkState) {
        val before = _state.value
        _state.value = state
        if (state is LinkState.Connected || state is LinkState.Unlinked) _asking.value = false
        if (before::class == state::class) return
        log(
            when (state) {
                LinkState.Unlinked -> "Link: no phone is linked"
                is LinkState.Searching -> "Link: looking for ${state.phone.name}"
                is LinkState.Connected -> "Link: connected to ${state.phone.name} at ${state.session.address.text()}"
                is LinkState.Refused -> "Link: ${state.phone.name} turned this computer away: ${state.refusal.code}"
            },
        )
    }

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
                    if (phone != null) log("Link: the network changed, asking again")
                    retry()
                }
            }
        }
        store.peers.map { it.firstOrNull() }.distinctUntilChanged { a, b -> a?.id == b?.id && a?.key == b?.key }.collectLatest { phone ->
            if (phone == null) set(LinkState.Unlinked) else keep(phone)
        }
    }

    /** Dials now instead of waiting out the pause. */
    fun retry() {
        kicks.trySend(Unit)
    }

    /** [retry], by a person who is watching: [asking] says when that dial, with its look around, is over. */
    fun ask() {
        val now = _state.value
        if (now is LinkState.Searching || now is LinkState.Refused) {
            _asking.value = true
            log("Link: asked for again by the person")
        }
        kicks.trySend(Unit)
    }

    /**
     * Looks for the phone that read [code] until it links. Returns once the phone is stored; the link then comes up
     * on its own. Runs until cancelled: the screen with the code decides how long.
     */
    suspend fun pair(code: LinkCode): Peer {
        said.clear()
        log("Pairing: showing a code, looking for the phone that reads it")
        while (true) {
            val doors = look(null)
            once(if (doors.isEmpty()) "Pairing: no door answers on this network yet" else "Pairing: a door at ${doors.joinToString { it.text() }}")
            for (address in doors) {
                coroutineContext.ensureActive()
                // Not cancellable: a phone that just linked must not be dropped half way.
                val phone = try {
                    withContext(NonCancellable) { dialer.pair(address, code) }
                } catch (e: IOException) {
                    // Another phone, a phone that has not read the code yet, or nothing of ours at all.
                    once("Pairing: ${address.text()}: ${e.words()}")
                    continue
                }
                log("Pairing: linked with ${phone.name} at ${address.text()}")
                _left.value = null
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
        said.clear()
        // Already searching from the first moment, or for another phone: the change of state would say nothing.
        if (_state.value is LinkState.Searching) log("Link: looking for ${phone.name}")
        set(LinkState.Searching(phone, since))
        while (true) {
            val around = System.currentTimeMillis() >= lookAt
            // An ask that came before this dial is answered by it; one that comes during it waits for the next.
            val answering = _asking.value
            val session = try {
                dial(phone, around)
            } catch (e: LinkRefused) {
                if (answering) _asking.value = false
                if (e.refusal.code == Refusal.NOT_LINKED) {
                    // Only the linked phone gets as far as refusing: it removed this computer, so the code comes back.
                    log("Link: ${phone.name} unlinked this computer")
                    _left.value = phone.name
                    store.remove(phone.id)
                    return
                }
                set(LinkState.Refused(phone, e.refusal))
                withTimeoutOrNull(REFUSED_PAUSE_MS) { kicks.receive() }
                continue
            }
            if (session == null) {
                if (answering && around) _asking.value = false
                if (_state.value is LinkState.Refused) set(LinkState.Searching(phone, since))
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
                    once("Link: ${phone.name} answered and refused the greeting: ${e.code}")
                    null
                } catch (e: IOException) {
                    once("Link: ${phone.name} answered and went before the greeting: ${e.javaClass.simpleName}")
                    null
                }
                if (kit != null) {
                    store.seen(phone.id, name = session.answer.name, app = session.answer.app, address = session.address.text())
                    said.clear()
                    set(LinkState.Connected(store.peer(phone.id) ?: phone, session, kit))
                    pause = FIRST_PAUSE_MS
                    lookPause = FIRST_PAUSE_MS
                    lookAt = 0L
                    val began = System.currentTimeMillis()
                    session.closed.join()
                    log("Link: the link to ${phone.name} ended after ${(System.currentTimeMillis() - began) / 1000} s: ${session.why ?: "the phone closed it"}")
                }
            } finally {
                session.close()
            }
            since = System.currentTimeMillis()
            set(LinkState.Searching(phone, since))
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
                        once("Link: ${address.text()}: ${e.words()}")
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

    private fun Exception.words(): String = "${javaClass.simpleName}: $message"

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
