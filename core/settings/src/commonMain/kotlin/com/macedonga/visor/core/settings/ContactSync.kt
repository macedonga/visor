package com.macedonga.visor.core.settings

import com.macedonga.visor.core.connection.GlassesConnection
import com.macedonga.visor.core.session.LinkState
import kotlin.concurrent.Volatile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The phone's address book in the glasses' contacts_native, one object per contact of [read]: on each connection, and
 * whenever the address book changes. With a contact there the glasses call by name on their own, over the phone's
 * hands-free link. [read] is null when the phone does not hand the address book over; the glasses keep theirs then.
 */
class ContactSync(
    private val connection: GlassesConnection,
    private val settings: GlassesSettings,
    private val log: (String) -> Unit,
    private val read: suspend () -> List<GlassesContact>?,
) {
    private val running = Mutex()
    private val asks = Channel<Long>(Channel.CONFLATED)

    /** The last look at the address book found it closed to Visor. */
    @Volatile
    var refused = false
        private set

    fun start(scope: CoroutineScope) {
        scope.launch {
            connection.state.map { it.link == LinkState.READY }.distinctUntilChanged().collect { ready ->
                if (ready) asks.trySend(FIRST_DELAY_MS)
            }
        }
        scope.launch {
            var said = ""
            asks.receiveAsFlow().collectLatest { wait ->
                delay(wait)
                val line = sync()
                if (line != said) log("Contacts: $line")
                said = line
            }
        }
    }

    /** The address book changed, or opened to Visor. Changes come in bursts; the last one counts. */
    fun changed() {
        asks.trySend(CHANGE_DELAY_MS)
    }

    suspend fun sync(): String = running.withLock {
        if (connection.state.value.link != LinkState.READY) return "not connected"
        val mine = read()
        refused = mine == null
        if (mine == null) return "Visor may not read them"
        val namespace = contactsNamespace("native")
        val held = (settings.readNamespace(namespace) ?: return "no answer from the glasses")
            .filter { it.type == TYPE_CONTACT && !it.deleted }.associate { it.uri to it.bytes }
        val changed = mine.map(::contactObject).filter { !held[it.uri].contentEquals(it.data) }
        val gone = held.keys - mine.map { it.id }.toSet()
        val push = changed + gone.map { PushObject(it, TYPE_CONTACT, ByteArray(0), deleted = true) }
        push.chunked(BATCH).forEach { settings.readNamespace(namespace, it) }
        "${mine.size} on the phone, ${held.size} on the glasses, ${changed.size} sent, ${gone.size} removed"
    }

    private companion object {
        const val FIRST_DELAY_MS = 10_000L
        const val CHANGE_DELAY_MS = 5_000L
        const val BATCH = 100
    }
}
