package com.macedonga.visor.core.media

import android.content.Context
import android.util.Log
import com.macedonga.visor.core.connection.GlassesConnection
import com.macedonga.visor.core.connection.GlassesWifi
import com.macedonga.visor.core.connection.SessionHostFactory
import com.macedonga.visor.core.identity.IdentityStore
import com.macedonga.visor.core.transport.LinkMeter
import java.io.File
import java.security.SecureRandom
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The Live on an Android phone: its own Wi-Fi Direct group, the glasses' network, or a Wi-Fi network both are on. */
class AndroidLiveStream(
    private val context: Context,
    connection: GlassesConnection,
    receiver: StreamReceiver,
    store: IdentityStore,
    hosts: SessionHostFactory,
    meter: LinkMeter,
    outputs: LiveOutputs,
    private val networks: GlassesWifi? = null,
) : LiveStream(connection, receiver, store, hosts, meter, outputs) {
    private var group: PhoneGroup? = null
    private var glassesNetwork: GlassesNetwork? = null

    init {
        // Nothing reads live.hevc; free its space.
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch { File(context.filesDir, "live.hevc").delete() }
    }

    /** Put the glasses on this phone's Wi-Fi Direct group and open a session there. False if it did not work; only [live] sets the status. */
    override suspend fun bringUpWifi(band: Int, live: Boolean): Boolean {
        when {
            !wifiIsOn(context) -> return false.also { say("Turn on Wi-Fi first"); if (live) fail(LiveProblem.WIFI_OFF) }
            !wifiDirectAllowed(context) -> return false.also { say("Allow Wi-Fi Direct first"); if (live) fail(LiveProblem.WIFI_DIRECT_DENIED) }
        }
        val (target, bundle) = keyed(live) ?: return false
        return try {
            val g = PhoneGroup(context).also { group = it }
            say("Starting Wi-Fi Direct")
            val mhz = g.create(band)
            groupBand = band
            say("The phone's group is up on $mhz MHz")
            val own = phoneWifiMhz(context)
            if (radioTakesTurns(context, own, mhz)) say("The phone's own Wi-Fi is on $own MHz: its radio takes turns between that and the group")
            var result: JoinResult? = null
            // Fresh out of a group, or of a Wi-Fi firmware restart, they answer INTERNAL_ERROR for up to half a minute.
            for (attempt in 1..JOIN_TRIES) {
                if (attempt > 1) delay(4_000)
                say("Asking the glasses to join ${g.ssid}" + if (attempt > 1) " (try $attempt)" else "")
                val r = joinGlasses(connection, g.ssid, g.passphrase, BW_20MHZ, 45_000)
                if (r == null) {
                    say("The glasses did not answer the Wi-Fi join")
                    break
                }
                if (r.ok) {
                    result = r
                    break
                }
                say("The glasses could not join Wi-Fi Direct (${r.statusName})")
            }
            if (result == null) {
                if (live) failUnlessRestarting(LiveProblem.JOIN_FAILED)
                return false
            }
            g.joined()
            activeWifi = LiveWifi.DIRECT
            activeSsid = ""
            say("The glasses joined at ${result.address}:${result.port}")
            if (live) phase(LivePhase.GLASSES)
            val address = checkNotNull(result.address)
            val sockets = pastVpn(context, address)
            if (sockets != null) say("A VPN takes what goes to the glasses; trying the phone's address on its group too")
            openWifiSession(target, bundle, address, result.port, sockets, live, if (sockets != null) LiveProblem.VPN else LiveProblem.SESSION_FAILED)
        } catch (unavailable: WifiUnavailable) {
            say("Wi-Fi Direct: ${unavailable.message}")
            if (live) failUnlessRestarting(LiveProblem.JOIN_FAILED)
            false
        }
    }

    /**
     * The glasses host the network and the phone joins it: their own 2.4 GHz network at 20 MHz, where they keep the
     * width they are asked for. Android asks the person to allow the join. False if it did not work.
     */
    override suspend fun bringUpGlassesNetwork(): Boolean {
        when {
            !wifiIsOn(context) -> return false.also { say("Turn on Wi-Fi first"); fail(LiveProblem.WIFI_OFF) }
            !localNetworkAllowed(context) -> return false.also { say("Allow local network access first"); fail(LiveProblem.LOCAL_NETWORK_DENIED) }
        }
        val (target, bundle) = keyed(live = true) ?: return false
        val ssid = "Visor-%04x".format(SecureRandom().nextInt(0x10000))
        val password = randomPassword()
        return try {
            val info = askToHost(ssid, password, countryCode(context))
            if (info == null) {
                say("The glasses did not answer")
                failUnlessRestarting(LiveProblem.JOIN_FAILED)
                return false
            }
            if (!info.ok) {
                say("The glasses could not host a network (${info.statusName})")
                failUnlessRestarting(LiveProblem.JOIN_FAILED)
                return false
            }
            onGlassesNetwork = true
            activeWifi = LiveWifi.GLASSES
            activeSsid = ""
            say("The glasses host ${info.ssid} at ${info.address}:${info.port}; joining it")
            val net = GlassesNetwork(context).also { glassesNetwork = it }
            val network = net.join(info.ssid, info.password)
            // A VPN that apps may not bypass refuses every socket on another network.
            runCatching { network.socketFactory.createSocket().close() }.exceptionOrNull()?.let { refused ->
                say("A VPN on this phone keeps Visor off the glasses' network (${refused.message})")
                fail(LiveProblem.VPN)
                return false
            }
            say("The phone is on the glasses' network")
            phase(LivePhase.GLASSES)
            openWifiSession(target, bundle, checkNotNull(info.address), info.port, network.socketFactory, live = true)
        } catch (unavailable: WifiUnavailable) {
            say("Wi-Fi: ${unavailable.message}")
            failUnlessRestarting(LiveProblem.JOIN_FAILED)
            false
        }
    }

    /**
     * Put the glasses on a regular Wi-Fi network (LAN/WAN) and open a session directly to their address, leaving the
     * phone on its own network. Uses configured credentials, or looks up the phone's Wi-Fi in the glasses' saved list.
     */
    override suspend fun bringUpLanNetwork(configuredSsid: String, configuredPassword: String, open: Boolean): Boolean {
        when {
            !lanReachable(context) -> return false.also { say("Turn on Wi-Fi first"); fail(LiveProblem.WIFI_OFF) }
            !localNetworkAllowed(context) -> return false.also { say("Allow local network access first"); fail(LiveProblem.LOCAL_NETWORK_DENIED) }
        }
        val (target, bundle) = keyed(live = true) ?: return false
        val phoneSsid = phoneWifiSsid(context)
        val ssid = configuredSsid.ifEmpty { phoneSsid.orEmpty() }
        if (ssid.isEmpty()) {
            say("No Wi-Fi network configured for LAN streaming (and Android did not report the phone's Wi-Fi)")
            fail(LiveProblem.NO_NETWORK)
            return false
        }
        val passphrase = when {
            configuredSsid.isNotEmpty() && open -> ""
            configuredSsid.isNotEmpty() && configuredPassword.isNotEmpty() -> configuredPassword
            else -> {
                say("Reading the saved password for $ssid from the glasses")
                networks?.keyOf(ssid) ?: run {
                    say("No password for $ssid: enter it in Live view settings")
                    fail(LiveProblem.NO_NETWORK)
                    return false
                }
            }
        }
        val ownMhz = phoneWifiMhz(context)
        if (ownMhz >= 4900 && (phoneSsid == null || phoneSsid == ssid)) {
            say("The phone's Wi-Fi is on $ownMhz MHz; 5 GHz channels 80 MHz wide can stall the glasses' Wi-Fi")
        }
        var result: JoinResult? = null
        var failures = 0
        for (attempt in 1..JOIN_TRIES) {
            if (attempt > 1) delay(4_000)
            say("Asking the glasses to join $ssid" + if (attempt > 1) " (try $attempt)" else "")
            val r = joinGlasses(connection, ssid, passphrase, BW_UNSPECIFIED, 45_000)
            if (r == null) {
                say("The glasses did not answer the Wi-Fi join")
                break
            }
            if (r.ok) {
                result = r
                break
            }
            say("The glasses could not join $ssid (${r.statusName})")
            // Transient Wi-Fi restarts (INTERNAL_ERROR/BUSY) recover over ~30 s; other join failures give up sooner.
            if (!r.retryable) break
            if (!r.transient && ++failures >= LAN_JOIN_TRIES) break
        }
        if (result == null) {
            failUnlessRestarting(LiveProblem.JOIN_FAILED)
            return false
        }
        onLanNetwork = true
        activeWifi = LiveWifi.NETWORK
        activeSsid = ssid
        val address = checkNotNull(result.address)
        say("The glasses joined $ssid at $address:${result.port}")
        phase(LivePhase.GLASSES)
        return openWifiSession(target, bundle, address, result.port, lanSocketFactory(context), live = true)
    }

    override suspend fun letGo() {
        group?.remove()
        group = null
        glassesNetwork?.leave()
        glassesNetwork = null
    }

    override suspend fun micTaken(): Boolean = headsetMicTaken(context)

    override suspend fun jpeg(replay: Replay): ByteArray? = grabJpeg(replay, quality = 88)

    // Followed over adb: logcat -s VisorLive.
    override fun trace(line: String) {
        Log.i("VisorLive", line)
    }
}

actual fun streamClockNs(): Long = System.nanoTime()

actual fun elapsedClockNs(): Long = android.os.SystemClock.elapsedRealtimeNanos()
