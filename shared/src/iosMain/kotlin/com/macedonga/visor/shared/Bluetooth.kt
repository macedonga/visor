@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)

package com.macedonga.visor.shared

import com.macedonga.visor.setup.BondProblem
import platform.CoreBluetooth.CBATTErrorDomain
import platform.CoreBluetooth.CBATTErrorInsufficientAuthentication
import platform.CoreBluetooth.CBATTErrorInsufficientAuthorization
import platform.CoreBluetooth.CBATTErrorInsufficientEncryption
import platform.CoreBluetooth.CBATTErrorInsufficientEncryptionKeySize
import platform.CoreBluetooth.CBErrorConnectionFailed
import platform.CoreBluetooth.CBErrorDomain
import platform.CoreBluetooth.CBErrorEncryptionTimedOut
import platform.CoreBluetooth.CBErrorPeerRemovedPairingInformation
import com.macedonga.visor.setup.glassesAdvert
import com.macedonga.visor.core.transport.ConnectFailure
import com.macedonga.visor.core.transport.TransportConnectException
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCSignatureOverride
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import platform.CoreBluetooth.CBCentralManager
import platform.CoreBluetooth.CBCentralManagerDelegateProtocol
import platform.CoreBluetooth.CBCentralManagerOptionRestoreIdentifierKey
import platform.CoreBluetooth.CBCentralManagerRestoredStatePeripheralsKey
import platform.CoreBluetooth.CBCentralManagerScanOptionAllowDuplicatesKey
import platform.CoreBluetooth.CBCharacteristic
import platform.CoreBluetooth.CBService
import platform.CoreBluetooth.CBConnectPeripheralOptionRequiresANCS
import platform.CoreBluetooth.CBL2CAPChannel
import platform.CoreBluetooth.CBManager
import platform.CoreBluetooth.CBManagerAuthorizationNotDetermined
import platform.CoreBluetooth.CBManagerStatePoweredOff
import platform.CoreBluetooth.CBManagerStatePoweredOn
import platform.CoreBluetooth.CBManagerStateResetting
import platform.CoreBluetooth.CBManagerStateUnauthorized
import platform.CoreBluetooth.CBManagerStateUnknown
import platform.CoreBluetooth.CBManagerStateUnsupported
import platform.CoreBluetooth.CBPeripheral
import platform.CoreBluetooth.CBPeripheralDelegateProtocol
import platform.CoreBluetooth.CBPeripheralStateConnected
import platform.CoreBluetooth.CBPeripheralStateDisconnected
import platform.CoreBluetooth.CBUUID
import platform.CoreBluetooth.CBAdvertisementDataLocalNameKey
import platform.CoreBluetooth.CBAdvertisementDataManufacturerDataKey
import platform.Foundation.NSData
import platform.Foundation.NSError
import platform.Foundation.NSNumber
import platform.Foundation.NSUUID
import platform.darwin.NSObject

/** The glasses' GATT service, which they also advertise. */
internal const val META_SERVICE = "FD5F"

/** Meta Platforms' Bluetooth company id, at the head of the glasses' manufacturer data. */
internal const val META_COMPANY_ID = 0x01AB

/**
 * The PSM characteristic in [META_SERVICE]: the plain PSM, then the secured one, little-endian. The glasses send
 * `00 00` for the first, a Neural Band can send the first alone. Its read needs an encrypted link. The glasses notify it
 * with one byte, 0x00, their keep-alive: every 10 s while this iPhone's channel is down, and on request.
 */
internal val PSM_CHARACTERISTIC = CBUUID.UUIDWithString("05ACBE9F-6F61-4CA9-80BF-C8BBB52991C0")

internal fun metaService(target: CBPeripheral): CBService? =
    target.services?.filterIsInstance<CBService>()?.firstOrNull { it.UUID == CBUUID.UUIDWithString(META_SERVICE) }

internal fun psmCharacteristic(service: CBService): CBCharacteristic? =
    service.characteristics?.filterIsInstance<CBCharacteristic>()?.firstOrNull { it.UUID == PSM_CHARACTERISTIC }

/** The characteristic's 16-bit words: the PSM is the one in the LE dynamic range, else the fixed one. */
internal fun psmOf(value: ByteArray): Int? {
    val words = (0 until value.size / 2).map { (value[it * 2].toInt() and 0xFF) or ((value[it * 2 + 1].toInt() and 0xFF) shl 8) }
    return words.firstOrNull { it in 0x80..0xFF } ?: words.firstOrNull { it in 0x01..0x7F }
}

/**
 * The one CBCentralManager, and the callbacks the transports wait on. Every call into CoreBluetooth and every callback
 * runs on the main queue, so the waits need no lock.
 */
internal object Bluetooth {

    private val delegate = CentralDelegate()
    private val peripheralDelegate = PeripheralDelegate()
    private var manager: CBCentralManager? = null

    val state = MutableStateFlow(CBManagerStateUnknown)

    /** Whether iOS shares this iPhone's notifications with the glasses connected, as it last said; null before a link. */
    val ancs = MutableStateFlow<Boolean?>(null)

    private val connects = HashMap<String, CompletableDeferred<NSError?>>()
    private val channels = HashMap<String, CompletableDeferred<Pair<CBL2CAPChannel?, NSError?>>>()
    private val reads = HashMap<String, PsmRead>()
    private val disconnects = HashMap<String, (String) -> Unit>()
    private var rediscovered: ((CBPeripheral) -> Unit)? = null
    private var onFound: ((NearbyGlasses) -> Unit)? = null

    // As last reported in this scan, by identifier.
    private val heard = HashMap<String, NearbyGlasses>()

    // With a restore identifier, iOS keeps the links it holds for Visor when it ends the app, and relaunches it for them.
    private fun central(): CBCentralManager = manager
        ?: CBCentralManager(delegate, null, mapOf(CBCentralManagerOptionRestoreIdentifierKey to RESTORE_ID)).also { manager = it }

    /** Make the manager now, on the main queue as the app launches: a relaunched app gets its links back only so. */
    fun start() {
        central()
    }

    /** The manager if it is made, for code already on the main queue. */
    val made: CBCentralManager? get() = manager

    /**
     * Ask iOS to connect [peripheral], with no timeout of its own: it connects whenever the peripheral is in reach. With
     * [ancs], as Meta's iPhone app connects the glasses, iOS asks to share the iPhone's notifications with it; the band
     * is connected without.
     */
    fun reach(peripheral: CBPeripheral, ancs: Boolean) {
        peripheral.delegate = peripheralDelegate
        manager?.connectPeripheral(peripheral, if (ancs) mapOf(CBConnectPeripheralOptionRequiresANCS to true) else null)
    }

    /** Visor's delegate on a peripheral iOS handed back. */
    fun adopt(peripheral: CBPeripheral) {
        peripheral.delegate = peripheralDelegate
    }

    /** The powered-on manager, or why there is none. */
    suspend fun ready(): CBCentralManager = withContext(Dispatchers.Main) {
        val central = central()
        val known = suspend { state.first { it != CBManagerStateUnknown && it != CBManagerStateResetting } }
        // While iOS still asks the person about Bluetooth, the wait lasts until they answer.
        val settled = if (CBManager.authorization == CBManagerAuthorizationNotDetermined) known() else withTimeoutOrNull(STATE_MS) { known() } ?: state.value
        when (settled) {
            CBManagerStatePoweredOn -> central
            CBManagerStatePoweredOff -> throw TransportConnectException(ConnectFailure.BLUETOOTH_OFF, "Bluetooth is off")
            CBManagerStateUnauthorized -> throw TransportConnectException(ConnectFailure.PERMISSION_REFUSED, "Visor may not use Bluetooth yet")
            CBManagerStateUnsupported -> throw TransportConnectException(ConnectFailure.BLUETOOTH_UNSUPPORTED, "this iPhone has no Bluetooth LE")
            else -> throw TransportConnectException(ConnectFailure.NO_ANSWER, "Bluetooth is not ready")
        }
    }

    /** The peripheral this iPhone knows by [identifier], from an earlier scan or connection. */
    suspend fun peripheral(identifier: String): CBPeripheral {
        val central = ready()
        val uuid = NSUUID(uUIDString = identifier)
        return withContext(Dispatchers.Main) {
            central.retrievePeripheralsWithIdentifiers(listOf(uuid)).firstOrNull() as? CBPeripheral
        } ?: throw TransportConnectException(ConnectFailure.BAD_ADDRESS, "this iPhone has not met these glasses yet; pick them from the nearby list")
    }

    /** Connect, or throw why not, asking for ANCS with [ancs]. [onDisconnect] hears the link go later. */
    suspend fun connect(peripheral: CBPeripheral, timeoutMs: Long, ancs: Boolean, onDisconnect: (String) -> Unit) {
        ready()
        val id = peripheral.identifier.UUIDString
        // A link this app just closed reports its end later; its callback must not land on the new one.
        withTimeoutOrNull(SETTLE_MS) {
            while (withContext(Dispatchers.Main) { peripheral.state } != CBPeripheralStateDisconnected) delay(50)
        }
        val done = CompletableDeferred<NSError?>()
        withContext(Dispatchers.Main) {
            connects[id] = done
            disconnects[id] = onDisconnect
            reach(peripheral, ancs)
        }
        val error = withTimeoutOrNull(timeoutMs) { done.await() }
        withContext(Dispatchers.Main) { connects.remove(id) }
        if (!done.isCompleted) {
            disconnect(peripheral)
            throw TransportConnectException(ConnectFailure.NO_ANSWER, "nothing answered: asleep, in the case or out of range")
        }
        error?.pairingEnded()?.let { throw it }
        if (error != null) throw TransportConnectException(ConnectFailure.NO_ANSWER, "the glasses would not connect: ${error.localizedDescription}")
    }

    /** What [readPsm] found: the PSM the glasses name, if any, and the refusal still there after the last read. */
    class PsmFound(val psm: Int?, val refused: NSError?)

    /**
     * The PSM the glasses name, read from their PSM characteristic before the first L2CAP open on a link. The read needs
     * an encrypted link: with no bond yet the glasses refuse the first read for encryption, and that refusal is what makes
     * iOS pair, asking the person. So a read that ends in an error with no value is read again [AGAIN_MS] later while
     * the link is up, [READ_AGAIN] times, before the caller falls back to the PSM it knows; a refusal still there then
     * goes to [openL2cap]. With no glasses service or no PSM characteristic the caller opens that PSM at once. The
     * person leaving the question, or one side dropping the bond, ends the read at once as not paired, with a
     * [PairingEnded] for cause: a read again would only ask again.
     */
    suspend fun readPsm(peripheral: CBPeripheral, timeoutMs: Long, current: () -> Boolean = { true }): PsmFound {
        val id = peripheral.identifier.UUIDString
        var again = 0
        while (true) {
            val read = PsmRead()
            withContext(Dispatchers.Main) {
                if (!current() || peripheral.state != CBPeripheralStateConnected) {
                    throw TransportConnectException(ConnectFailure.NO_ANSWER, "the link went before the PSM read")
                }
                reads[id] = read
                read.next(peripheral)
            }
            val answer = try {
                withTimeoutOrNull(timeoutMs) { read.done.await() }
            } finally {
                withContext(Dispatchers.Main + NonCancellable) { if (reads[id] === read) reads.remove(id) }
            }
            answer ?: throw TransportConnectException(ConnectFailure.NO_ANSWER, "the glasses did not answer the PSM read")
            val error = answer.error
            error?.pairingEnded()?.let { throw it }
            if (answer.dropped || (error != null && !linked(peripheral))) {
                throw TransportConnectException(ConnectFailure.NO_ANSWER, "the link went while the PSM was read" + error?.let { ": ${it.localizedDescription}" }.orEmpty())
            }
            if (error == null || answer.value != null) {
                LeHold.note("the PSM characteristic reads ${answer.value?.toHexString() ?: "nothing"}")
                return PsmFound(answer.value?.let(::psmOf), null)
            }
            if (again == READ_AGAIN) {
                LeHold.note("the PSM read failed ${again + 1} times (${error.localizedDescription}); opening the PSM known")
                return PsmFound(null, error.takeIf { it.refusal() })
            }
            again++
            LeHold.note("the PSM read failed (${error.localizedDescription}); reading again")
            delay(AGAIN_MS)
        }
    }

    /**
     * Open the L2CAP channel on [psm]. The glasses refuse a channel while the link is still pairing or encrypting, so a
     * failed open is tried again [AGAIN_MS] later while the link is up, [OPEN_TRIES] tries in all. [refused] is the
     * PSM read's refusal: with it, or with an encryption or authentication refusal of the open's own, still there after
     * the last try, the open ends as not paired, with a [PairingEnded]; so does the person leaving iOS's question.
     */
    suspend fun openL2cap(peripheral: CBPeripheral, psm: Int, timeoutMs: Long, refused: NSError? = null, current: () -> Boolean = { true }): CBL2CAPChannel {
        val id = peripheral.identifier.UUIDString
        var tries = 0
        while (true) {
            val done = CompletableDeferred<Pair<CBL2CAPChannel?, NSError?>>()
            withContext(Dispatchers.Main) {
                // A disconnect during AGAIN_MS has already completed the previous wait.
                if (!current() || peripheral.state != CBPeripheralStateConnected || channels.containsKey(id)) {
                    throw TransportConnectException(ConnectFailure.NO_ANSWER, "no free link to open L2CAP")
                }
                channels[id] = done
                peripheral.openL2CAPChannel(psm.toUShort())
            }
            val opened = try {
                withTimeoutOrNull(timeoutMs) { done.await() }
            } finally {
                withContext(Dispatchers.Main + NonCancellable) {
                    if (channels[id] === done) channels.remove(id)
                }
            }
            opened?.first?.let { return it }
            val error = opened?.second
            error?.pairingEnded()?.let { throw it }
            tries++
            // No answer at all is not tried again: an open may still be under way.
            val up = opened != null && linked(peripheral)
            if (!up || tries == OPEN_TRIES) {
                val refusal = error?.takeIf { it.refusal() } ?: refused?.takeIf { up || opened == null }
                if (refusal != null) throw notPaired(refusal)
                throw TransportConnectException(ConnectFailure.NO_ANSWER, "the glasses did not open L2CAP psm $psm" + error?.let { ": ${it.localizedDescription}" }.orEmpty())
            }
            LeHold.note("L2CAP psm $psm did not open (${error?.localizedDescription ?: "no reason given"}); opening it again")
            delay(AGAIN_MS)
        }
    }

    private suspend fun linked(peripheral: CBPeripheral) = withContext(Dispatchers.Main) { peripheral.state == CBPeripheralStateConnected }

    suspend fun disconnect(peripheral: CBPeripheral) = withContext(Dispatchers.Main) {
        disconnects.remove(peripheral.identifier.UUIDString)
        manager?.cancelPeripheralConnection(peripheral)
        Unit
    }

    // A nearby pair's name and model cannot identify the pair whose key we have. Share setup's scan if it is running.
    suspend fun rediscover(identifier: String): CBPeripheral? = withContext(Dispatchers.Main) {
        val central = ready()
        if (rediscovered != null) return@withContext null
        val found = CompletableDeferred<CBPeripheral>()
        rediscovered = { if (it.identifier.UUIDString == identifier) found.complete(it) }
        if (onFound == null) central.scanForPeripheralsWithServices(listOf(CBUUID.UUIDWithString(META_SERVICE)), null)
        try {
            withTimeoutOrNull(5_000L) { found.await() }
        } finally {
            rediscovered = null
            if (onFound == null && central.state == CBManagerStatePoweredOn) central.stopScan()
        }
    }

    /** Report every pair of glasses heard, and again when they enter or leave pairing mode, until [stopScan]. */
    suspend fun scan(found: (NearbyGlasses) -> Unit) {
        val central = ready()
        withContext(Dispatchers.Main) {
            onFound = found
            heard.clear()
            central.scanForPeripheralsWithServices(listOf(CBUUID.UUIDWithString(META_SERVICE)), mapOf(CBCentralManagerScanOptionAllowDuplicatesKey to true))
        }
    }

    suspend fun stopScan() = withContext(Dispatchers.Main) {
        onFound = null
        if (rediscovered == null) manager?.stopScan()
        Unit
    }

    private class CentralDelegate : NSObject(), CBCentralManagerDelegateProtocol {

        override fun centralManagerDidUpdateState(central: CBCentralManager) {
            state.value = central.state
            LeHold.powered(central.state)
        }

        // Before the state: the links iOS kept while Visor was not running.
        override fun centralManager(central: CBCentralManager, willRestoreState: Map<Any?, *>) {
            LeHold.restored((willRestoreState[CBCentralManagerRestoredStatePeripheralsKey] as? List<*>).orEmpty().filterIsInstance<CBPeripheral>())
        }

        @ObjCSignatureOverride
        override fun centralManager(central: CBCentralManager, didConnectPeripheral: CBPeripheral) {
            ancs.value = didConnectPeripheral.ancsAuthorized
            connects[didConnectPeripheral.identifier.UUIDString]?.complete(null)
            LeHold.linked(didConnectPeripheral)
        }

        @ObjCSignatureOverride
        override fun centralManager(central: CBCentralManager, didUpdateANCSAuthorizationForPeripheral: CBPeripheral) {
            ancs.value = didUpdateANCSAuthorizationForPeripheral.ancsAuthorized
        }

        @ObjCSignatureOverride
        override fun centralManager(central: CBCentralManager, didFailToConnectPeripheral: CBPeripheral, error: NSError?) {
            // iOS may give no reason, and null here means connected.
            connects[didFailToConnectPeripheral.identifier.UUIDString]?.complete(error ?: NSError.errorWithDomain(CBErrorDomain, CBErrorConnectionFailed, null))
            LeHold.failed(didFailToConnectPeripheral, error)
        }

        @ObjCSignatureOverride
        override fun centralManager(central: CBCentralManager, didDisconnectPeripheral: CBPeripheral, error: NSError?) {
            val id = didDisconnectPeripheral.identifier.UUIDString
            // A link that ends under an open or a read says why here: a pairing refused comes this way too.
            channels.remove(id)?.complete(null to error)
            reads.remove(id)?.done?.complete(PsmAnswer(null, error, dropped = true))
            disconnects.remove(id)?.invoke(error?.localizedDescription ?: "the glasses closed the link")
            LeHold.dropped(didDisconnectPeripheral, error)
        }

        override fun centralManager(
            central: CBCentralManager,
            didDiscoverPeripheral: CBPeripheral,
            advertisementData: Map<Any?, *>,
            RSSI: NSNumber,
        ) {
            rediscovered?.invoke(didDiscoverPeripheral)
            val found = onFound ?: return
            val maker = (advertisementData[CBAdvertisementDataManufacturerDataKey] as? NSData)?.toByteArray() ?: ByteArray(0)
            // After the company id: the product (0x0102 is Ray-Ban Meta Gen 2) and whether they take a new phone.
            val advert = if (maker.size > 2) glassesAdvert(maker.copyOfRange(2, maker.size)) else null
            val name = (advertisementData[CBAdvertisementDataLocalNameKey] as? String) ?: didDiscoverPeripheral.name ?: "Meta glasses"
            val glasses = NearbyGlasses(didDiscoverPeripheral.identifier.UUIDString, name, RSSI.intValue, advert?.product ?: 0, advert?.pairing == true)
            val before = heard[glasses.identifier]
            // One advertisement may come without the maker's data: it says nothing of the pairing mode.
            if (before != null && (advert == null || (before.pairing == glasses.pairing && before.productId == glasses.productId))) return
            heard[glasses.identifier] = glasses
            found(glasses)
        }
    }

    private class PeripheralDelegate : NSObject(), CBPeripheralDelegateProtocol {
        override fun peripheral(peripheral: CBPeripheral, didOpenL2CAPChannel: CBL2CAPChannel?, error: NSError?) {
            val waiting = channels.remove(peripheral.identifier.UUIDString)
            val delivered = waiting?.complete((if (error == null) didOpenL2CAPChannel else null) to error)
            if (delivered != true || error != null) {
                didOpenL2CAPChannel?.inputStream?.close()
                didOpenL2CAPChannel?.outputStream?.close()
            }
        }

        // The PSM characteristic's read, and its subscription, which [LeHold] keeps.
        override fun peripheral(peripheral: CBPeripheral, didDiscoverServices: NSError?) {
            LeHold.servicesFound(peripheral, didDiscoverServices)
            reads[peripheral.identifier.UUIDString]?.servicesFound(peripheral, didDiscoverServices)
        }

        @ObjCSignatureOverride
        override fun peripheral(peripheral: CBPeripheral, didDiscoverCharacteristicsForService: CBService, error: NSError?) {
            LeHold.characteristicsFound(peripheral, didDiscoverCharacteristicsForService, error)
            if (didDiscoverCharacteristicsForService.UUID == CBUUID.UUIDWithString(META_SERVICE)) {
                reads[peripheral.identifier.UUIDString]?.characteristicsFound(peripheral, didDiscoverCharacteristicsForService, error)
            }
        }

        @ObjCSignatureOverride
        override fun peripheral(peripheral: CBPeripheral, didUpdateNotificationStateForCharacteristic: CBCharacteristic, error: NSError?) {
            LeHold.subscribed(peripheral, didUpdateNotificationStateForCharacteristic, error)
        }

        @ObjCSignatureOverride
        override fun peripheral(peripheral: CBPeripheral, didUpdateValueForCharacteristic: CBCharacteristic, error: NSError?) {
            // The keep-alive is one byte, 0x00, every 10 s while L2CAP is down: only an error or a PSM, two bytes
            // at least, answers a read that waits.
            val read = reads[peripheral.identifier.UUIDString]
            val value = didUpdateValueForCharacteristic.value?.toByteArray()
            if (read != null && read.asked && !read.done.isCompleted && didUpdateValueForCharacteristic.UUID == PSM_CHARACTERISTIC &&
                (error != null || (value?.size ?: 0) >= PSM_VALUE_BYTES)
            ) {
                read.done.complete(PsmAnswer(value, error))
                return
            }
            LeHold.notified(peripheral, didUpdateValueForCharacteristic, error)
        }
    }

    /** What a PSM read found: the value, or the error, [dropped] when the link went under it. */
    private class PsmAnswer(val value: ByteArray?, val error: NSError?, val dropped: Boolean = false)

    /** One read of the PSM characteristic, step by step: the glasses' service, the characteristic, its value. Main queue. */
    private class PsmRead {
        val done = CompletableDeferred<PsmAnswer>()
        var asked = false
            private set

        // Each step asks only for what iOS has not found yet; a list iOS hands back is complete for what it was asked.
        fun next(peripheral: CBPeripheral) {
            val service = metaService(peripheral) ?: return peripheral.discoverServices(listOf(CBUUID.UUIDWithString(META_SERVICE)))
            val characteristic = psmCharacteristic(service) ?: return peripheral.discoverCharacteristics(listOf(PSM_CHARACTERISTIC), service)
            read(peripheral, characteristic)
        }

        // No glasses service or no PSM characteristic: nothing to read again, the PSM known is opened at once.
        fun servicesFound(peripheral: CBPeripheral, error: NSError?) {
            if (asked || done.isCompleted) return
            if (metaService(peripheral) == null) done.complete(PsmAnswer(null, null)) else next(peripheral)
        }

        fun characteristicsFound(peripheral: CBPeripheral, service: CBService, error: NSError?) {
            if (asked || done.isCompleted) return
            val characteristic = psmCharacteristic(service)
            if (characteristic == null) done.complete(PsmAnswer(null, null)) else read(peripheral, characteristic)
        }

        private fun read(peripheral: CBPeripheral, characteristic: CBCharacteristic) {
            asked = true
            peripheral.readValueForCharacteristic(characteristic)
        }
    }

    /** The glasses want an encrypted or bonded link: while iOS pairs, or after the person said no. */
    private fun NSError.refusal(): Boolean = domain == CBATTErrorDomain && (
        code == CBATTErrorInsufficientAuthentication || code == CBATTErrorInsufficientAuthorization ||
            code == CBATTErrorInsufficientEncryption || code == CBATTErrorInsufficientEncryptionKeySize
        )

    /** The pairing has ended for good: the person left iOS's question, or one side dropped the bond. */
    private fun NSError.pairingEnded(): TransportConnectException? =
        if (domain == CBErrorDomain && (code == CBErrorPeerRemovedPairingInformation || code == CBErrorEncryptionTimedOut)) notPaired(this) else null

    private fun notPaired(error: NSError) = TransportConnectException(
        ConnectFailure.NOT_PAIRED, "the iPhone did not pair: ${error.localizedDescription}",
        PairingEnded(
            when {
                error.domain == CBErrorDomain && error.code == CBErrorPeerRemovedPairingInformation -> BondProblem.FORGOTTEN
                error.domain == CBErrorDomain && error.code == CBErrorEncryptionTimedOut -> BondProblem.UNANSWERED
                else -> BondProblem.REFUSED
            },
        ),
    )

    // One word; the keep-alive is a single byte.
    private const val PSM_VALUE_BYTES = 2
    private const val AGAIN_MS = 1_500L
    private const val READ_AGAIN = 5
    private const val OPEN_TRIES = 6
    private const val STATE_MS = 5_000L
    private const val SETTLE_MS = 3_000L
    private const val RESTORE_ID = "com.macedonga.visor.central"

}

/** The iPhone's own pairing with the glasses came to nothing, or is gone from their side: [problem] says which. */
internal class PairingEnded(val problem: BondProblem) : Exception()

/** How the iPhone's own pairing ended a connect, when that is why [error] came. */
internal fun bondProblem(error: Throwable?): BondProblem? = generateSequence(error) { it.cause }.filterIsInstance<PairingEnded>().firstOrNull()?.problem
