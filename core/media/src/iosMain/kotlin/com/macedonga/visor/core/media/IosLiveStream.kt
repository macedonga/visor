package com.macedonga.visor.core.media

import com.macedonga.visor.core.connection.GlassesConnection
import com.macedonga.visor.core.connection.SessionHostFactory
import com.macedonga.visor.core.identity.IdentityStore
import com.macedonga.visor.core.protocol.nanoTime
import com.macedonga.visor.core.transport.LinkMeter
import platform.CallKit.CXCall
import platform.CallKit.CXCallObserver

/**
 * The Live on an iPhone, over the import's own networks: one both are on, else the glasses' own network. The ladder
 * picks, so every Wi-Fi choice climbs it, and it tells the glasses to let go over Bluetooth, as after an import.
 */
class IosLiveStream(
    connection: GlassesConnection,
    receiver: StreamReceiver,
    store: IdentityStore,
    hosts: SessionHostFactory,
    meter: LinkMeter,
    outputs: LiveOutputs,
    private val network: ImportNetwork,
) : LiveStream(connection, receiver, store, hosts, meter, outputs) {
    private var path: ImportNetwork.Path? = null
    private val calls = CXCallObserver()

    override suspend fun bringUpWifi(band: Int, live: Boolean): Boolean = climb(LiveWifi.DIRECT, live)

    override suspend fun bringUpGlassesNetwork(): Boolean = climb(LiveWifi.GLASSES, live = true)

    override suspend fun bringUpLanNetwork(configuredSsid: String, configuredPassword: String, open: Boolean): Boolean =
        climb(LiveWifi.NETWORK, live = true)

    // The ladder's refusal is for imports while this stream holds Wi-Fi, which by now it does; an import that holds
    // Wi-Fi keeps the Live from starting instead (IosLive.start).
    private suspend fun climb(wifi: LiveWifi, live: Boolean): Boolean {
        val (target, bundle) = keyed(live) ?: return false
        val path = network.open(::say).also { path = it }
        return try {
            path.prepare()
            val link = path.join { }
            activeWifi = wifi
            say("The glasses are on Wi-Fi at ${link.host}:${link.port}")
            if (live) phase(LivePhase.GLASSES)
            openWifiSession(target, bundle, link.host, link.port, link.sockets, live = live)
        } catch (unavailable: WifiUnavailable) {
            say("Wi-Fi: ${unavailable.message}")
            if (live) failUnlessRestarting(LiveProblem.JOIN_FAILED)
            false
        }
    }

    override fun holds(wifi: LiveWifi, band: Int, ssid: String): Boolean = path != null

    override suspend fun letGo() {
        path?.leave()
        path = null
    }

    override val farewell: Int? get() = null

    // An iPhone does not say where another app's call plays, so any call counts.
    override suspend fun micTaken(): Boolean = calls.calls.any { (it as? CXCall)?.hasEnded == false }

    override suspend fun jpeg(replay: Replay): ByteArray? = frameJpeg(replay, quality = 88)
}

actual fun streamClockNs(): Long = nanoTime()

actual fun elapsedClockNs(): Long = nanoTime()
