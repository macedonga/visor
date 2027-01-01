package com.macedonga.visor.shared

import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.CoroutineScope
import com.macedonga.visor.core.identity.token.LinkedAccountType
import com.macedonga.visor.core.identity.token.LinkedAccountRef
import com.macedonga.visor.connection.LinkOutcome
import com.macedonga.visor.connection.AccountLinker
import com.macedonga.visor.settings.Accounts
import com.macedonga.visor.computers.ComputerDoor
import com.macedonga.visor.kit.protocol.Scope
import com.macedonga.visor.programs.DoorState
import com.macedonga.visor.programs.NetworkClients
import com.macedonga.visor.programs.ProgramDoor
import com.macedonga.visor.programs.ProgramsModel
import com.macedonga.visor.programs.SCOPES
import com.macedonga.visor.core.link.LinkCode
import com.macedonga.visor.core.link.Peer
import com.macedonga.visor.settings.BackupOpened
import com.macedonga.visor.settings.BackupOutcome
import com.macedonga.visor.settings.BackupPlace
import com.macedonga.visor.settings.PhoneBackup
import kotlinx.serialization.json.JsonObject
import com.macedonga.visor.settings.WifiList
import com.macedonga.visor.settings.WifiNetworks
import com.macedonga.visor.settings.FlagNote
import com.macedonga.visor.settings.FlagsModel
import com.macedonga.visor.settings.FlagsView
import com.macedonga.visor.connection.RequestSource
import com.macedonga.visor.connection.RequestBook
import com.macedonga.visor.core.connection.Profiles
import com.macedonga.visor.log.FoldedLog
import com.macedonga.visor.log.linkNotes
import androidx.compose.ui.graphics.ImageBitmap
import com.macedonga.visor.core.identity.look.GlassesLook
import com.macedonga.visor.pairs.LookBook
import com.macedonga.visor.pairs.LookProblem
import com.macedonga.visor.core.settings.SettingsBook
import com.macedonga.visor.core.settings.SettingsState
import com.macedonga.visor.core.settings.loadCatalogue
import com.macedonga.visor.core.settings.loadSpecs
import kotlinx.coroutines.flow.update
import com.macedonga.visor.core.connection.Battery
import com.macedonga.visor.core.connection.DeviceInfo
import com.macedonga.visor.core.connection.DeviceState
import com.macedonga.visor.core.connection.Storage
import com.macedonga.visor.core.connection.Volume
import com.macedonga.visor.core.connection.GlassesLink
import com.macedonga.visor.core.connection.GlassesState
import com.macedonga.visor.core.connection.GlassesTarget
import com.macedonga.visor.core.identity.provision.ProvisionStep
import com.macedonga.visor.core.media.Asset
import com.macedonga.visor.core.media.Capture
import com.macedonga.visor.core.media.ImportProblem
import com.macedonga.visor.core.media.WifiAsk
import com.macedonga.visor.core.session.LinkState
import com.macedonga.visor.home.ImportView
import com.macedonga.visor.home.PictureSource
import com.macedonga.visor.media.PhoneMedia
import com.macedonga.visor.media.PhoneMirror
import com.macedonga.visor.core.media.ScreencastPhase
import com.macedonga.visor.core.media.ScreencastState
import kotlinx.coroutines.flow.MutableStateFlow
import com.macedonga.visor.login.LoginItem
import com.macedonga.visor.login.LoginModel
import com.macedonga.visor.login.LoginSpan
import com.macedonga.visor.login.LoginStep
import com.macedonga.visor.update.REPO_URL
import com.macedonga.visor.update.Release
import com.macedonga.visor.update.UpdateModel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.StateFlow
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import com.macedonga.visor.core.media.BroadcastState
import com.macedonga.visor.core.media.LiveOverlay
import com.macedonga.visor.core.media.LivePhase
import com.macedonga.visor.core.media.LiveSettings
import com.macedonga.visor.core.media.LiveStatus
import com.macedonga.visor.core.media.LiveWifi
import com.macedonga.visor.core.media.RecordingState
import com.macedonga.visor.core.media.Rung
import com.macedonga.visor.core.media.StreamHealth
import com.macedonga.visor.core.media.StreamQuality
import com.macedonga.visor.core.media.StreamStats
import com.macedonga.visor.core.media.VideoSize
import com.macedonga.visor.core.protocol.currentTimeMillis
import org.jetbrains.compose.resources.StringResource

/**
 * A phone made of nothing, for looking at the screens where there are no glasses: a simulator, a build machine.
 * [scene] picks what it holds: "setup", "nearby", "owning", "away", or the home's pair, on "home" or on the page another scene names,
 * or with an import of its media asking for this phone's "network" or to "join" the glasses' own, or on the camera "live".
 * The band scenes ("band", "bandpair", "bandstep") and "display", the home with its cards, make the pair a Display.
 * On "computers" two computers are linked, one of them connected; on "programs" two programs may use the glasses.
 * The gallery is over [library] when one is given, else over the demo's photos.
 * [DEMO] is the home for a look around: computers linked, no backups or bug reports, no update to look for.
 */
class FakePhone(val scene: String, library: CaptureLibrary? = null) : Phone {
    val demo = scene == DEMO
    private val serial = "2Q0000000000AA"
    private val here = scene !in setOf("setup", "nearby", "owning", "away")
    private val known = here || scene == "away"
    private val target = GlassesTarget(GlassesLink.Bluetooth("fake"), serial)
    private val display = scene.startsWith("band") || scene == "display" || scene == "mirror"
    private val found = listOf(
        NearbyGlasses("one", "Ray-Ban Meta 00AA", -48, 0x0102, pairing = true),
        NearbyGlasses("two", "Ray-Ban Meta 03F1", -71, 0x0102),
    )

    private val shown = when {
        here -> GlassesState(
            target = target, link = LinkState.READY,
            device = DeviceState(
                battery = Battery(82, false, "NOT_CHARGING", "NORMAL", 4.1, 31.0),
                hinge = "OPEN", storage = Storage(21_400, 32_000), volume = Volume(9, 60, "MEDIA"),
                profiles = Profiles(ancs = "DISCONNECTED", map = "CONNECTED", pbap = "CONNECTED", classic = "CONNECTED"),
                bandBattery = if (scene == "band") 64 else null, bandCharging = if (scene == "band") false else null,
                bandFit = if (scene == "band") "TIGHT" else null,
            ),
            info = DeviceInfo(build = if (display) "meta/greatwhite/greatwhite:fake" else "fake", serial = serial, model = if (display) "Meta Ray-Ban Display" else "Ray-Ban Meta (Gen 2)"),
        )
        scene == "away" -> GlassesState(target = target, link = LinkState.LOST)
        else -> GlassesState(noGlasses = true)
    }
    override val glasses = MutableStateFlow(shown)
    override val pair = MutableStateFlow(if (known) serial else null)
    override val running = MutableStateFlow(known)
    override var stoppedByUser = false
        private set
    override fun refreshDeviceState() = Unit
    override val pairs = MutableStateFlow(if (known) listOf(GlassesPair(serial, true)) else emptyList())
    override val settings: SettingsBook = FakeSettings(serial, if (display) 259 else 266)
    override val looks: LookBook = FakeLooks(if (known) serial else null)
    override val library: CaptureLibrary = library ?: FakeLibrary()
    override val band: BandModel = FakeBand(scene, glasses, serial)
    override val log = FoldedLog().apply { if (known) linkNotes(GlassesState(), glasses.value) { null }.forEach(::add) }
    override val accounts = Accounts(
        CoroutineScope(SupervisorJob()),
        object : AccountLinker {
            override suspend fun metaPresent() = true
            override suspend fun syncMeta() = LinkOutcome.LINKED
            override suspend fun linkedAccounts() = listOf(LinkedAccountRef(LinkedAccountType.INSTAGRAM, "fake", "made.up", forGlasses = true))
            override suspend fun syncLinked(type: LinkedAccountType) = LinkOutcome.NEEDS_INTERNET
        },
        asked = MutableStateFlow(null), answered = {}, log = log,
    )
    override val requests = RequestBook().apply {
        if (here) {
            finish(start("https://example.com/weather/today.json", 4), "200", failed = false, bytes = 1_840)
            finish(start("https://example.com/covers/album.jpg?sig=0f3a", 7, "320×320 webp"), "200", failed = false, bytes = 24_300)
            finish(start("example.org:443", RequestSource.TUNNEL), "timed out", failed = true)
        }
    }
    override val media: PhoneMedia? = when (scene) {
        "network" -> FakeMedia(WifiAsk.Home())
        "join" -> FakeMedia(WifiAsk.Join("Visor-3f2a", "kTm4xWq8RbNc2Hd7vJpY"))
        else -> null
    }
    override val tools: PhoneTools = FakeTools(glasses)
    override val wifiNetworks = WifiNetworks(
        CoroutineScope(SupervisorJob()),
        object : WifiList {
            override suspend fun saved() = listOf("Home", "Studio 5G")
            override suspend fun save(ssid: String, passphrase: String, open: Boolean) = 0
            override suspend fun remove(ssid: String) = 0
        },
        phoneNetwork = { "Home" },
    )
    override val flags = object : FlagsModel {
        override val view = MutableStateFlow(
            FlagsView(
                values = mapOf(
                    "hearing_on_sn.cf_enabled" to true, "hearing_on_sn.hc_device_supported" to false, "wearables_language_tutor.enabled" to false,
                    "hearing_on_sn.cf_min_lager_soc_version" to 0L, "hearing_on_sn.cf_min_lager_soc_version_string" to "-1",
                    "hearing_on_sn.cf_min_zebra_soc_version" to -1L, "audio_on_xn.xn_speech_gain" to 0.8,
                ),
                types = mapOf(
                    "hearing_on_sn.cf_enabled" to 1, "hearing_on_sn.hc_device_supported" to 1, "wearables_language_tutor.enabled" to 1,
                    "hearing_on_sn.cf_min_lager_soc_version" to 2, "hearing_on_sn.cf_min_lager_soc_version_string" to 3,
                    "hearing_on_sn.cf_min_zebra_soc_version" to 2, "hearing_on_sn.cf_min_silvertip_soc_version_string" to 3,
                    "audio_on_xn.xn_speech_gain" to 4,
                ),
                readAt = 1_766_350_000_000,
                // Visor turned focus on and gave lager its floor, where Meta had set neither.
                original = mapOf(
                    "hearing_on_sn.cf_enabled" to false, "hearing_on_sn.hc_device_supported" to false, "wearables_language_tutor.enabled" to false,
                    "hearing_on_sn.cf_min_lager_soc_version_string" to "-1", "hearing_on_sn.cf_min_zebra_soc_version" to -1L,
                    "audio_on_xn.xn_speech_gain" to 0.8,
                ),
            ),
        )
        override val notes = MutableStateFlow(
            mapOf(
                "hearing_on_sn.cf_enabled" to FlagNote("glasses", "Conversation focus.", null),
                "hearing_on_sn.hc_device_supported" to FlagNote("glasses", "Hearing correction.", null),
            ),
        )
        override fun read() = Unit
        override fun apply(changes: Map<String, Any>, unset: Set<String>) = Unit
    }
    override val bugReports: BugReports? = if (demo) null else object : BugReports {
        override val arrived = MutableSharedFlow<String>()
        override fun request() {}
    }
    // A backup saved a day ago; the files go nowhere. The demo has none to make or bring back.
    override val backup: PhoneBackup? = if (demo) null else object : PhoneBackup {
        override val last = MutableStateFlow<Long?>(1_766_300_000_000)
        override val restoring = MutableStateFlow<Pair<Int, Int>?>(null)
        override val restored = MutableStateFlow<Result<BackupOutcome>?>(null)
        override suspend fun save(to: BackupPlace, passphrase: CharArray?) = Unit
        override suspend fun read(from: BackupPlace): BackupOpened? = null
        override suspend fun decrypt(envelope: JsonObject, passphrase: CharArray) = envelope
        override fun startRestore(backup: JsonObject, encrypted: Boolean) = Unit
    }
    override val assistant = fakeAssistant(glasses)
    override val live: PhoneLive? = if (here) FakeLive(glasses, running = scene == "live" || scene == "livesettings") else null
    override val mirror: PhoneMirror? = if (here) FakeMirror() else null
    override val computers: ComputerDoor = FakeComputers(scene == "computers" || demo)
    override val programs: ProgramsModel = FakePrograms(scene == "programs")
    override val nearby = MutableStateFlow(if (scene == "nearby" || scene == "owning") found else emptyList())
    override val loggedIn = MutableStateFlow(scene != "setup")
    override val setup = MutableStateFlow(if (scene == "owning") SetupProgress(ProvisionStep.PRESS_BUTTON) else null)
    override val loginRedirect = ""

    override fun connect() {
        stoppedByUser = false
        running.value = known
        glasses.value = shown
    }

    override fun choose(serial: String) = Unit

    override fun disconnect() {
        stoppedByUser = true
        running.value = false
        glasses.update { it.copy(link = LinkState.DISCONNECTED) }
    }

    override fun forget(serial: String) = Unit
    override fun scan() = Unit
    override fun stopScan() = Unit
    override fun link(serial: String, identifier: String) = Unit
    override fun beginLogin() = ""
    override fun finishLogin(code: String) = Unit
    override fun logOut() = Unit
    override fun setUp(found: NearbyGlasses) = Unit
    override fun endSetUp() = Unit
    override fun importIdentity(json: String) = false

    // On "update", a release newer than this build and the switch to look.
    override val updates = object : UpdateModel {
        override val newer = MutableStateFlow(if (scene == "update") Release("9.9.0", REPO_URL, notes = "## New\n\n- **Updates in Visor.** Read what is new before you get it.") else null)
        override val otherPhone = "Android"
        override val enabled = MutableStateFlow(true)
        override val looks = scene == "update"
        override fun setEnabled(on: Boolean) = enabled.update { on }
    }

    /** A login step made up of one of each thing Meta's steps hold, for the page Android draws them on. */
    val loginSteps: LoginModel = object : LoginModel {
        override val step = MutableStateFlow<LoginStep?>(
            LoginStep(
                version = 1, depth = 1, busy = false, back = null, dialog = null, toast = null, toastCount = 0, toastMillis = 0,
                items = listOf(
                    LoginItem.Heading("Enter the code"),
                    LoginItem.Paragraph(listOf(LoginSpan("We sent a code to m•••@example.com. ", null), LoginSpan("Send it again", {})), error = false),
                    LoginItem.Field("", "", "", "passcode", secret = false, maxLength = 6, enabled = true, onText = {}, onSubmit = null, onFocus = {}),
                    LoginItem.Button("Continue", primary = true, enabled = true) {},
                    LoginItem.Button("Try another way", primary = false, enabled = true) {},
                ),
            ),
        )
        override fun back() = Unit
        override fun stuck() = Unit
        override fun dismissDialog() = Unit
    }

    companion object {
        const val DEMO = "demo"
    }
}

/** Computers linked to a phone made of nothing: on [linked], a desktop that is connected and a laptop that is not. */
private class FakeComputers(linked: Boolean) : ComputerDoor {
    override val computers = MutableStateFlow(
        if (linked) listOf(Peer("desk", "Studio desktop", "", os = "Windows"), Peer("laptop", "MacBook Air", "", os = "macOS")) else emptyList(),
    )
    override val connected = MutableStateFlow(if (linked) setOf("desk") else emptySet())
    override val asked = MutableStateFlow<LinkCode?>(null)
    override val waiting = MutableStateFlow(false)
    override val blocked = MutableStateFlow(false)
    override val linked = MutableSharedFlow<Peer>()
    override fun read(text: String) = LinkCode.parse(text)?.also { asked.value = it } != null
    override fun accept(code: LinkCode) {
        asked.value = null
    }
    override fun decline() {
        asked.value = null
    }
    override fun stopWaiting() = Unit
    override fun unlink(id: String) = computers.update { all -> all.filter { it.id != id } }
}

/** The door for programs of a phone made of nothing: with [open], two programs that may use the glasses. */
private class FakePrograms(open: Boolean) : ProgramsModel {
    override val clients = NetworkClients(memoryPrefs()).apply {
        if (open) {
            setLan(true)
            setOn(true)
            add("Workshop panel", setOf(Scope.STATE, Scope.CAMERA, Scope.BAND), null, emptyList())
            add("Home automation", setOf(Scope.STATE, Scope.SETTINGS), null, emptyList())
        }
    }
    override val door = MutableStateFlow(DoorState.OPEN)
    override val scopes = SCOPES - setOf(Scope.MICROPHONE, Scope.NOTIFY, Scope.RAW)
    override val local = false
    override val webhooks = false
    override fun address() = "192.168.1.24:${ProgramDoor.PORT}"
}

/** An import of two photos, stopped at what it asks the person. */
private class FakeMedia(ask: WifiAsk) : PhoneMedia {
    private val two = (1..2).map { n ->
        Capture("fake-$n", 0, listOf(Asset("preview-$n", 2, 40_000), Asset("still-$n", 2, 3_000_000)), timestampNs = n * 1_000_000_000L)
    }
    override val captures = MutableStateFlow(two)
    override val fresh = MutableStateFlow(two)
    override val previews = MutableStateFlow(two.mapNotNull { it.preview }.associate { it.id to it.id })
    // Each preview one of the demo's photos.
    override val previewPictures = object : PictureSource {
        private val photos = DemoPhotos()
        private fun photo(key: String) = if (key.endsWith("1")) "dolomites-31384846" else "eibsee-32100798"
        override fun cached(key: String, px: Int): ImageBitmap? = photos.cachedSmall(photo(key))
        override suspend fun load(key: String, px: Int): ImageBitmap? = photos.small(photo(key))
    }
    override val importing = MutableStateFlow(true)
    override val importView = MutableStateFlow(ImportView(two))
    override val problem = MutableStateFlow<ImportProblem?>(null)
    override val overBluetooth = MutableStateFlow(false)
    override fun importAllNew() = Unit
    override val wifiAsk = MutableStateFlow<WifiAsk?>(ask)
    override fun useNetwork(name: String, password: String) = Unit
    override fun useGlassesNetwork() = Unit
    override fun stopImport() = Unit
}

/** The settings of the phone made of nothing: each at its default, as a Ray-Ban Meta Gen 2 has them, and a write is kept at once. */
private class FakeSettings(serial: String, product: Int) : SettingsBook {
    override val catalogue by lazy { loadCatalogue() }
    override val specs by lazy { loadSpecs() }
    override val state = MutableStateFlow(SettingsState(readAt = 1, product = product, pair = serial))
    override fun value(key: String): String? = state.value.stored[key] ?: catalogue[key]?.default
    override fun read(full: Boolean) = Unit
    override fun write(key: String, value: String): Boolean {
        state.update { it.copy(stored = it.stored + (key to value)) }
        return true
    }
}

/** The made-up pair as Meta would have it: a black Wayfarer with clear lenses. */
private class FakeLooks(serial: String?) : LookBook {
    private val made = serial?.let { GlassesLook("wayfarer", "Wayfarer", "shiny_black", "Shiny Black", "clear", "Clear", null) }
    override val look = MutableStateFlow(made)
    override val asking = MutableStateFlow(false)
    override val problem = MutableStateFlow<LookProblem?>(null)
    override val all = MutableStateFlow(if (serial != null && made != null) mapOf(serial to made) else emptyMap())
    override fun retry() = Unit
    override fun lensChoice(serial: String): String? = null
    override fun setLens(serial: String, lens: String?) = Unit
    override val pictures = MutableStateFlow(emptyMap<String, ImageBitmap>())
    override fun wantPictures(serials: List<String>) = Unit
    override fun want(serial: String) = Unit
}

/** A Live a minute and a half in, at 1080p, as an iPhone shows it. */
internal class FakeLive(override val glasses: StateFlow<GlassesState>, running: Boolean) : PhoneLive {
    override val settings = MutableStateFlow(LiveSettings(overlays = setOf(LiveOverlay.READOUTS, LiveOverlay.HEAT)))
    override fun update(change: (LiveSettings) -> LiveSettings) = settings.update(change)
    override val wifiChoices = emptyList<LiveWifi>()
    override val status = MutableStateFlow(LiveStatus(LivePhase.RUNNING))
    override val running = MutableStateFlow(running)
    override val decodedSize = MutableStateFlow<VideoSize?>(VideoSize(1080, 1920))
    override val since = MutableStateFlow(currentTimeMillis() - 94_000)
    override val device = MutableStateFlow(glasses.value.device)
    override val health = MutableStateFlow(StreamHealth("NORMAL", 82))
    override val rung = MutableStateFlow<Rung?>(Rung(StreamQuality.FULL_HD, 4_000_000, 30))
    override val auto = MutableStateFlow(true)
    override val silent = MutableStateFlow(false)
    override val stats = MutableStateFlow(StreamStats(frames = 2_820, bytes = 46_000_000, bytesPerSecond = 492_000, fps = 30, delayMs = 84, maxGapMs = 41))
    override val recording = MutableStateFlow<RecordingState?>(null)
    override val broadcast = MutableStateFlow(BroadcastState())
    override val records = false
    override val broadcasts = false
    override val replayHeldUs = 0L
    override val caption = MutableStateFlow<LiveCaption?>(null)
    override val notice = MutableStateFlow<LiveNotice?>(null)
    override fun start() {
        since.value = currentTimeMillis()
        running.value = true
    }

    override fun stop() {
        running.value = false
    }

    override fun listen(on: Boolean) = Unit
    override fun keepsGoing() = false
    override fun say(text: StringResource, arg: String?, saved: Boolean, warning: Boolean, glassesHost: Boolean, icon: ImageVector?) {
        notice.value = LiveNotice(text, arg, saved, warning, glassesHost, icon)
    }
    override fun dismiss(notice: LiveNotice) = Unit
    override fun useGlassesHost() = Unit
    override fun toggleRecording() = Unit
    override fun saveReplay() = Unit
    override fun snapshot(grab: suspend () -> ByteArray?) = Unit
    override fun glassesPhoto() = Unit
    override fun startBroadcast() = Unit
    override fun stopBroadcast() = Unit
    override fun note(text: String) = Unit
    override fun phoneNetwork(): String? = null
    override suspend fun savedNetworks() = emptyList<String>()

    /** A made-up view out of the glasses: a street at sunset, one of the demo's photos. */
    val picture = object : LivePicture {
        private val photos = DemoPhotos()
        private var colours: IntArray? = null
        override var onShown: () -> Unit = {}

        @Composable
        override fun View(modifier: Modifier) {
            val street by produceState(photos.cachedFull(STREET)) { value = photos.full(STREET) }
            street?.let { Image(it, null, modifier, contentScale = ContentScale.Crop) } ?: Box(modifier)
        }

        override fun sample(w: Int, h: Int): IntArray? = colours?.takeIf { it.size == w * h }
            ?: photos.cachedFull(STREET)?.scaled(w, h)?.let { small -> IntArray(w * h).also { small.readPixels(it) } }?.also { colours = it }

        override suspend fun grab(): ByteArray? = null
    }

    private companion object {
        const val STREET = "street-18800456"
    }
}

/** A Display's screen made of nothing: on, with a picture of a light for the stream. */
private class FakeMirror : PhoneMirror {
    override val state = MutableStateFlow(ScreencastState(ScreencastPhase.LIVE))

    override fun start() {
        state.value = ScreencastState(ScreencastPhase.LIVE)
    }

    override fun stop() {
        state.value = ScreencastState()
    }

    @Composable
    override fun Picture(modifier: Modifier) {
        Canvas(modifier) {
            drawRect(Brush.radialGradient(listOf(Color(0xFF3A4A6B), Color.Black), center = Offset(size.width * 0.5f, size.height * 0.4f), radius = size.minDimension * 0.6f))
        }
    }
}
