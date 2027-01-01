package com.macedonga.visor.shared

import com.macedonga.visor.band.BAND_PRODUCTS
import com.macedonga.visor.band.BandBook
import com.macedonga.visor.band.BandLink
import com.macedonga.visor.band.BandRecord
import com.macedonga.visor.band.BandSetup
import com.macedonga.visor.band.BandSetup.Reason
import com.macedonga.visor.band.BandSetup.Status
import com.macedonga.visor.core.connection.GlassesConnection
import com.macedonga.visor.core.identity.BundleState
import com.macedonga.visor.core.identity.IdentityBundle
import com.macedonga.visor.core.identity.IdentityStore
import com.macedonga.visor.core.identity.nowIso
import com.macedonga.visor.core.identity.provision.WrongOwnerError
import com.macedonga.visor.core.identity.provision.provision
import com.macedonga.visor.core.identity.token.TokenError
import com.macedonga.visor.core.identity.token.WebLoginSource
import com.macedonga.visor.core.protocol.Band
import com.macedonga.visor.core.transport.ConnectFailure
import com.macedonga.visor.core.transport.TransportConnectException
import com.macedonga.visor.log.LogBook
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import platform.Foundation.NSUserDefaults

/** The bands set up on this iPhone: each owner key in the Keychain, apart from the glasses', and its Display in the defaults. */
internal class IosBands : BandBook {
    private val keys = IdentityStore(service = "com.macedonga.visor.band")
    private val defaults = NSUserDefaults.standardUserDefaults
    private val _all = MutableStateFlow(read())
    override val all: StateFlow<List<BandRecord>> = _all.asStateFlow()

    override fun save(band: BandRecord) {
        val key = band.key ?: return
        // One band per Display.
        _all.value.filter { it.serial != band.serial && band.glasses != null && it.glasses == band.glasses }.forEach {
            keys.remove(it.serial)
            defaults.removeObjectForKey(GLASSES + it.serial)
        }
        keys.save(IdentityBundle(key, band.address, band.serial, nowIso(), "band", BundleState.VERIFIED, band.publicKey))
        if (band.glasses != null) defaults.setObject(band.glasses, GLASSES + band.serial) else defaults.removeObjectForKey(GLASSES + band.serial)
        _all.value = read()
    }

    /** The Keychain has opened, after a restart: the bands read as empty until now. */
    fun reread() {
        _all.value = read()
    }

    private fun read(): List<BandRecord> = keys.all().map {
        BandRecord(it.serial, it.glassesAddress, it.devicePublicKey, defaults.stringForKey(GLASSES + it.serial), it.privateKeyPem)
    }

    private companion object {
        const val GLASSES = "band.glasses."
    }
}

/** The band heard advertising within [millis], one in pairing mode first; with [first], the first band heard, at once. */
internal suspend fun bandNearby(millis: Long, first: Boolean): String? {
    val heard = HashMap<String, Pair<Boolean, Int>>()
    val any = CompletableDeferred<Unit>()
    Bluetooth.scan { found ->
        if (found.productId !in BAND_PRODUCTS) return@scan
        heard[found.identifier] = found.pairing to found.rssi
        any.complete(Unit)
    }
    try {
        if (first) withTimeoutOrNull(millis) { any.await() } else delay(millis)
    } finally {
        Bluetooth.stopScan()
    }
    val best = heard.maxByOrNull { (_, v) -> (if (v.first) 1_000 else 0) + v.second }
    if (best != null) LeHold.note("heard ${heard.size} band(s), the one taken ${if (best.value.first) "in" else "not in"} pairing mode, ${best.value.second} dBm")
    return best?.key
}

/**
 * [BandSetup] on an iPhone: the band heard nearby, in pairing mode on its charger, changed owner over its own PSM. iOS
 * asks the person to pair as the link first opens, as it does for the glasses.
 */
internal class IosBandSetup(
    private val connection: GlassesConnection,
    private val store: IdentityStore,
    private val bands: BandBook,
    private val link: BandLink,
    private val login: WebLoginSource,
    private val log: LogBook,
) : BandSetup {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val _status = MutableStateFlow<Status>(Status.Idle)
    override val status: StateFlow<Status> = _status.asStateFlow()

    override fun start() {
        if (_status.value is Status.Running) return
        _status.value = Status.Running(null)
        scope.launch {
            val glasses = connection.pair.value
            if (glasses == null || store.ownerKeyPem() == null) return@launch fail(Reason.NO_GLASSES)
            if (!login.hasCachedLogin) return@launch fail(Reason.LOGGED_OUT)
            link.release()
            try {
                val identifier = bandNearby(SCAN_MS, first = false) ?: return@launch fail(Reason.NOT_PAIRED)
                log.add("Band setup: changing owner on $identifier")
                // No existing key: the band gets one of its own.
                val result = provision(
                    transport = LeTransport(identifier, psm = Band.PSM, openMs = LeTransport.PAIRING_MS, ancs = false),
                    source = login,
                    waitsForOffer = true,
                    onLink = { log.add("Band setup: link $it") },
                ) { step ->
                    _status.value = Status.Running(step)
                    log.add("Band setup: ${step.name.lowercase()}")
                }
                // The key Meta's final receipt names is the one the Display's lease hints use.
                bands.save(BandRecord(result.serial, identifier, result.deviceEcPublicKey, glasses, key = result.keyPem))
                log.add("Band setup: owner changed. Serial ${result.serial}, device key " + if (result.deviceEcPublicKey != null) "from receipt" else "none")
                _status.value = Status.Done(result.serial)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                fail(reason(error), error.message.orEmpty())
            } finally {
                link.hold()
            }
        }
    }

    private fun reason(error: Exception): Reason = when {
        error is WrongOwnerError -> Reason.WRONG_OWNER
        error is TokenError -> BandSetup.reason(error)
        bondProblem(error) != null -> Reason.REFUSED
        error is TransportConnectException -> when (error.failure) {
            ConnectFailure.BLUETOOTH_OFF, ConnectFailure.PERMISSION_REFUSED -> Reason.BLUETOOTH_OFF
            ConnectFailure.NO_ANSWER -> Reason.NO_ANSWER
            else -> Reason.FAILED
        }
        else -> Reason.FAILED
    }

    private fun fail(reason: Reason, detail: String = "") {
        log.add("Band setup failed: $reason $detail")
        _status.value = Status.Failed(reason)
    }

    private companion object {
        const val SCAN_MS = 15_000L
    }
}
