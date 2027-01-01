package com.macedonga.visor.band

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import com.macedonga.visor.band.BandSetup.Reason
import com.macedonga.visor.band.BandSetup.Status
import com.macedonga.visor.core.connection.GlassesConnection
import com.macedonga.visor.core.identity.IdentityStore
import com.macedonga.visor.core.identity.devicePublicKey
import com.macedonga.visor.core.identity.provision.ProvisionStep
import com.macedonga.visor.core.identity.provision.WrongOwnerError
import com.macedonga.visor.core.identity.provision.provision
import com.macedonga.visor.core.identity.token.TokenError
import com.macedonga.visor.core.protocol.Band
import com.macedonga.visor.core.transport.BluetoothLeTransport
import com.macedonga.visor.log.EventLog
import com.macedonga.visor.login.MetaLogin
import com.macedonga.visor.setup.BAND_NAME
import com.macedonga.visor.setup.BondFailed
import com.macedonga.visor.setup.NearbyGlasses
import com.macedonga.visor.setup.words
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** [BandSetup] on Android: the band found among the phone's bonds, or heard and bonded, then changed owner. */
@Singleton
class BondedBandSetup @Inject constructor(
    @ApplicationContext private val context: Context,
    private val connection: GlassesConnection,
    private val store: IdentityStore,
    private val bands: Bands,
    private val link: BandLink,
    private val nearby: NearbyGlasses,
    private val login: MetaLogin,
    private val log: EventLog,
) : BandSetup {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val _status = MutableStateFlow<Status>(Status.Idle)
    override val status: StateFlow<Status> = _status.asStateFlow()

    override fun start() {
        if (_status.value is Status.Running) return
        _status.value = Status.Running(null)
        scope.launch {
            val glasses = connection.pair.value
            val owned = withContext(Dispatchers.IO) { store.ownerKeyPem() != null }
            if (glasses == null || !owned) return@launch fail(Reason.NO_GLASSES)
            if (!withContext(Dispatchers.IO) { login.source.hasCachedLogin }) return@launch fail(Reason.LOGGED_OUT)
            link.release()
            try {
                // A band paired more than once leaves a bond per pairing; the one that answers is the band. A band that
                // forgot this phone answers none of them, so then the band heard nearby is bonded here, as the glasses are.
                val bonded = bondedBands()
                val address = bonded.firstOrNull { reachable(it) }
                    ?: nearby.bandNearby()?.let { nearby.bond(it) }?.takeIf { reachable(it) }
                    ?: return@launch fail(if (bonded.isEmpty()) Reason.NOT_PAIRED else Reason.NO_ANSWER)
                log.add("Band setup: changing owner on $address")
                val result = provision(
                    transport = BluetoothLeTransport(context, address, defaultPsm = Band.PSM, randomAddress = true),
                    // No existing key: the band gets one of its own.
                    source = login.source,
                    waitsForOffer = true,
                    onLink = { log.add("Band setup: link $it") },
                ) { step ->
                    _status.value = Status.Running(step)
                    log.add("Band setup: ${step.words()}")
                }
                // The key Meta's final receipt names is the one the Display's lease hints use; the certificate's is a fallback.
                val publicKey = result.deviceEcPublicKey ?: result.deviceCert?.let(::devicePublicKey)
                bands.save(BandRecord(result.serial, address, publicKey, glasses, key = result.keyPem))
                val from = if (result.deviceEcPublicKey != null) "receipt" else if (publicKey != null) "certificate" else "none"
                log.add("Band setup: owner changed. Serial ${result.serial}, device key from $from")
                _status.value = Status.Done(result.serial)
            } catch (failed: BondFailed) {
                fail(
                    when (failed.why) {
                        BondFailed.Why.NO_ANSWER -> Reason.NO_ANSWER
                        // The band takes a new phone only while it is in pairing mode, on its charger.
                        BondFailed.Why.REFUSED -> Reason.REFUSED
                        BondFailed.Why.BLUETOOTH_OFF -> Reason.BLUETOOTH_OFF
                    },
                    failed.why.name,
                )
            } catch (error: TokenError) {
                fail(BandSetup.reason(error), error.message.orEmpty())
            } catch (error: Exception) {
                val wrong = error is WrongOwnerError
                fail(if (wrong) Reason.WRONG_OWNER else Reason.FAILED, error.message ?: error.javaClass.simpleName)
            } finally {
                link.hold()
            }
        }
    }

    private fun fail(reason: Reason, detail: String = "") {
        log.add("Band setup failed: $reason $detail")
        _status.value = Status.Failed(reason)
    }

    @SuppressLint("MissingPermission")
    private fun bondedBands(): List<String> = runCatching {
        context.getSystemService(BluetoothManager::class.java)?.adapter?.bondedDevices.orEmpty()
            .filter { it.type != BluetoothDevice.DEVICE_TYPE_CLASSIC && BAND_NAME.containsMatchIn(it.name.orEmpty()) }
            .map { it.address }
    }.getOrDefault(emptyList())

    /** A GATT connection that comes up within a few seconds: this bond is the band's current one. */
    @SuppressLint("MissingPermission")
    private suspend fun reachable(address: String): Boolean {
        val device = context.getSystemService(BluetoothManager::class.java)?.adapter?.getRemoteDevice(address) ?: return false
        val up = CompletableDeferred<Boolean>()
        val gatt = device.connectGatt(
            context, false,
            object : BluetoothGattCallback() {
                override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
                    up.complete(newState == BluetoothProfile.STATE_CONNECTED)
                }
            },
            BluetoothDevice.TRANSPORT_LE,
        ) ?: return false
        return try {
            withTimeoutOrNull(PROBE_MS) { up.await() } == true
        } finally {
            gatt.disconnect()
            gatt.close()
        }
    }

    private companion object {
        const val PROBE_MS = 6_000L
    }
}
