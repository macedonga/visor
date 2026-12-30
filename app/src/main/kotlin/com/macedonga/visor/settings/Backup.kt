package com.macedonga.visor.settings

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import com.macedonga.visor.band.BandRecord
import com.macedonga.visor.band.Bands
import com.macedonga.visor.connection.GlassesService
import com.macedonga.visor.core.assistant.AssistantConfigStore
import com.macedonga.visor.core.assistant.ChatGptPlan
import com.macedonga.visor.core.assistant.agents.AgentStore
import com.macedonga.visor.core.assistant.mcp.McpStore
import com.macedonga.visor.core.assistant.restoreBackup
import com.macedonga.visor.core.assistant.toBackup
import com.macedonga.visor.core.connection.GlassesConnection
import com.macedonga.visor.core.connection.GlassesLink
import com.macedonga.visor.core.connection.GlassesTarget
import com.macedonga.visor.core.connection.strings
import com.macedonga.visor.core.identity.IdentityBundle
import com.macedonga.visor.core.identity.IdentityStore
import com.macedonga.visor.core.identity.readPrivateKeyPem
import com.macedonga.visor.core.media.Albums
import com.macedonga.visor.core.media.BroadcastCodec
import com.macedonga.visor.core.media.LiveOverlay
import com.macedonga.visor.core.media.LiveSettingsStore
import com.macedonga.visor.core.media.LiveWifi
import com.macedonga.visor.core.media.StreamQuality
import com.macedonga.visor.core.session.LinkState
import com.macedonga.visor.core.settings.GlassesSettings
import com.macedonga.visor.core.settings.same
import com.macedonga.visor.dat.ToolkitStore
import com.macedonga.visor.gallery.AutoImport
import com.macedonga.visor.gallery.ImportChoice
import com.macedonga.visor.kit.protocol.Scope
import com.macedonga.visor.language.LanguageInstaller
import com.macedonga.visor.language.VOICE_KEY
import com.macedonga.visor.log.EventLog
import com.macedonga.visor.login.MetaLogin
import com.macedonga.visor.notify.NotifyApps
import com.macedonga.visor.notify.NotifyChoice
import com.macedonga.visor.outside.DeveloperMode
import com.macedonga.visor.outside.HoldIntent
import com.macedonga.visor.outside.NetworkClient
import com.macedonga.visor.outside.NetworkClients
import com.macedonga.visor.pairs.Pairs
import com.macedonga.visor.phone.SpotifySearch
import com.macedonga.visor.phone.YouTubeMusicSearch
import com.macedonga.visor.update.Updates
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.Instant
import java.time.LocalDate
import java.util.Base64
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.json.JSONArray
import org.json.JSONObject

/** Every setting in one file and back. Keys and credentials stay out unless explicitly encrypted with a passphrase. */
@Singleton
class Backups @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settings: GlassesSettings,
    private val connection: GlassesConnection,
    private val assistant: AssistantConfigStore,
    private val chatGpt: ChatGptPlan,
    private val notify: NotifyChoice,
    private val apps: NotifyApps,
    private val import: ImportChoice,
    private val albums: Albums,
    private val live: LiveSettingsStore,
    private val pins: Pins,
    private val mcp: McpStore,
    private val agents: AgentStore,
    private val languages: LanguageInstaller,
    private val updates: Updates,
    private val identities: IdentityStore,
    private val metaLogin: MetaLogin,
    private val bands: Bands,
    private val toolkit: ToolkitStore,
    private val spotify: SpotifySearch,
    private val youtubeMusic: YouTubeMusicSearch,
    private val developer: DeveloperMode,
    private val networkClients: NetworkClients,
    private val pairs: Pairs,
    private val hold: HoldIntent,
    private val log: EventLog,
) {
    private val prefs = context.getSharedPreferences("backup", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val _last = MutableStateFlow(prefs.getLong(LAST, 0L).takeIf { it > 0 })

    /** When a backup was last saved, if ever. */
    val last: StateFlow<Long?> = _last.asStateFlow()

    private val _restoring = MutableStateFlow<Pair<Int, Int>?>(null)

    /** The glasses' settings written and to write while a restore runs, null when none does. */
    val restoring: StateFlow<Pair<Int, Int>?> = _restoring.asStateFlow()

    private val _restored = MutableStateFlow<Result<BackupOutcome>?>(null)

    /** How the last restore of this run ended. */
    val restored: StateFlow<Result<BackupOutcome>?> = _restored.asStateFlow()

    fun build(includeKeys: Boolean = false): JSONObject {
        val state = settings.state.value
        val glasses = JSONObject()
        for ((key, value) in state.stored) {
            val info = settings.catalogue[key] ?: continue
            if (info.writable && state.changed(key, info)) glasses.put(key, value)
        }
        val l = live.settings.value
        val assistantJson = assistant.toBackup(includeKeys)

        val liveJson = JSONObject()
            .put("manual", l.manual).put("quality", l.quality.name).put("bitrate", l.bitrate).put("frameRate", l.frameRate)
            .put("overlays", JSONArray(l.overlays.map { it.name })).put("replaySeconds", l.replaySeconds)
            .put("listen", l.listen).put("rtmpUrl", l.rtmpUrl).put("rtmpCodec", l.rtmpCodec.name)
            // The Wi-Fi password stays out unless explicitly encrypted, like the stream key.
            .put("wifi", l.wifi.name).put("glassesHost", l.glassesHost).put("wifiSsid", l.wifiSsid).put("wifiOpen", l.wifiOpen)
        if (includeKeys) {
            liveJson
                .put("rtmpKey", l.rtmpKey)
                .put("wifiPassword", l.wifiPassword)
        }

        val integrationsJson = mcp.toBackup(includeKeys)

        val root = JSONObject()
            .put("visor", 1)
            .put("saved", Instant.now().toString())
            .put("serial", connection.state.value.target?.serial ?: connection.state.value.info?.serial ?: "")
            .put("read", state.readAt?.let { Instant.ofEpochMilli(it).toString() } ?: "")
            // Unread this run, the glasses' values are not known: their part stays out.
            .putOpt("glasses", glasses.takeIf { state.readAt != null })
            .put("updates", updates.enabled.value)
            .put("assistant", assistantJson)
            .put("notifications", JSONObject().put("enabled", notify.enabled.value).put("onlyLocked", notify.onlyLocked.value).put("muted", JSONArray(apps.muted.value.sorted())))
            .put("import", import.mode.value.name)
            .put("holdIntent", JSONArray(hold.pairs.value.toList()))
            .put("albums", JSONObject().put("photos", albums.photos.value).put("videos", albums.videos.value).put("together", albums.together.value))
            .put("live", liveJson)
            .put("pins", JSONArray(pins.ids.value))
            .put("integrations", integrationsJson)
            .put("agents", agents.toBackup(includeKeys))

        if (includeKeys) root.put("credentials", buildCredentials())
        return root
    }

    private fun buildCredentials(): JSONObject {
        val b64 = Base64.getEncoder()
        val creds = JSONObject()

        val identityList = JSONArray()
        val bundles = identities.all()
        // Saved without them, it could replace an older backup that still has them.
        check(!identities.lost) { "the glasses' keys can no longer be read on this phone" }
        for (bundle in bundles) {
            identityList.put(
                JSONObject()
                    .put("private_key_pem", b64.encodeToString(bundle.privateKeyPem))
                    .put("glasses_address", bundle.glassesAddress)
                    .put("serial", bundle.serial)
                    .put("created_at", bundle.createdAt)
                    .put("provenance", bundle.provenance)
                    .put("state", bundle.state)
                    .apply { bundle.devicePublicKey?.let { put("device_public_key", b64.encodeToString(it)) } },
            )
        }
        creds.put("identities", identityList)
        identities.currentSerial()?.let { creds.put("currentSerial", it) }

        metaLogin.exportLogin()?.let { (frla, deviceId) ->
            creds.put("metaLogin", JSONObject().put("frla", frla).put("deviceId", deviceId))
        }

        val bandList = JSONArray()
        for (band in bands.all.value) {
            bandList.put(
                JSONObject()
                    .put("serial", band.serial)
                    .put("address", band.address)
                    .put("glasses", band.glasses ?: "")
                    .put("public_key", band.publicKey?.let { b64.encodeToString(it) } ?: "")
                    .put("key", band.key?.let { b64.encodeToString(it) } ?: ""),
            )
        }
        if (bandList.length() > 0) creds.put("bands", bandList)

        toolkit.exportState()?.let { creds.put("toolkit", it) }
        chatGpt.exportState()?.let { creds.put("chatGptPlan", it) }

        if (spotify.clientId.isNotEmpty() || spotify.clientSecret.isNotEmpty()) {
            creds.put("spotify", JSONObject().put("clientId", spotify.clientId).put("clientSecret", spotify.clientSecret))
        }
        if (youtubeMusic.apiKey.isNotEmpty()) {
            creds.put("youtubeMusic", JSONObject().put("apiKey", youtubeMusic.apiKey))
        }

        creds.put(
            "developer",
            JSONObject()
                .put("on", developer.on.value)
                .put("token", developer.token.value)
                .put("tokenRequired", developer.tokenRequired.value),
        )

        val clients = networkClients.all.value
        if (networkClients.on.value || networkClients.lan.value || clients.isNotEmpty()) {
            val clientList = JSONArray()
            for (c in clients) {
                clientList.put(
                    JSONObject()
                        .put("name", c.name)
                        .put("hash", c.tokenHash)
                        .put("scopes", JSONArray(c.scopes.map { it.id }))
                        .put("webhook", c.webhook ?: "")
                        .put("topics", JSONArray(c.topics)),
                )
            }
            creds.put(
                "networkClients",
                JSONObject()
                    .put("on", networkClients.on.value)
                    .put("lan", networkClients.lan.value)
                    .put("clients", clientList),
            )
        }

        return creds
    }

    suspend fun save(to: BackupPlace) {
        to.write(withContext(Dispatchers.IO) { build(includeKeys = false).toString(2).toByteArray() })
        saved()
    }

    /** Saves a full backup including keys and credentials, encrypted with [passphrase]. Clears [passphrase] before returning. */
    suspend fun saveEncrypted(to: BackupPlace, passphrase: CharArray) {
        try {
            val payload = withContext(Dispatchers.IO) { build(includeKeys = true) }
            val envelope = withContext(Dispatchers.Default) { BackupCrypto.encrypt(payload.toString(), payload.optString("saved"), passphrase) }
            // Written as org.json writes it, as before the envelope was shared with the iPhone.
            to.write(JSONObject(envelope.toString()).toString(2).toByteArray(Charsets.UTF_8))
            saved()
            log.add("Backup: saved encrypted backup with keys")
        } finally {
            passphrase.fill('\u0000')
        }
    }

    private suspend fun saved() = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        prefs.edit().putLong(LAST, now).apply()
        _last.value = now
    }

    suspend fun read(from: BackupPlace): BackupOpened? {
        val json = JSONObject(from.read().decodeToString())
        if (!json.has("visor")) return null
        val common = Json.parseToJsonElement(json.toString()).jsonObject
        return if (BackupCrypto.isEncrypted(common)) BackupOpened.Locked(common, backupSavedAt(common)) else BackupOpened.Plain(common)
    }

    /** Decrypts an encrypted backup envelope with [passphrase]. Clears [passphrase] before returning. */
    suspend fun decrypt(envelope: JsonObject, passphrase: CharArray): JsonObject = withContext(Dispatchers.Default) {
        try {
            Json.parseToJsonElement(BackupCrypto.decrypt(envelope, passphrase)).jsonObject
        } finally {
            passphrase.fill('\u0000')
        }
    }

    /** Restores [backup] in Visor's own scope, so leaving the page does not stop it; one restore at a time. */
    fun startRestore(backup: JSONObject, encrypted: Boolean = false) {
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

    /** Puts Visor's part back at once, and the glasses' part one write at a time; the glasses' part needs them connected. */
    private suspend fun restore(backup: JSONObject, encrypted: Boolean): BackupOutcome {
        backup.optJSONObject("assistant")?.let { assistant.restoreBackup(it, encrypted) }
        backup.optJSONArray("integrations")?.let { mcp.restoreBackup(it, encrypted) }
        backup.optJSONArray("agents")?.let(agents::restoreBackup)
        backup.optJSONObject("notifications")?.let { o ->
            notify.set(o.optBoolean("enabled", true))
            notify.setOnlyLocked(o.optBoolean("onlyLocked", false))
            o.optJSONArray("muted")?.let { a -> apps.restore(a.strings().toSet()) }
        }
        backup.optString("import").takeIf { it.isNotEmpty() }?.let { m -> runCatching { AutoImport.valueOf(m) }.getOrNull()?.let(import::set) }
        backup.optJSONArray("holdIntent")?.let { hold.restore(it.strings().toSet()) }
        backup.optJSONObject("albums")?.let { o ->
            o.optString("photos").takeIf { it.isNotEmpty() }?.let(albums::setPhotos)
            o.optString("videos").takeIf { it.isNotEmpty() }?.let(albums::setVideos)
            if (o.has("together")) albums.setTogether(o.optBoolean("together"))
        }
        backup.optJSONObject("live")?.let { o ->
            live.update {
                it.copy(
                    manual = o.optBoolean("manual", it.manual),
                    quality = runCatching { StreamQuality.valueOf(o.getString("quality")) }.getOrDefault(it.quality),
                    bitrate = o.optInt("bitrate", it.bitrate),
                    frameRate = o.optInt("frameRate", it.frameRate),
                    overlays = o.optJSONArray("overlays")?.let { a -> (0 until a.length()).mapNotNull { i -> runCatching { LiveOverlay.valueOf(a.getString(i)) }.getOrNull() }.toSet() } ?: it.overlays,
                    replaySeconds = o.optInt("replaySeconds", it.replaySeconds),
                    listen = o.optBoolean("listen", it.listen),
                    rtmpUrl = o.optString("rtmpUrl", it.rtmpUrl),
                    rtmpKey = if (encrypted && o.has("rtmpKey")) o.optString("rtmpKey", it.rtmpKey) else it.rtmpKey,
                    rtmpCodec = runCatching { BroadcastCodec.valueOf(o.getString("rtmpCodec")) }.getOrDefault(it.rtmpCodec),
                    // Older backups carry only the glassesHost boolean.
                    wifi = LiveWifi.entries.firstOrNull { w -> w.name == o.optString("wifi") }
                        ?: if (!o.has("glassesHost")) it.wifi else if (o.optBoolean("glassesHost")) LiveWifi.GLASSES else LiveWifi.DIRECT,
                    wifiSsid = o.optString("wifiSsid", it.wifiSsid),
                    wifiPassword = if (encrypted && o.has("wifiPassword")) o.optString("wifiPassword", it.wifiPassword) else it.wifiPassword,
                    wifiOpen = o.optBoolean("wifiOpen", it.wifiOpen),
                )
            }
        }
        backup.optJSONArray("pins")?.let { a -> pins.set(a.strings()) }
        if (backup.has("updates") && backup.optBoolean("updates") != updates.enabled.value) updates.setEnabled(backup.optBoolean("updates"))

        // Only decrypted backups may restore keys and accounts; plaintext files never overwrite credentials.
        val (identitiesRestored, activeIdentityChanged) = if (encrypted) {
            restoreCredentials(backup.optJSONObject("credentials"))
        } else {
            0 to false
        }

        val glasses = backup.optJSONObject("glasses")
        var notWritten = 0
        var voiceChecked = true
        if (glasses != null) {
            // The voice last: a phone that cannot speak it, or glasses that keep theirs, stop the restore with a reason.
            val keys = glasses.keys().asSequence().filter { settings.catalogue[it]?.writable == true }.sortedBy { it == VOICE_KEY }.toList()
            for ((i, key) in keys.withIndex()) {
                _restoring.value = i to keys.size
                // Away, nothing more reaches the glasses.
                if (connection.state.value.link != LinkState.READY) {
                    notWritten += keys.size - i
                    break
                }
                val want = glasses.getString(key)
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

        // Start or reload the glasses session after restoring identities so the new keys take effect without dropping an unchanged live link mid-write.
        if (identitiesRestored > 0) {
            val chosen = withContext(Dispatchers.IO) { runCatching { identities.chosen() }.getOrNull() }
            if (chosen != null && (!connection.running.value || connection.state.value.link != LinkState.READY || activeIdentityChanged)) {
                GlassesService.reload(context, GlassesTarget(GlassesLink.Bluetooth(chosen.glassesAddress), chosen.serial))
            }
        }

        return BackupOutcome(notWritten, voiceChecked, credentialsRestored = encrypted, identitiesRestored = identitiesRestored)
    }

    /** Restores keystore-sealed identities, logins, bands, toolkit keys and app tokens; returns (identities restored, active key changed). */
    private suspend fun restoreCredentials(creds: JSONObject?): Pair<Int, Boolean> = withContext(Dispatchers.IO) {
        if (creds == null) return@withContext 0 to false
        val b64 = Base64.getDecoder()

        val beforeSerial = connection.state.value.target?.serial ?: runCatching { identities.currentSerial() }.getOrNull()
        val beforeBundle = beforeSerial?.let { s -> runCatching { identities.load(s) }.getOrNull() }

        val parsedBundles = mutableListOf<IdentityBundle>()
        creds.optJSONArray("identities")?.let { list ->
            for (i in 0 until list.length()) {
                val o = list.optJSONObject(i) ?: continue
                val serial = o.optString("serial").takeIf { it.isNotBlank() } ?: continue
                val address = o.optString("glasses_address").takeIf { it.isNotBlank() } ?: continue
                val pemB64 = o.optString("private_key_pem").takeIf { it.isNotBlank() } ?: continue
                // A damaged entry is skipped, not the whole restore: Visor's own settings are already back by now.
                val pem = runCatching { b64.decode(pemB64).also(::readPrivateKeyPem) }
                    .onFailure { log.add("Backup: skipped the key for $serial, it does not read: ${it.message}") }
                    .getOrNull() ?: continue
                val deviceKey = o.optString("device_public_key").takeIf { it.isNotBlank() }?.let { runCatching { b64.decode(it) }.getOrNull() }
                parsedBundles += IdentityBundle(
                    privateKeyPem = pem,
                    glassesAddress = address,
                    serial = serial,
                    createdAt = o.optString("created_at"),
                    provenance = o.optString("provenance"),
                    state = o.optString("state"),
                    devicePublicKey = deviceKey,
                )
            }
        }
        val currentSerial = creds.optString("currentSerial").takeIf { it.isNotBlank() }
        if (parsedBundles.isNotEmpty()) {
            identities.importAll(parsedBundles, currentSerial)
            pairs.refresh()
        }
        val afterBundle = runCatching { identities.chosen() }.getOrNull()
        val activeChanged = parsedBundles.isNotEmpty() && (beforeBundle == null || beforeBundle != afterBundle)

        creds.optJSONObject("metaLogin")?.let { m ->
            val frla = m.optString("frla")
            if (frla.isNotBlank()) metaLogin.restoreLogin(frla, m.optString("deviceId").takeIf { it.isNotBlank() })
        }

        creds.optJSONArray("bands")?.let { list ->
            for (i in 0 until list.length()) {
                val o = list.optJSONObject(i) ?: continue
                val serial = o.optString("serial").takeIf { it.isNotBlank() } ?: continue
                val address = o.optString("address").takeIf { it.isNotBlank() } ?: continue
                bands.save(
                    BandRecord(
                        serial = serial,
                        address = address,
                        publicKey = o.optString("public_key").takeIf { it.isNotBlank() }?.let { b64.decode(it) },
                        glasses = o.optString("glasses").takeIf { it.isNotBlank() },
                        key = o.optString("key").takeIf { it.isNotBlank() }?.let { b64.decode(it) },
                    ),
                )
            }
        }

        creds.optJSONObject("toolkit")?.let { toolkit.importState(it) }
        creds.optJSONObject("chatGptPlan")?.let { chatGpt.importState(it) }

        creds.optJSONObject("spotify")?.let { s ->
            if (s.has("clientId")) spotify.clientId = s.optString("clientId")
            if (s.has("clientSecret")) spotify.clientSecret = s.optString("clientSecret")
        }
        creds.optJSONObject("youtubeMusic")?.let { y ->
            if (y.has("apiKey")) youtubeMusic.apiKey = y.optString("apiKey")
        }

        creds.optJSONObject("developer")?.let { d ->
            val token = d.optString("token")
            if (token.isNotBlank()) developer.restoreToken(token)
            if (d.has("tokenRequired")) developer.requireToken(d.optBoolean("tokenRequired"))
            if (d.has("on")) developer.set(d.optBoolean("on"))
        }

        creds.optJSONObject("networkClients")?.let { n ->
            val clients = mutableListOf<NetworkClient>()
            n.optJSONArray("clients")?.let { list ->
                for (i in 0 until list.length()) {
                    val c = list.optJSONObject(i) ?: continue
                    val name = c.optString("name").takeIf { it.isNotBlank() } ?: continue
                    val hash = c.optString("hash").takeIf { it.isNotBlank() } ?: continue
                    val scopes = c.optJSONArray("scopes")?.strings()?.mapTo(LinkedHashSet(), ::Scope).orEmpty()
                    val topics = c.optJSONArray("topics")?.strings().orEmpty()
                    clients += NetworkClient(name, scopes, hash, c.optString("webhook").ifEmpty { null }, topics)
                }
            }
            networkClients.restore(n.optBoolean("on"), n.optBoolean("lan"), clients)
        }

        log.add("Backup: restored credentials (${parsedBundles.size} pairs)")
        parsedBundles.size to activeChanged
    }

    private companion object {
        const val LAST = "last"
        const val WRITE_GAP_MS = 250L
    }
}

/** The shared Backup page's model, over Android's [Backups]. */
@HiltViewModel
class BackupModel @Inject constructor(private val backups: Backups) : ViewModel(), PhoneBackup {
    override val last: StateFlow<Long?> get() = backups.last
    override val restoring: StateFlow<Pair<Int, Int>?> get() = backups.restoring
    override val restored: StateFlow<Result<BackupOutcome>?> get() = backups.restored

    override suspend fun save(to: BackupPlace, passphrase: CharArray?) = if (passphrase != null) backups.saveEncrypted(to, passphrase) else backups.save(to)

    override suspend fun read(from: BackupPlace): BackupOpened? = backups.read(from)

    override suspend fun decrypt(envelope: JsonObject, passphrase: CharArray): JsonObject = backups.decrypt(envelope, passphrase)

    override fun startRestore(backup: JsonObject, encrypted: Boolean) = backups.startRestore(JSONObject(backup.toString()), encrypted)
}

/** Save every setting to a file, or put a saved file back. */
@Composable
fun BackupScreen(
    onboarding: Boolean = false,
    onContinue: () -> Unit = {},
    model: BackupModel = hiltViewModel(),
) = BackupPage(model, today = { LocalDate.now().toString() }, dateWords = ::dateWords, onboarding = onboarding, onContinue = onContinue)
