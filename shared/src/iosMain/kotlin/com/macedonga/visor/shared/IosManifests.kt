@file:OptIn(ExperimentalForeignApi::class)

package com.macedonga.visor.shared

import com.macedonga.visor.band.HeldManifest
import com.macedonga.visor.band.KeptAuthority
import com.macedonga.visor.band.ManifestError
import com.macedonga.visor.band.ManifestKeys
import com.macedonga.visor.band.PairManifest
import com.macedonga.visor.band.PairManifests
import com.macedonga.visor.band.SignedManifest
import com.macedonga.visor.core.connection.GlassesConnection
import com.macedonga.visor.core.identity.KeychainItem
import com.macedonga.visor.core.identity.KeychainLocked
import com.macedonga.visor.core.identity.pkcs8OfScalar
import com.macedonga.visor.core.identity.pkcs8Scalar
import com.macedonga.visor.core.protocol.EcPrivateKey
import com.macedonga.visor.core.protocol.Ecdh
import com.macedonga.visor.core.protocol.Monitor
import com.macedonga.visor.core.protocol.P256
import com.macedonga.visor.core.protocol.ecPrivateKey
import com.macedonga.visor.core.protocol.ecScalar
import com.macedonga.visor.log.LogBook
import kotlin.io.encoding.Base64
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import platform.Foundation.NSBundle

/**
 * The keys this iPhone signs its manifests with, and each pair's manifest, in one Keychain item readable after the first
 * unlock, as Android seals its own: one app key, and for each pair the authority key, the constellation's id and the
 * manifest last installed. Keys are kept as their 32-byte scalars.
 */
internal class IosToolkitStore : ManifestKeys {
    @Serializable
    private class State(val appKey: String = "", val pairs: Map<String, Entry> = emptyMap())

    @Serializable
    private class Entry(
        val authority: String,
        val authorityPublic: String,
        val version: Long,
        val salt: String,
        val group: String,
        val devices: Set<String> = emptySet(),
        val manifest: String,
    )

    private val monitor = Monitor()
    private val item = KeychainItem(SERVICE, ACCOUNT)
    private val json = Json { ignoreUnknownKeys = true }

    // Before the first unlock this throws [KeychainLocked]: no key is made, and nothing is written, over keys unread.
    private fun read(): State =
        item.read()?.decodeToString()?.let { runCatching { json.decodeFromString<State>(it) }.getOrNull() } ?: State()

    private fun write(state: State) = item.write(json.encodeToString(State.serializer(), state).encodeToByteArray())

    override fun kept(serial: String): KeptAuthority? = read().pairs[serial]?.let {
        KeptAuthority(ecPrivateKey(it.authority.hexToByteArray()), it.authorityPublic.hexToByteArray(), it.group.hexToByteArray())
    }

    override fun newAuthority(): Pair<EcPrivateKey, ByteArray> = Ecdh.generateEphemeral().let { it.privateKey to it.publicKey64 }

    override fun appKey(): ByteArray = monitor.locked {
        val state = read()
        val scalar = state.appKey.takeIf { it.isNotEmpty() }?.hexToByteArray() ?: ecScalar(Ecdh.generateEphemeral().privateKey).also {
            write(State(it.toHexString(), state.pairs))
        }
        P256.publicKey(scalar)
    }

    override val appId: String get() = NSBundle.mainBundle.bundleIdentifier ?: "com.macedonga.visor"

    /** The manifest the pair [serial] holds, as the glasses and the band get it again; none while the Keychain is locked. */
    fun held(serial: String): HeldManifest? = try {
        read().pairs[serial]?.let {
            HeldManifest(it.authorityPublic.hexToByteArray(), it.manifest.hexToByteArray(), it.salt.hexToByteArray(), it.version)
        }
    } catch (_: KeychainLocked) {
        null
    }

    fun save(serial: String, signed: SignedManifest) = monitor.locked {
        val state = read()
        val pair = Entry(
            ecScalar(signed.authority).toHexString(), signed.authorityPublic.toHexString(), signed.version, signed.salt.toHexString(),
            signed.groupId.toHexString(), signed.devices, signed.manifest.toHexString(),
        )
        write(State(state.appKey, state.pairs + (serial to pair)))
    }

    /**
     * The state as Android's backup carries it: keys as PKCS#8 in base64, the rest by Android's names; null when none is
     * kept. Android installs and grants a manifest from here again when it next sees the pair.
     */
    fun exportState(): JsonObject? = monitor.locked {
        val state = read()
        if (state.appKey.isEmpty() && state.pairs.isEmpty()) return@locked null
        buildJsonObject {
            if (state.appKey.isNotEmpty()) {
                val scalar = state.appKey.hexToByteArray()
                put("app_key", Base64.encode(pkcs8OfScalar(scalar)))
                put("app_pub", P256.publicKey(scalar).toHexString())
            }
            put("allowed", state.pairs.isNotEmpty())
            put("pairs", buildJsonObject {
                for ((serial, e) in state.pairs) put(serial, buildJsonObject {
                    put("authority", Base64.encode(pkcs8OfScalar(e.authority.hexToByteArray())))
                    put("authority_pub", e.authorityPublic)
                    put("version", e.version)
                    put("salt", e.salt)
                    put("group", e.group)
                    put("devices", e.devices.joinToString(","))
                    put("granted", false)
                    put("format", ANDROID_FORMAT)
                    put("manifest", Base64.encode(e.manifest.hexToByteArray()))
                })
            })
        }
    }

    /** Takes the state from a backup, as [exportState] writes it; a pair Android kept no manifest for is left out. */
    fun importState(o: JsonObject) = monitor.locked {
        fun JsonObject.text(name: String) = (this[name] as? JsonPrimitive)?.content.orEmpty()
        fun key(base64: String) = pkcs8Scalar(Base64.withPadding(Base64.PaddingOption.PRESENT_OPTIONAL).decode(base64)).toHexString()
        val appKey = o.text("app_key").takeIf { it.isNotEmpty() }?.let(::key)
        val pairs = (o["pairs"] as? JsonObject).orEmpty().mapNotNull { (serial, value) ->
            val p = value as? JsonObject ?: return@mapNotNull null
            val manifest = p.text("manifest").takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            serial to Entry(
                key(p.text("authority")), p.text("authority_pub"), p.text("version").toLong(), p.text("salt"), p.text("group"),
                p.text("devices").split(',').filter { it.isNotEmpty() }.toSet(),
                Base64.withPadding(Base64.PaddingOption.PRESENT_OPTIONAL).decode(manifest).toHexString(),
            )
        }.toMap()
        val state = read()
        write(State(appKey ?: state.appKey, state.pairs + pairs))
    }

    private companion object {
        /** Android's MANIFEST_FORMAT, which the common manifest is built as. */
        const val ANDROID_FORMAT = 5
        const val SERVICE = "com.macedonga.visor.toolkit"
        const val ACCOUNT = "manifests"
    }
}

/**
 * Visor's manifest for a pair on an iPhone, as Android installs it for a band: the glasses' receipt key read first
 * when the phone has none, then [PairManifests.install], and what the glasses took kept in [store].
 */
internal class IosPairManifest(
    private val manifests: PairManifests,
    private val store: IosToolkitStore,
    private val connection: GlassesConnection,
    /** Reads the glasses' receipt key over a change of owner with the same key, when this iPhone has none. */
    private val receiptKey: suspend (identifier: String, serial: String) -> Unit,
    private val log: LogBook,
) : PairManifest {
    override suspend fun install(glasses: String, address: String, build: String) {
        receiptKey(address, glasses)
        // The manifest lists the glasses by their Bluetooth address, which svc100 gives; [address] is the peripheral's id.
        val named = connection.state.value.info?.btcAddress?.takeIf { it.isNotEmpty() }
            ?: throw ManifestError(ManifestError.Kind.FAILED, "The glasses did not say their Bluetooth address.")
        val signed = manifests.install(glasses, named, build)
        store.save(glasses, signed)
        log.add("Manifest: ${signed.version} installed on $glasses with ${signed.devices.size} devices")
    }

    override fun bandAway(error: Exception): Boolean = (error as? ManifestError)?.reason == PairManifests.BAND_AWAY
}
