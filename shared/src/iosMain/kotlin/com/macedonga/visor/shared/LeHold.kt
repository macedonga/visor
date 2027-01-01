@file:OptIn(ExperimentalForeignApi::class)

package com.macedonga.visor.shared

import com.macedonga.visor.core.transport.ConnectFailure
import com.macedonga.visor.core.transport.SduFraming
import com.macedonga.visor.core.transport.Transport
import com.macedonga.visor.core.transport.TransportClosedException
import com.macedonga.visor.core.transport.TransportConnectException
import kotlin.concurrent.Volatile
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import platform.CoreBluetooth.CBCharacteristic
import platform.CoreBluetooth.CBManagerState
import platform.CoreBluetooth.CBManagerStatePoweredOff
import platform.CoreBluetooth.CBManagerStatePoweredOn
import platform.CoreBluetooth.CBManagerStateResetting
import platform.CoreBluetooth.CBManagerStateUnauthorized
import platform.CoreBluetooth.CBManagerStateUnknown
import platform.CoreBluetooth.CBPeripheral
import platform.CoreBluetooth.CBPeripheralState
import platform.CoreBluetooth.CBPeripheralStateConnected
import platform.CoreBluetooth.CBPeripheralStateConnecting
import platform.CoreBluetooth.CBPeripheralStateDisconnecting
import platform.CoreBluetooth.CBService
import platform.CoreBluetooth.CBUUID
import platform.Foundation.NSError
import platform.Foundation.NSUUID

/**
 * Holds the LE link to the glasses Visor is for, as Android's LeKeeper holds it with GATT auto-connect: a connect with
 * no timeout, which iOS keeps until the glasses are in reach, in the background too, and hands back by state restoration
 * when it relaunches Visor for them. It keeps the PSM characteristic subscribed, which makes this iPhone the glasses'
 * keep-alive device: while the session's channel is down, each of their notifications is the cue to open it again.
 * Everything here runs on the main queue, as CoreBluetooth's callbacks do.
 */
internal object LeHold {

    /** The held peripheral while its LE link is up. */
    val up = MutableStateFlow<CBPeripheral?>(null)

    // Kept for the event log: what comes before the log reads them, at a relaunch, waits for it.
    private val _notes = MutableSharedFlow<String>(replay = 32, extraBufferCapacity = 32, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val notes: SharedFlow<String> = _notes.asSharedFlow()

    /** Ends the session's wait between two attempts; the phone sets it. */
    var cue: () -> Unit = {}

    /** The session wants a channel on the held link: not while it is paused or on Wi-Fi. */
    var wanted: () -> Boolean = { true }

    /** The PSM the glasses named, once heard. */
    var psm: Int? = null
        private set

    /** A channel opened on the link that is up now, so the link is encrypted: the next channel opens with no read. */
    var readOnLink = false
        private set

    private var identifier: String? = null
    private var peripheral: CBPeripheral? = null
    // Held, as iOS drops a handed-back link whose peripheral nothing keeps.
    private var restoredLinks = emptyList<CBPeripheral>()
    private var channel: HeldLeTransport? = null
    private var down: ((String) -> Unit)? = null
    private var power = CBManagerStateUnknown

    fun note(text: String) {
        _notes.tryEmit("LE: $text")
    }

    /** Keep the link to [target] from now on, and ask for it now if it is down; a pair held before is let go. */
    fun hold(target: CBPeripheral) {
        val id = target.identifier.UUIDString
        if (identifier != id) {
            release()
            identifier = id
            note("holding $id")
        }
        take(target)
        reach()
    }

    /** Let go of the held link, as the connection has ended. */
    fun release() {
        val target = peripheral
        identifier = null
        peripheral = null
        psm = null
        readOnLink = false
        up.value = null
        if (target != null) {
            Bluetooth.made?.cancelPeripheralConnection(target)
            note("let go of ${target.identifier.UUIDString}")
        }
    }

    /** A session's channel is open on the held link; [fail] ends it when the link goes. */
    fun opened(owner: HeldLeTransport, fail: (String) -> Unit) {
        channel = owner
        down = fail
    }

    fun closed(owner: HeldLeTransport) {
        if (channel !== owner) return
        channel = null
        down = null
    }

    /** The session is up: the keep-alive is asked for again if iOS has not granted it yet, as before a first pairing. */
    fun ready() {
        up.value?.let(::subscribe)
    }

    /** A channel opened on [target]'s link, after a PSM read that named [named], or nothing or no read. */
    fun read(target: CBPeripheral, named: Int?) {
        if (!isHeld(target) || up.value == null) return
        readOnLink = true
        named?.let(::heard)
    }

    /** iOS relaunched Visor and hands back the links it kept: they are taken as they are, the held pair's by [hold]. */
    fun restored(peripherals: List<CBPeripheral>) {
        restoredLinks = peripherals
        peripherals.forEach(Bluetooth::adopt)
        note("iOS restored ${peripherals.size} link(s)" + peripherals.joinToString("") { "; ${it.identifier.UUIDString} ${words(it.state)}" })
    }

    fun powered(state: CBManagerState) {
        val before = power
        power = state
        when (state) {
            CBManagerStatePoweredOn -> {
                val id = identifier
                if (before == CBManagerStatePoweredOff || before == CBManagerStateResetting || before == CBManagerStateUnauthorized) {
                    note("Bluetooth is back on" + if (id != null) ", holding the glasses again" else "")
                }
                // Links asked for before the radio went are gone with it: the peripheral is asked for again.
                if (id != null) {
                    (Bluetooth.made?.retrievePeripheralsWithIdentifiers(listOf(NSUUID(uUIDString = id)))?.firstOrNull() as? CBPeripheral)?.let(::take)
                    reach()
                }
                cue()
            }
            CBManagerStatePoweredOff -> lost("Bluetooth is off")
            CBManagerStateUnauthorized -> lost("Visor may not use Bluetooth")
            CBManagerStateResetting -> lost("Bluetooth is restarting")
        }
    }

    fun linked(target: CBPeripheral) {
        if (!isHeld(target)) return
        take(target)
        if (up.value == null) {
            note("connection up")
            readOnLink = false
        }
        up.value = target
        subscribe(target)
        cue()
    }

    fun failed(target: CBPeripheral, error: NSError?) {
        if (!isHeld(target)) return
        // Asked for again by the session's next attempt.
        note("iOS did not connect: ${error?.localizedDescription ?: "no reason given"}")
    }

    fun dropped(target: CBPeripheral, error: NSError?) {
        if (!isHeld(target)) return note("the link to ${target.identifier.UUIDString} ended (${error?.localizedDescription ?: "closed by this iPhone"})")
        val why = error?.localizedDescription ?: "the glasses closed the link"
        up.value = null
        readOnLink = false
        note("connection down ($why)")
        down?.invoke(why)
        reach()
    }

    fun servicesFound(target: CBPeripheral, error: NSError?) {
        if (!isHeld(target)) return
        val service = metaService(target) ?: return note("no glasses service" + error?.let { " (${it.localizedDescription})" }.orEmpty())
        target.discoverCharacteristics(listOf(PSM_CHARACTERISTIC), service)
    }

    fun characteristicsFound(target: CBPeripheral, service: CBService, error: NSError?) {
        if (!isHeld(target) || service.UUID != CBUUID.UUIDWithString(META_SERVICE)) return
        val characteristic = psmCharacteristic(service) ?: return note("no PSM characteristic" + error?.let { " (${it.localizedDescription})" }.orEmpty())
        target.setNotifyValue(true, characteristic)
    }

    fun subscribed(target: CBPeripheral, characteristic: CBCharacteristic, error: NSError?) {
        if (!isHeld(target) || characteristic.UUID != PSM_CHARACTERISTIC) return
        note(if (error == null && characteristic.isNotifying) "keep-alive on: subscribed to the PSM characteristic" else "keep-alive refused: ${error?.localizedDescription ?: "not notifying"}")
    }

    /**
     * The glasses' keep-alive: with no channel open on the held link, the session opens one now. Each one, channel open
     * or not, holds background time, so a press that follows is answered with Visor in the background.
     */
    fun notified(target: CBPeripheral, characteristic: CBCharacteristic, error: NSError?) {
        if (!isHeld(target) || characteristic.UUID != PSM_CHARACTERISTIC || error != null) return
        PressHold.hold(PressHold.NOTIFIED_MS)
        characteristic.value?.toByteArray()?.let(::psmOf)?.let(::heard)
        if (channel != null || !wanted()) return
        note("keep-alive from the glasses: opening L2CAP again")
        cue()
    }

    private fun heard(named: Int) {
        if (named != psm) note("the glasses name psm $named")
        psm = named
    }

    // The link in hand, for the session: a channel open on it ends, and the session finds the glasses gone.
    private fun lost(why: String) {
        note(why)
        up.value = null
        readOnLink = false
        down?.invoke(why)
    }

    private fun take(target: CBPeripheral) {
        peripheral = target
        Bluetooth.adopt(target)
    }

    /** Ask iOS for the held link, with no timeout, unless it is up or on its way. */
    private fun reach() {
        val target = peripheral ?: return
        if (power != CBManagerStatePoweredOn) return
        when (target.state) {
            CBPeripheralStateConnected -> if (up.value == null) linked(target)
            // A connect under way, or a link ending whose end calls back here.
            CBPeripheralStateConnecting, CBPeripheralStateDisconnecting -> Unit
            else -> {
                Bluetooth.reach(target, ancs = true)
                note("waiting for the glasses")
            }
        }
    }

    /** Subscribe to the PSM characteristic, finding it first where iOS has not handed it back already. */
    private fun subscribe(target: CBPeripheral) {
        val service = metaService(target) ?: return target.discoverServices(listOf(CBUUID.UUIDWithString(META_SERVICE)))
        val characteristic = psmCharacteristic(service) ?: return target.discoverCharacteristics(listOf(PSM_CHARACTERISTIC), service)
        if (!characteristic.isNotifying) target.setNotifyValue(true, characteristic)
    }

    private fun isHeld(target: CBPeripheral) = identifier != null && target.identifier.UUIDString == identifier

    private fun words(state: CBPeripheralState): String = when (state) {
        CBPeripheralStateConnected -> "connected"
        CBPeripheralStateConnecting -> "connecting"
        CBPeripheralStateDisconnecting -> "disconnecting"
        else -> "disconnected"
    }
}

/**
 * The session's byte pipe to the glasses Visor is for: an L2CAP channel on the LE link [LeHold] keeps. Closing it
 * closes the channel only; the LE link stays, so the next attempt opens a channel the moment the glasses answer.
 */
internal class HeldLeTransport(private val identifier: String) : Transport {

    @Volatile private var pump: StreamPump? = null
    @Volatile private var framing = SduFraming.SETUP

    // Counts closes, so a close during the wait for the link ends the wait.
    private val closes = MutableStateFlow(0)

    override suspend fun connect() {
        close()
        framing = SduFraming.SETUP
        val before = closes.value
        val target = Bluetooth.peripheral(identifier)
        withContext(Dispatchers.Main) { LeHold.hold(target) }
        val linked = withTimeoutOrNull(LINK_MS) {
            merge(LeHold.up.filter { it?.identifier?.UUIDString == identifier }, closes.filter { it != before }.map { null }).first()
        }
        if (closes.value != before) throw TransportClosedException("closed while waiting for the glasses")
        linked ?: throw TransportConnectException(ConnectFailure.NO_ANSWER, "nothing answered: asleep, in the case or out of range")
        // Until a channel opens on a link, each attempt reads the PSM first: the read encrypts the link, and pairs this
        // iPhone if it is not yet.
        val known = withContext(Dispatchers.Main) { LeHold.psm.takeIf { LeHold.readOnLink } }
        val found = if (known == null) Bluetooth.readPsm(linked, LeTransport.PAIRING_MS) else null
        val psm = known ?: found?.psm ?: withContext(Dispatchers.Main) { LeHold.psm } ?: META_LE_PSM
        if (closes.value != before) throw TransportClosedException("closed while the PSM was read")
        val channel = Bluetooth.openL2cap(linked, psm, OPEN_MS, found?.refused)
        withContext(Dispatchers.Main) { LeHold.read(linked, found?.psm) }
        pump = withContext(Dispatchers.Main) {
            StreamPump(channel).also { opened -> LeHold.opened(this@HeldLeTransport) { why -> opened.fail(why) } }
        }
        if (closes.value != before) {
            close()
            throw TransportClosedException("closed while the channel opened")
        }
    }

    override suspend fun send(frame: ByteArray) = open().write(frame)

    override suspend fun receive(): ByteArray = open().readSdu(framing)

    override fun handshakeDone(framing: SduFraming) {
        this.framing = framing
    }

    override fun close() {
        closes.update { it + 1 }
        val open = pump ?: return
        pump = null
        open.close()
        CoroutineScope(Dispatchers.Main).launch { LeHold.closed(this@HeldLeTransport) }
    }

    private fun open(): StreamPump = pump ?: throw TransportClosedException("not connected")

    private companion object {
        // As long as a connect waited before: then the attempt ends, and the next starts when iOS has the link.
        const val LINK_MS = 15_000L
        const val OPEN_MS = 10_000L
    }
}
