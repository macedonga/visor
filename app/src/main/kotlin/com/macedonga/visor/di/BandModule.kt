package com.macedonga.visor.di

import android.content.Context
import com.macedonga.visor.band.BandLink
import com.macedonga.visor.band.BandPair
import com.macedonga.visor.band.BandPeers
import com.macedonga.visor.band.BandSetup
import com.macedonga.visor.band.Bands
import com.macedonga.visor.band.BondedBandSetup
import com.macedonga.visor.band.DeviceLease
import com.macedonga.visor.band.HeldManifest
import com.macedonga.visor.band.PairManifest
import com.macedonga.visor.core.connection.GlassesConnection
import com.macedonga.visor.core.identity.IdentityStore
import com.macedonga.visor.core.protocol.Band
import com.macedonga.visor.core.transport.BluetoothLeTransport
import com.macedonga.visor.dat.Manifests
import com.macedonga.visor.dat.ToolkitStore
import com.macedonga.visor.kit.KitException
import com.macedonga.visor.log.EventLog
import com.macedonga.visor.setup.NearbyGlasses
import com.macedonga.visor.shared.BandModel
import com.macedonga.visor.shared.LinkedBand
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/** The band's common code over Android's Bluetooth, files and preferences. */
@Module
@InstallIn(SingletonComponent::class)
object BandModule {
    @Provides
    @Singleton
    fun peers(connection: GlassesConnection): BandPeers = BandPeers(connection)

    @Provides
    @Singleton
    fun lease(bands: Bands, log: EventLog): DeviceLease = DeviceLease(bands, log)

    @Provides
    @Singleton
    fun link(
        @ApplicationContext context: Context,
        connection: GlassesConnection,
        bands: Bands,
        store: IdentityStore,
        peers: BandPeers,
        nearby: NearbyGlasses,
        toolkit: ToolkitStore,
        log: EventLog,
    ): BandLink {
        val prefs = context.getSharedPreferences("band", Context.MODE_PRIVATE)
        return BandLink(
            connection, bands, store, peers,
            transport = { address -> BluetoothLeTransport(context, address, defaultPsm = Band.PSM, randomAddress = true) },
            hear = { millis -> nearby.bandNearby(first = true, millis = millis) },
            manifestOf = { glasses -> toolkit.pair(glasses)?.let { pair -> pair.manifest?.let { HeldManifest(pair.authorityPublic, it, pair.salt) } } },
            sharedBefore = prefs.getBoolean(SHARE_KEY, false),
            keepShared = { on -> prefs.edit().putBoolean(SHARE_KEY, on).apply() },
            relayedBefore = prefs.getStringSet(RELAYED_KEY, null).orEmpty().toSet(),
            keepRelayed = { serials -> prefs.edit().putStringSet(RELAYED_KEY, serials).apply() },
            log = log,
        )
    }

    @Provides
    @Singleton
    fun setup(bonded: BondedBandSetup): BandSetup = bonded

    @Provides
    @Singleton
    fun pair(
        connection: GlassesConnection,
        bands: Bands,
        link: BandLink,
        peers: BandPeers,
        setup: BandSetup,
        manifests: Manifests,
        lease: DeviceLease,
        log: EventLog,
    ): BandPair = BandPair(
        connection, bands, link, peers, setup,
        object : PairManifest {
            override suspend fun install(glasses: String, address: String, build: String) {
                manifests.receiptKey(address, glasses)
                manifests.install(glasses, address, build)
            }

            override fun bandAway(error: Exception): Boolean = (error as? KitException)?.reason == Manifests.BAND_AWAY
        },
        lease, log,
    )

    @Provides
    @Singleton
    fun model(connection: GlassesConnection, link: BandLink, pair: BandPair, setup: BandSetup, peers: BandPeers, bands: Bands): BandModel =
        LinkedBand(connection, link, pair, setup, peers, bands)

    private const val SHARE_KEY = "share_with_display"
    private const val RELAYED_KEY = "told_relay"
}
