@file:OptIn(KitInternal::class)

package com.macedonga.visor.dat

import android.content.Context
import com.macedonga.visor.band.BandLink
import com.macedonga.visor.band.Bands
import com.macedonga.visor.band.KeptAuthority
import com.macedonga.visor.band.ManifestError
import com.macedonga.visor.band.ManifestKeys
import com.macedonga.visor.band.PairManifests
import com.macedonga.visor.core.connection.GlassesConnection
import com.macedonga.visor.core.identity.ConstellationManifest
import com.macedonga.visor.core.identity.IdentityStore
import com.macedonga.visor.core.protocol.EcPrivateKey
import com.macedonga.visor.core.protocol.Ecdh
import com.macedonga.visor.core.session.LinkState
import com.macedonga.visor.kit.KitException
import com.macedonga.visor.kit.protocol.ErrorCode
import com.macedonga.visor.kit.protocol.KitInternal
import com.macedonga.visor.log.EventLog
import com.macedonga.visor.setup.Provisioner
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Visor's constellation manifest for a pair ([PairManifests]), with the keys in [ToolkitStore] and the glasses' receipt
 * key read by a change of owner. Its errors are the toolkit's, for the apps that asked.
 */
@Singleton
class Manifests @Inject constructor(
    @ApplicationContext private val context: Context,
    private val connection: GlassesConnection,
    private val store: ToolkitStore,
    private val identities: IdentityStore,
    private val provisioner: Provisioner,
    bands: Bands,
    bandLink: BandLink,
    sync: ManifestSync,
    private val log: EventLog,
) {
    private val keys = object : ManifestKeys {
        override fun kept(serial: String): KeptAuthority? =
            store.pair(serial)?.let { KeptAuthority(ToolkitStore.pkcs8(it.authority), it.authorityPublic, it.groupId) }

        override fun newAuthority(): Pair<EcPrivateKey, ByteArray> = Ecdh.generateEphemeral().let { it.privateKey to it.publicKey64 }

        override fun appKey(): ByteArray = store.appKey().second

        override val appId: String get() = context.packageName
    }
    private val manifests = PairManifests(identities, bands, bandLink, sync, keys)

    /** The glasses, and each band Visor set up with them, as the manifest lists them by their receipt keys. */
    fun devices(serial: String, address: String, build: String): List<ConstellationManifest.Device> = kit { manifests.devices(serial, address, build) }

    /** Reads the glasses' receipt key when Visor has none: a change of owner with the same key, about a second. */
    suspend fun receiptKey(address: String, serial: String) {
        if (identities.load(serial)?.devicePublicKey != null) return
        provisioner.start(address)
        val end = withTimeoutOrNull(PROVISION_MS) { provisioner.status.first { it is Provisioner.Status.Done || it is Provisioner.Status.Failed } }
        if (end !is Provisioner.Status.Done || identities.load(serial)?.devicePublicKey == null) {
            throw KitException(ErrorCode.FAILED, "Visor could not read the glasses' key from Meta.")
        }
        withTimeoutOrNull(RECONNECT_MS) { connection.state.first { it.link == LinkState.READY } }
            ?: throw KitException(ErrorCode.NOT_CONNECTED, "The glasses did not come back after their key was read.")
    }

    /** Signs and installs a new manifest for the pair ([PairManifests.install]). Returns what Visor keeps for the pair; the toolkit's grants carry over. */
    suspend fun install(serial: String, address: String, build: String): ToolkitPair {
        val signed = kit { manifests.install(serial, address, build) }
        val before = store.pair(serial)
        val pair = ToolkitPair(
            signed.authority.encoded, signed.authorityPublic, signed.version, signed.salt, signed.groupId, signed.devices,
            granted = before?.granted ?: false, speechGranted = before?.speechGranted ?: false, manifest = signed.manifest,
        )
        store.save(serial, pair)
        log.add("Manifest: ${signed.version} installed on $serial with ${signed.devices.size} devices")
        return pair
    }

    private inline fun <T> kit(block: () -> T): T = try {
        block()
    } catch (e: ManifestError) {
        val code = when (e.kind) {
            ManifestError.Kind.FAILED -> ErrorCode.FAILED
            ManifestError.Kind.UNSUPPORTED -> ErrorCode.UNSUPPORTED
        }
        throw KitException(code, e.message.orEmpty(), reason = e.reason)
    }

    companion object {
        /** The [KitException] reason when a band set up with the glasses did not answer. */
        const val BAND_AWAY = PairManifests.BAND_AWAY
        private const val PROVISION_MS = 60_000L
        private const val RECONNECT_MS = 60_000L
    }
}
