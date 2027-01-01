package com.macedonga.visor.shared

import com.macedonga.visor.band.BandBook
import com.macedonga.visor.band.BandRecord
import com.macedonga.visor.core.assistant.AssistantConfigStore
import com.macedonga.visor.core.assistant.ChatGptPlan
import com.macedonga.visor.core.assistant.JSONArray
import com.macedonga.visor.core.assistant.JSONObject
import com.macedonga.visor.core.assistant.agents.AgentStore
import com.macedonga.visor.core.assistant.mcp.McpStore
import com.macedonga.visor.core.assistant.restoreBackup
import com.macedonga.visor.core.assistant.toBackup
import com.macedonga.visor.core.connection.GlassesConnection
import com.macedonga.visor.core.identity.BundleCredentials
import com.macedonga.visor.core.identity.IdentityBundle
import com.macedonga.visor.core.identity.IdentityStore
import com.macedonga.visor.programs.NetworkClients
import com.macedonga.visor.core.identity.token.WebLoginSource
import com.macedonga.visor.core.media.BroadcastCodec
import com.macedonga.visor.core.media.LiveOverlay
import com.macedonga.visor.core.media.LiveSettings
import com.macedonga.visor.core.media.StreamQuality
import com.macedonga.visor.core.protocol.currentTimeMillis
import com.macedonga.visor.core.session.LinkState
import com.macedonga.visor.core.settings.GlassesSettings
import com.macedonga.visor.core.settings.same
import com.macedonga.visor.language.LanguageInstall
import com.macedonga.visor.language.VOICE_KEY
import com.macedonga.visor.pairs.Kept
import com.macedonga.visor.settings.BackupCrypto
import com.macedonga.visor.settings.BackupOpened
import com.macedonga.visor.settings.BackupOutcome
import com.macedonga.visor.settings.BackupPlace
import com.macedonga.visor.settings.PhoneBackup
import com.macedonga.visor.settings.backupSavedAt
import com.macedonga.visor.settings.changed
import com.macedonga.visor.update.UpdateModel
import kotlin.io.encoding.Base64
import kotlin.time.ExperimentalTime
import kotlin.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/** What a backup carries besides the glasses: the assistant, the Live, the toolkit's keys, the Meta login and the programs. */
internal class BackupParts(
    val assistant: AssistantConfigStore,
    val chatGpt: ChatGptPlan,
    val mcp: McpStore,
    val agents: AgentStore,
    val live: PhoneLive,
    val toolkit: IosToolkitStore,
    val login: WebLoginSource,
    val programs: NetworkClients,
    /** The Meta login came back. */
    val onLogin: () -> Unit,
)

/**
 * The backup file Android writes, from this iPhone, with the same sections and names: the glasses' settings, the update
 * check, the assistant, the Live and the integrations and, sealed with a passphrase, their keys, the Meta login, the pairs'
 * and the toolkit's keys and the bands. The parts only Android keeps are left as they are when a file from Android comes back.
 */
@OptIn(ExperimentalTime::class)
internal class IosBackups(
    private val connection: GlassesConnection,
    private val settings: GlassesSettings,
    private val store: IdentityStore,
    private val bands: BandBook,
    private val updates: UpdateModel,
    private val languages: LanguageInstall,
    private val parts: BackupParts,
    private val kept: Kept,
    private val scope: CoroutineScope,
    private val log: (String) -> Unit,
    /** The pairs were restored: [changed] when the chosen one is another now. */
    private val onPairs: (changed: Boolean) -> Unit,
) : PhoneBackup {
    private val _last = MutableStateFlow(kept.time(LAST).takeIf { it > 0 })
    override val last: StateFlow<Long?> = _last.asStateFlow()
    private val _restoring = MutableStateFlow<Pair<Int, Int>?>(null)
    override val restoring: StateFlow<Pair<Int, Int>?> = _restoring.asStateFlow()
    private val _restored = MutableStateFlow<Result<BackupOutcome>?>(null)
    override val restored: StateFlow<Result<BackupOutcome>?> = _restored.asStateFlow()

    private fun build(includeKeys: Boolean): JsonObject {
        val state = settings.state.value
        val glasses = connection.state.value
        return buildJsonObject {
            put("visor", 1)
            put("saved", Instant.fromEpochMilliseconds(currentTimeMillis()).toString())
            put("serial", glasses.target?.serial ?: glasses.info?.serial ?: "")
            put("read", state.readAt?.let { Instant.fromEpochMilliseconds(it).toString() } ?: "")
            // Unread this run, the glasses' values are not known: their part stays out.
            if (state.readAt != null) put("glasses", buildJsonObject {
                for ((key, value) in state.stored) {
                    val info = settings.catalogue[key] ?: continue
                    if (info.writable && state.changed(key, info)) put(key, value)
                }
            })
            put("updates", updates.enabled.value)
            put("assistant", element(parts.assistant.toBackup(includeKeys)))
            put("live", live(parts.live.settings.value, includeKeys))
            put("integrations", element(parts.mcp.toBackup(includeKeys)))
            put("agents", element(parts.agents.toBackup(includeKeys)))
            if (includeKeys) put("credentials", credentials())
        }
    }

    // The Live's settings this iPhone keeps, by Android's names; the Live's Wi-Fi is Android's alone.
    private fun live(l: LiveSettings, includeKeys: Boolean) = buildJsonObject {
        put("manual", l.manual)
        put("quality", l.quality.name)
        put("bitrate", l.bitrate)
        put("frameRate", l.frameRate)
        put("overlays", buildJsonArray { l.overlays.forEach { add(JsonPrimitive(it.name)) } })
        put("pictureOnly", l.pictureOnly)
        put("replaySeconds", l.replaySeconds)
        put("listen", l.listen)
        put("rtmpUrl", l.rtmpUrl)
        put("rtmpCodec", l.rtmpCodec.name)
        if (includeKeys) put("rtmpKey", l.rtmpKey)
    }

    private fun credentials(): JsonObject = buildJsonObject {
        put("identities", buildJsonArray {
            for (bundle in store.all()) add(buildJsonObject {
                put("private_key_pem", base64.encode(bundle.privateKeyPem))
                put("glasses_address", bundle.glassesAddress)
                put("serial", bundle.serial)
                put("created_at", bundle.createdAt)
                put("provenance", bundle.provenance)
                put("state", bundle.state)
                bundle.devicePublicKey?.let { put("device_public_key", base64.encode(it)) }
            })
        })
        store.currentSerial()?.let { put("currentSerial", it) }
        parts.login.cachedToken()?.let { frla ->
            put("metaLogin", buildJsonObject {
                put("frla", frla)
                put("deviceId", metaDeviceId())
            })
        }
        val all = bands.all.value
        if (all.isNotEmpty()) put("bands", buildJsonArray {
            for (band in all) add(buildJsonObject {
                put("serial", band.serial)
                put("address", band.address)
                put("glasses", band.glasses ?: "")
                put("public_key", band.publicKey?.let { base64.encode(it) } ?: "")
                put("key", band.key?.let { base64.encode(it) } ?: "")
            })
        })
        parts.toolkit.exportState()?.let { put("toolkit", it) }
        parts.chatGpt.exportState()?.let { put("chatGptPlan", element(it)) }
        parts.programs.toBackup()?.let { put("networkClients", Json.parseToJsonElement(it)) }
    }

    override suspend fun save(to: BackupPlace, passphrase: CharArray?) {
        try {
            val payload = build(includeKeys = passphrase != null)
            val file = if (passphrase == null) payload else withContext(Dispatchers.Default) {
                BackupCrypto.encrypt(payload.toString(), (payload["saved"] as JsonPrimitive).content, passphrase)
            }
            to.write(pretty.encodeToString(JsonObject.serializer(), file).encodeToByteArray())
            val now = currentTimeMillis()
            kept.putTime(LAST, now)
            _last.value = now
            if (passphrase != null) log("Backup: saved encrypted backup with keys")
        } finally {
            passphrase?.fill('\u0000')
        }
    }

    override suspend fun read(from: BackupPlace): BackupOpened? {
        val json = Json.parseToJsonElement(from.read().decodeToString()).jsonObject
        if ("visor" !in json) return null
        return if (BackupCrypto.isEncrypted(json)) BackupOpened.Locked(json, backupSavedAt(json)) else BackupOpened.Plain(json)
    }

    override suspend fun decrypt(envelope: JsonObject, passphrase: CharArray): JsonObject = withContext(Dispatchers.Default) {
        try {
            Json.parseToJsonElement(BackupCrypto.decrypt(envelope, passphrase)).jsonObject
        } finally {
            passphrase.fill('\u0000')
        }
    }

    override fun startRestore(backup: JsonObject, encrypted: Boolean) {
        if (!_restoring.compareAndSet(null, 0 to 0)) return
        _restored.value = null
        scope.launch {
            try {
                _restored.value = Result.success(restore(backup, encrypted))
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                _restored.value = Result.failure(error)
            } finally {
                _restoring.value = null
            }
        }
    }

    /** Visor's part at once, then the glasses' part one write at a time, which needs them connected. */
    private suspend fun restore(backup: JsonObject, encrypted: Boolean): BackupOutcome {
        (backup["assistant"] as? JsonObject)?.let { parts.assistant.restoreBackup(JSONObject(it.toString()), encrypted) }
        (backup["integrations"] as? JsonArray)?.let { parts.mcp.restoreBackup(JSONArray(it.toString()), encrypted) }
        (backup["agents"] as? JsonArray)?.let { parts.agents.restoreBackup(JSONArray(it.toString())) }
        (backup["live"] as? JsonObject)?.let { restoreLive(JSONObject(it.toString()), encrypted) }
        (backup["updates"] as? JsonPrimitive)?.content?.toBooleanStrictOrNull()?.let { if (it != updates.enabled.value) updates.setEnabled(it) }
        // Only a sealed backup puts keys back; a plain file never overwrites them.
        val pairs = if (encrypted) restoreCredentials(backup["credentials"] as? JsonObject) else 0

        val glasses = backup["glasses"] as? JsonObject
        var notWritten = 0
        var voiceChecked = true
        if (glasses != null) {
            // The voice last: a phone that cannot speak it, or glasses that keep theirs, stop the restore with a reason.
            val keys = glasses.keys.filter { settings.catalogue[it]?.writable == true }.sortedBy { it == VOICE_KEY }
            for ((i, key) in keys.withIndex()) {
                _restoring.value = i to keys.size
                // Away, nothing more reaches the glasses.
                if (connection.state.value.link != LinkState.READY) {
                    notWritten += keys.size - i
                    break
                }
                val want = (glasses[key] as? JsonPrimitive)?.content ?: continue
                if (same(settings.catalogue[key]?.kind, settings.value(key), want)) continue
                if (key == VOICE_KEY) {
                    voiceChecked = languages.checkPhone(want)
                    languages.switchVoice(want)
                } else {
                    if (!settings.write(key, want)) notWritten++
                    delay(WRITE_GAP_MS)
                }
            }
            _restoring.value = keys.size to keys.size
        }
        return BackupOutcome(notWritten, voiceChecked, credentialsRestored = encrypted, identitiesRestored = pairs)
    }

    private fun restoreLive(o: JSONObject, encrypted: Boolean) = parts.live.update {
        it.copy(
            manual = o.optBoolean("manual", it.manual),
            quality = runCatching { StreamQuality.valueOf(o.getString("quality")) }.getOrDefault(it.quality),
            bitrate = o.optInt("bitrate", it.bitrate),
            frameRate = o.optInt("frameRate", it.frameRate),
            overlays = o.optJSONArray("overlays")?.let { a -> (0 until a.length()).mapNotNull { i -> runCatching { LiveOverlay.valueOf(a.getString(i)) }.getOrNull() }.toSet() } ?: it.overlays,
            pictureOnly = o.optBoolean("pictureOnly", it.pictureOnly),
            replaySeconds = o.optInt("replaySeconds", it.replaySeconds),
            listen = o.optBoolean("listen", it.listen),
            rtmpUrl = o.optString("rtmpUrl", it.rtmpUrl),
            rtmpKey = if (encrypted && o.has("rtmpKey")) o.optString("rtmpKey", it.rtmpKey) else it.rtmpKey,
            rtmpCodec = runCatching { BroadcastCodec.valueOf(o.getString("rtmpCodec")) }.getOrDefault(it.rtmpCodec),
        )
    }

    /** The pairs' keys, the Meta login, the bands, the toolkit's keys and the ChatGPT plan; how many pairs came back. */
    private fun restoreCredentials(creds: JsonObject?): Int {
        if (creds == null) return 0
        val before = runCatching { store.chosen() }.getOrNull()
        val parsed = (creds["identities"] as? JsonArray).orEmpty().mapNotNull { entry ->
            val o = entry as? JsonObject ?: return@mapNotNull null
            val serial = o.text("serial").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val address = o.text("glasses_address").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val pem = o.text("private_key_pem").takeIf { it.isNotBlank() }?.let { runCatching { base64.decode(it) }.getOrNull() } ?: return@mapNotNull null
            val bundle = IdentityBundle(
                privateKeyPem = pem,
                glassesAddress = address,
                serial = serial,
                createdAt = o.text("created_at"),
                provenance = o.text("provenance"),
                state = o.text("state"),
                devicePublicKey = o.text("device_public_key").takeIf { it.isNotBlank() }?.let { runCatching { base64.decode(it) }.getOrNull() },
            )
            // A damaged entry is skipped, not the whole restore: Visor's own settings are already back by now.
            runCatching { BundleCredentials(bundle).appPublicKey }
                .onFailure { log("Backup: skipped the key for $serial, it does not read: ${it.message}") }
                .getOrNull() ?: return@mapNotNull null
            bundle
        }
        if (parsed.isNotEmpty()) {
            parsed.forEach(store::save)
            (creds.text("currentSerial").takeIf { s -> s.isNotBlank() && parsed.any { it.serial == s } } ?: parsed.last().serial).let(store::choose)
        }
        (creds["metaLogin"] as? JsonObject)?.let { m ->
            val frla = m.text("frla")
            if (frla.isNotBlank()) {
                m.text("deviceId").takeIf { it.isNotBlank() }?.let(::keepMetaDeviceId)
                parts.login.finishToken(frla)
                parts.onLogin()
                log("Login: restored Meta login from backup")
            }
        }
        for (entry in (creds["bands"] as? JsonArray).orEmpty()) {
            val o = entry as? JsonObject ?: continue
            val serial = o.text("serial").takeIf { it.isNotBlank() } ?: continue
            val address = o.text("address").takeIf { it.isNotBlank() } ?: continue
            bands.save(
                BandRecord(
                    serial = serial,
                    address = address,
                    publicKey = o.text("public_key").takeIf { it.isNotBlank() }?.let { runCatching { base64.decode(it) }.getOrNull() },
                    glasses = o.text("glasses").takeIf { it.isNotBlank() },
                    key = o.text("key").takeIf { it.isNotBlank() }?.let { runCatching { base64.decode(it) }.getOrNull() },
                ),
            )
        }
        (creds["toolkit"] as? JsonObject)?.let { t ->
            runCatching { parts.toolkit.importState(t) }.onFailure { log("Backup: skipped the toolkit's keys, they do not read: ${it.message}") }
        }
        (creds["chatGptPlan"] as? JsonObject)?.let { parts.chatGpt.importState(JSONObject(it.toString())) }
        // One switch here is Android's two.
        (creds["networkClients"] as? JsonObject)?.let { parts.programs.restoreBackup(it.toString(), lanOnly = true) }
        if (parsed.isNotEmpty()) onPairs(before == null || before != runCatching { store.chosen() }.getOrNull())
        log("Backup: restored credentials (${parsed.size} pairs)")
        return parsed.size
    }

    private fun JsonObject.text(name: String): String = (this[name] as? JsonPrimitive)?.content.orEmpty()

    private companion object {
        const val LAST = "last"
        const val WRITE_GAP_MS = 250L
        val base64 = Base64.Default.withPadding(Base64.PaddingOption.PRESENT_OPTIONAL)

        @OptIn(ExperimentalSerializationApi::class)
        val pretty = Json {
            prettyPrint = true
            prettyPrintIndent = "  "
        }

        /** The assistant's JSON, as kotlinx's. */
        fun element(json: Any): JsonElement = Json.parseToJsonElement(json.toString())
    }
}
