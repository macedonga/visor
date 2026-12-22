package com.macedonga.visor.band

import com.macedonga.visor.core.connection.GlassesConnection
import com.macedonga.visor.core.connection.productId
import com.macedonga.visor.core.identity.ConstellationManifest
import com.macedonga.visor.core.identity.IdentityStore
import com.macedonga.visor.core.identity.rawPublicKey
import com.macedonga.visor.core.protocol.EcPrivateKey
import com.macedonga.visor.core.protocol.secureRandomBytes
import com.macedonga.visor.core.session.LinkState
import com.macedonga.visor.log.LogBook
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Keeps the glasses on the manifest the phone signed, as the Meta app's ManifestManager does on every connection: the
 * glasses' key salt is read (GET_MANIFEST_VERSION) and, when it is not the salt of the phone's manifest, the authority
 * key and the manifest go again. Glasses that missed a setup, or were given another manifest, catch up when they connect.
 */
open class GlassesManifest(
    private val connection: GlassesConnection,
    /** The manifest the phone keeps for the pair of glasses with this serial. */
    private val held: (serial: String) -> HeldManifest?,
    private val log: LogBook,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    init {
        scope.launch {
            connection.state.map { if (it.link == LinkState.READY) it.info?.serial else null }.distinctUntilChanged().collect { serial ->
                if (serial != null) runCatching { check(serial) }.onFailure { log.add("Manifest: the check failed: ${it.message}") }
            }
        }
    }

    private suspend fun check(serial: String) {
        val pair = held(serial) ?: return
        val now = version()
        if (now != null && now.salt.contentEquals(pair.salt)) return
        log.add("Manifest: the glasses hold ${now?.version ?: "an unreadable one"}, Visor's is ${pair.version}; sending it")
        val after = install(pair.authority, pair.manifest)
        log.add(if (after?.salt?.contentEquals(pair.salt) == true) "Manifest: the glasses took ${after.version}" else "Manifest: the glasses still hold ${after?.version}")
    }

    /** Installs [manifest] under [authority] on the glasses (svc10), and reads back what they then hold. */
    suspend fun install(authority: ByteArray, manifest: ByteArray): ConstellationManifest.Version? {
        connection.submit { it.sendOnService(ConstellationManifest.SERVICE, ConstellationManifest.SET_AUTHORITY_KEY, ConstellationManifest.authorityKey(authority)) }
        ConstellationManifest.chunks(manifest).forEach { (type, chunk) -> connection.submit { it.sendOnService(ConstellationManifest.SERVICE, type, chunk) } }
        return version()
    }

    /** The manifest the glasses hold, or null when they do not answer in 5 s. */
    suspend fun version(): ConstellationManifest.Version? = coroutineScope {
        val reply = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeoutOrNull(5_000) {
                connection.serviceData.first { it.serviceId == ConstellationManifest.SERVICE && it.messageType == ConstellationManifest.VERSION_INFO }
            }
        }
        connection.submit { it.sendOnService(ConstellationManifest.SERVICE, ConstellationManifest.GET_VERSION, ByteArray(0)) }
        reply.await()?.let { ConstellationManifest.version(it.payload) }
    }
}

/** Why a manifest did not go in, in words for the event log and for apps; [reason] names the case apps tell apart. */
class ManifestError(val kind: Kind, message: String, val reason: String? = null) : Exception(message) {
    enum class Kind { FAILED, UNSUPPORTED }
}

/** The authority key and the constellation's id a phone keeps for a pair, from the manifest it signed before. */
class KeptAuthority(val authority: EcPrivateKey, val authorityPublic: ByteArray, val groupId: ByteArray)

/** Where a phone keeps the keys its manifests are made with. */
interface ManifestKeys {
    /** What is kept for the pair [serial], or null when the phone never signed it a manifest. */
    fun kept(serial: String): KeptAuthority?

    /** A new authority key: the private half and the 64-byte public half. */
    fun newAuthority(): Pair<EcPrivateKey, ByteArray>

    /** The 64-byte public half of the app key, made the first time: the key this app's own links to the glasses prove. */
    fun appKey(): ByteArray

    /** The app's package or bundle id, which the glasses name its links' App scope by. */
    val appId: String
}

/** A manifest the glasses took: what the phone keeps of it. [devices] are the listed device keys, hex. */
class SignedManifest(
    val authority: EcPrivateKey,
    val authorityPublic: ByteArray,
    val version: Long,
    val salt: ByteArray,
    val groupId: ByteArray,
    val devices: Set<String>,
    val manifest: ByteArray,
)

/**
 * The phone's constellation manifest for a pair, kept as the Meta app's ManifestManager keeps its own: the glasses, each
 * band set up with them and the app's key, signed by an authority key the phone made. The Display links only to
 * devices its manifest lists, and the band trusts the Display only through the same manifest.
 */
class PairManifests(
    private val identities: IdentityStore,
    private val bands: BandBook,
    private val bandLink: BandLink,
    private val glasses: GlassesManifest,
    private val keys: ManifestKeys,
) {
    /** The glasses, and each band set up with them, as the manifest lists them by their receipt keys. */
    fun devices(serial: String, address: String, build: String): List<ConstellationManifest.Device> {
        val key = identities.load(serial)?.devicePublicKey ?: return emptyList()
        val product = productId(build) ?: throw ManifestError(ManifestError.Kind.UNSUPPORTED, "Visor does not know these glasses' model.", reason = "unknown_model")
        val pair = ConstellationManifest.Device(key, ConstellationManifest.vendorData(product), address, address)
        val withBands = bands.all.value.filter { it.glasses == serial }.mapNotNull { band ->
            val bandKey = band.publicKey?.let(::rawPublicKey) ?: return@mapNotNull null
            ConstellationManifest.Device(bandKey, ConstellationManifest.vendorData(BAND_PRODUCT), "", band.address)
        }
        return listOf(pair) + withBands
    }

    /**
     * Signs a new manifest for the pair, one version past the glasses' own, and installs it on each band set up with
     * them, then on the glasses: a band left out of a new manifest refuses the Display (0xc004), while a Display
     * behind the band takes the band's newer one. Returns what the phone keeps; throws [ManifestError] when it did not go in.
     */
    suspend fun install(serial: String, address: String, build: String): SignedManifest {
        val devices = devices(serial, address, build)
        if (devices.isEmpty()) throw ManifestError(ManifestError.Kind.FAILED, "Visor has no key for these glasses.")
        val before = keys.kept(serial)
        val authority = before?.let { it.authority to it.authorityPublic } ?: keys.newAuthority()
        val group = before?.groupId ?: secureRandomBytes(16)
        val installed = glasses.version() ?: throw ManifestError(ManifestError.Kind.FAILED, "The glasses did not say which manifest they hold.")
        val version = installed.version + 1
        val app = ConstellationManifest.App(keys.appKey(), keys.appId)
        val manifest = ConstellationManifest.build(authority.first, authority.second, devices, listOf(app), version, group)
        if (bands.all.value.any { it.glasses == serial }) {
            when (val done = runCatching { bandLink.installManifest(authority.second, manifest) }.getOrNull()) {
                null, ManifestInstall.NoService -> throw ManifestError(ManifestError.Kind.FAILED, "The band did not answer.", reason = BAND_AWAY)
                // The Meta app does not ask either: the Display connecting to the band is the proof.
                ManifestInstall.Unconfirmed -> Unit
                is ManifestInstall.Held -> if (done.version != version) {
                    throw ManifestError(ManifestError.Kind.FAILED, "The band did not take Visor's manifest (it holds version ${done.version}).")
                }
            }
        }
        val now = glasses.install(authority.second, manifest)
        if (now?.version != version) throw ManifestError(ManifestError.Kind.FAILED, "The glasses did not take Visor's manifest (they hold version ${now?.version}).")
        return SignedManifest(authority.first, authority.second, version, now.salt, group, devices.map { it.publicKey.toHexString() }.toSet(), manifest)
    }

    companion object {
        /** The [ManifestError] reason when a band set up with the glasses did not answer. */
        const val BAND_AWAY = "band_away"
        private const val BAND_PRODUCT = 1537
    }
}
