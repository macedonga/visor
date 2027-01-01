@file:OptIn(ExperimentalForeignApi::class, KitInternal::class)

package com.macedonga.visor.shared

import com.macedonga.visor.core.assistant.LiveAiPhase
import com.macedonga.visor.core.identity.token.CodeRefused
import com.macedonga.visor.core.identity.token.TokenError
import com.macedonga.visor.setup.LoginState
import kotlin.uuid.Uuid
import com.macedonga.visor.band.BandLink
import com.macedonga.visor.display.GesturesModel
import com.macedonga.visor.band.BandPair
import com.macedonga.visor.band.BandPeers
import com.macedonga.visor.band.DeviceLease
import com.macedonga.visor.band.GlassesManifest
import com.macedonga.visor.band.ManifestError
import com.macedonga.visor.band.PairManifests
import com.macedonga.visor.core.assistant.muse.MetaAiLogin
import com.macedonga.visor.core.identity.devicePublicKey
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import com.macedonga.visor.core.protocol.Band
import com.macedonga.visor.core.protocol.ServiceId
import kotlin.experimental.ExperimentalNativeApi
import com.macedonga.visor.update.NoUpdates
import com.macedonga.visor.update.UpdateModel
import com.macedonga.visor.connection.AccountLinks
import com.macedonga.visor.settings.Accounts
import com.macedonga.visor.settings.WifiNetworks
import com.macedonga.visor.settings.asList
import com.macedonga.visor.core.connection.GlassesWifi
import com.macedonga.visor.connection.RequestBook
import com.macedonga.visor.log.FoldedLog
import com.macedonga.visor.log.feed
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import com.macedonga.visor.pairs.Kept
import com.macedonga.visor.pairs.LENS_WORDS
import com.macedonga.visor.pairs.LookBook
import com.macedonga.visor.pairs.MetaLooks
import com.macedonga.visor.ui.getString
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.Image
import com.macedonga.visor.core.media.DiskFile
import com.macedonga.visor.core.media.GlassesConfig
import com.macedonga.visor.core.media.lanAddress
import com.macedonga.visor.settings.ConfigFlags
import com.macedonga.visor.settings.PhoneBackup
import com.macedonga.visor.settings.FlagsModel
import platform.Contacts.CNContactStoreDidChangeNotification
import platform.Foundation.NSBundle
import platform.Foundation.NSData
import platform.Foundation.NSString
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.stringWithContentsOfFile
import platform.Foundation.NSLocale
import platform.Foundation.NSURL
import platform.Foundation.countryCode
import platform.Foundation.currentLocale
import platform.Foundation.dataWithContentsOfURL
import platform.Foundation.languageCode
import com.macedonga.visor.core.settings.ContactSync
import com.macedonga.visor.core.settings.GlassesSettings
import com.macedonga.visor.core.settings.RlDriveResponder
import com.macedonga.visor.core.settings.SVC_RLDRIVE
import com.macedonga.visor.core.settings.SettingsBook
import com.macedonga.visor.features.Interruptions
import com.macedonga.visor.features.bringFocusBack
import com.macedonga.visor.home.SeenKept
import com.macedonga.visor.home.SeenMemory
import com.macedonga.visor.computers.ComputerDoor
import com.macedonga.visor.computers.GlassesAnswers
import com.macedonga.visor.computers.PairShelf
import com.macedonga.visor.computers.LiveAnswers
import com.macedonga.visor.computers.SettingsAnswers
import com.macedonga.visor.computers.ToolOffers
import com.macedonga.visor.core.assistant.UserDefaultsPrefs
import com.macedonga.visor.core.connection.isDisplayBuild
import com.macedonga.visor.kit.protocol.KitInternal
import com.macedonga.visor.programs.BandAnswers
import com.macedonga.visor.programs.Conversations
import com.macedonga.visor.programs.GlassesMotion
import com.macedonga.visor.programs.NetworkClients
import com.macedonga.visor.programs.PhoneAnswers
import com.macedonga.visor.programs.ProgramVoices
import com.macedonga.visor.programs.ProgramsModel
import com.macedonga.visor.core.connection.Shutter
import com.macedonga.visor.pairs.KnownPair
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import platform.Foundation.NSUserDefaults
import com.macedonga.visor.core.assistant.File
import com.macedonga.visor.core.assistant.Hearing
import com.macedonga.visor.core.assistant.SVC_ASSISTANT
import com.macedonga.visor.core.assistant.SVC_GLASSES_PHOTO
import com.macedonga.visor.core.assistant.SVC_HEARING
import com.macedonga.visor.core.assistant.SVC_TAR
import com.macedonga.visor.core.assistant.SVC_VOICE_NOTES
import com.macedonga.visor.core.assistant.Timers
import com.macedonga.visor.core.connection.GlassesConnection
import com.macedonga.visor.core.connection.GlassesLink
import com.macedonga.visor.core.connection.GlassesState
import com.macedonga.visor.core.connection.RealSessionHostFactory
import com.macedonga.visor.core.connection.TransportFactory
import com.macedonga.visor.core.identity.BundleState
import com.macedonga.visor.core.identity.IdentityBundle
import com.macedonga.visor.core.identity.IdentityStore
import com.macedonga.visor.core.identity.nowIso
import com.macedonga.visor.core.identity.parseBundles
import com.macedonga.visor.core.identity.provision.WrongOwnerError
import com.macedonga.visor.core.identity.provision.provision
import com.macedonga.visor.core.identity.token.metaAiToken
import com.macedonga.visor.core.identity.token.META_REDIRECT_URI
import com.macedonga.visor.core.identity.token.WebLoginSource
import com.macedonga.visor.core.media.AirshipReceiver
import com.macedonga.visor.core.media.CaptureLibrary as ImportLibrary
import com.macedonga.visor.core.media.IosLiveStream
import com.macedonga.visor.core.media.LivePhase
import com.macedonga.visor.core.media.LiveOutputs
import com.macedonga.visor.core.media.OpenSocket
import com.macedonga.visor.core.media.RecordingLength
import com.macedonga.visor.core.media.Screencast
import com.macedonga.visor.media.PhoneMirror
import com.macedonga.visor.core.media.StreamReceiver
import com.macedonga.visor.core.transport.LinkMeter
import com.macedonga.visor.media.PhoneMedia
import com.macedonga.visor.core.protocol.BtcProfiles
import com.macedonga.visor.core.protocol.PeerBuildInfo
import com.macedonga.visor.core.protocol.PhoneOs
import com.macedonga.visor.core.protocol.SVC_AIRSHIP
import com.macedonga.visor.core.protocol.SVC_MEDIA_STREAMING_CONTROL
import com.macedonga.visor.core.session.DataXConnection
import com.macedonga.visor.core.session.DataXMessage
import com.macedonga.visor.core.session.LinkState
import com.macedonga.visor.core.session.Responder
import com.macedonga.visor.core.session.ServiceData
import com.macedonga.visor.core.media.LiveStream
import com.macedonga.visor.language.PackCarrier
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.toKString
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.CoreBluetooth.CBManagerStatePoweredOn
import platform.UIKit.UIApplicationDidBecomeActiveNotification
import platform.UIKit.UIApplicationProtectedDataDidBecomeAvailable
import platform.UIKit.UIDevice
import platform.posix.uname
import platform.posix.utsname

/** Visor on an iPhone: the store, the connection and the Bluetooth link, as the screens ask for them. */
class IosPhone(appVersion: String) : Phone {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val store = IdentityStore()
    private val login = WebLoginSource()
    private var setupJob: Job? = null
    private var scanJob: Job? = null
    private val drive = RlDriveResponder()
    // The glasses' timers and alarms, kept here as Android keeps them.
    private val timers = Timers(File(appFiles() + "/timers.json"))
    private val hearing: Hearing by lazy { Hearing(connection) }
    override val log = FoldedLog(DiskLog(appFiles() + "/events.log")).apply { add("Visor $appVersion started") }
    override val requests = RequestBook()
    private val linkAsk = LinkAsk(log::add)
    private val start = IphoneStart(log::add)

    private val airship = AirshipReceiver(ImportLibrary.spool())
    private val stream = StreamReceiver()
    private val meter = LinkMeter()

    // One kind of session for both links: over Wi-Fi the glasses reach the same services.
    private val hosts = RealSessionHostFactory(
        transports = TransportFactory { link ->
            when (link) {
                is GlassesLink.Bluetooth -> HeldLeTransport(link.address)
                is GlassesLink.Wifi -> TcpTransport(link.host, link.port, link.sockets as? OpenSocket, meter)
            }
        },
        responders = mapOf(PeerBuildInfo.SERVICE to PeerInfo(appVersion), SVC_RLDRIVE to drive, SVC_AIRSHIP to airship, SVC_MEDIA_STREAMING_CONTROL to stream, SVC_HEARING to Later { hearing }, ServiceId.CONN_DEVICE_LEASE.value to Later { lease }) +
            iphoneServices(scope, requests, linkAsk, log::add) +
            mapOf(SVC_ASSISTANT to Later { heyMeta.assistant }, SVC_GLASSES_PHOTO to Later { heyMeta.photos }, SVC_VOICE_NOTES to Later { heyMeta.assistant.voiceNotes }, SVC_TAR to timers),
    )
    private val connection = GlassesConnection(store, hosts)
    private val glassesSettings = GlassesSettings(connection, drive)
    private val contacts = IosContacts()
    private val contactSync = ContactSync(connection, glassesSettings, log::add) { contacts.book() }
    override val settings: SettingsBook = glassesSettings
    private val imports = ImportLibrary()
    private val gallery = IosLibrary(scope, imports::folder)
    override val library: CaptureLibrary = gallery
    // Packs cross on the Live's Wi-Fi to the glasses, made further down.
    private val glassesTools = GlassesTools(
        connection, settings, login, hearing, ::DefaultsKept, appFiles(), TextFile(appFiles() + "/captions_transcripts.json"), scope,
        carrier = LiveCarrier({ liveStream }, airship), log = log::add,
    )
    override val tools: PhoneTools =
        object : PhoneTools by glassesTools {
            // The lessons take the band over this iPhone's own link to it.
            override val gestures: GesturesModel by lazy { LinkedGestures(bandLink, bands, connection.pair, scope) }
        }
    private val importer = IosMedia(connection, store, hosts, airship, imports, gallery, scope)
    override val media: PhoneMedia get() = importer
    private val liveOutputs = LiveOutputs(gallery)
    private val liveStream = IosLiveStream(connection, stream, store, hosts, meter, liveOutputs, importer.ladder)
    // Read from the glasses' bug report and written back on airship, as on Android; the Display's mirror needs its switch on.
    private val config = GlassesConfig(DiskFile(appFiles() + "/mobileconfig"), connection, airship, importer.engine)
    override val flags: FlagsModel = ConfigFlags(config, scope) {
        NSBundle.mainBundle.pathForResource("mobileconfig_notes", "json")?.let { NSString.stringWithContentsOfFile(it, NSUTF8StringEncoding, null) }
    }
    override val recordingLength = RecordingLength(config, connection.pair, scope)
    override val mirror: PhoneMirror = IosMirror(Screencast(connection, config, liveStream), log::add, scope)
    // The tools linked computers and programs offer the assistant, and the questions programs answer.
    private val offers = ToolOffers { it }
    private val voices = ProgramVoices { it }
    private val heyMeta: IosAssistant =
        IosAssistant(connection, glassesSettings, hearing, airship, liveStream, config, start, appVersion, scope, MetaAiLogin({ login.hasCachedLogin }) { login.metaAiToken() }, voices, offers) { door.note() }
    override val assistant: PhoneAssistant = heyMeta
    override val live: PhoneLive = IosLive(liveStream, liveOutputs, connection, importer.importing, heyMeta.assistant, scope)

    override val glasses: StateFlow<GlassesState> = connection.state
    override val pair: StateFlow<String?> = connection.pair
    override val running: StateFlow<Boolean> = connection.running
    override var stoppedByUser = false
        private set
    override fun refreshDeviceState() = connection.refreshDeviceState()

    // In the app's defaults, one entry for each pair.
    override val seenKept = object : SeenKept {
        private val defaults = NSUserDefaults.standardUserDefaults
        override fun all(): Map<String, String> = defaults.dictionaryRepresentation().mapNotNull { (key, value) ->
            (key as? String)?.takeIf { it.startsWith(SEEN) }?.let { k -> (value as? String)?.let { k.removePrefix(SEEN) to it } }
        }.toMap()

        override fun put(serial: String, text: String) = defaults.setObject(text, SEEN + serial)
    }
    override val pairs = MutableStateFlow(stored())

    // One memory of the pairs for the home and for a computer, on the main thread as the home's own was.
    override val seenMemory: SeenMemory by lazy {
        SeenMemory(CoroutineScope(SupervisorJob() + Dispatchers.Main), connection.state, connection.pair, seenKept, glassesSettings)
    }

    private val networkClients = NetworkClients(UserDefaultsPrefs("programs"))
    private val host: IosPrograms by lazy {
        val glasses = GlassesAnswers(
            connection, Shutter(connection), importer.engine, liveStream, seenMemory,
            object : PairShelf {
                override val all = pairs.map { all -> all.map { KnownPair(it.serial, "") } }.stateIn(scope, SharingStarted.Eagerly, emptyList())
                override suspend fun read() = Unit
                override fun connect(serial: String) = choose(serial)
            },
            looks, bands, { gallery.kept.value[it] }, ::connect,
        )
        val answers = PhoneAnswers(
            connection, liveStream, seenMemory, glasses, LiveAnswers(liveStream, { live.settings.value }, log::add), SettingsAnswers(connection, glassesSettings),
            // The gestures of a band the Display keeps come only through a toolkit session, which this iPhone has not.
            BandAnswers(connection, bandLink, bands, forwarded = null),
            glassesTools.teleprompter, GlassesMotion(connection, log), Conversations(heyMeta.diary, heyMeta.assistant), voices, offers,
        )
        IosPrograms(
            answers, { isDisplayBuild(connection.state.value.info?.build) }, networkClients,
            { lanAddress()?.takeUnless(importer.ladder::onGlasses) }, log, appVersion, scope,
        )
    }
    override val programs: ProgramsModel get() = host
    private val door: IosComputers by lazy {
        IosComputers(
            connection, glassesSettings, host.dispatcher, liveStream, offers, ComputerLibrary(gallery, imports, importer.engine),
            seenMemory, importer.importing, pairs.map { it.isNotEmpty() }, log, appVersion, scope,
        )
    }
    override val computers: ComputerDoor get() = door
    override val nearby = MutableStateFlow(emptyList<NearbyGlasses>())
    override val loggedIn = MutableStateFlow(login.hasCachedLogin)
    override val setup = MutableStateFlow<SetupProgress?>(null)
    override val wifiNetworks = WifiNetworks(scope, GlassesWifi(connection).asList(), phoneNetwork = { null })
    override val accounts = Accounts(scope, AccountLinks(connection, login, ::metaDeviceId, log), asked = linkAsk.asked, answered = linkAsk::answered, log = log)
    private val bands = IosBands()
    private val peers = BandPeers(connection)
    private val lease = DeviceLease(bands, log)
    private val toolkit = IosToolkitStore()
    private val glassesManifest = GlassesManifest(connection, held = toolkit::held, log = log)
    private val bandLink = BandLink(
        connection, bands, store, peers,
        transport = { identifier -> LeTransport(identifier, psm = Band.PSM, ancs = false) },
        hear = { millis -> bandNearby(millis, first = true) },
        manifestOf = toolkit::held,
        sharedBefore = NSUserDefaults.standardUserDefaults.boolForKey(BAND_SHARED),
        keepShared = { NSUserDefaults.standardUserDefaults.setBool(it, BAND_SHARED) },
        relayedBefore = NSUserDefaults.standardUserDefaults.stringArrayForKey(BAND_RELAYED).orEmpty().mapNotNull { it as? String }.toSet(),
        keepRelayed = { NSUserDefaults.standardUserDefaults.setObject(it.toList(), BAND_RELAYED) },
        log = log,
    )
    private val bandSetup = IosBandSetup(connection, store, bands, bandLink, login, log)
    private val pairManifest = IosPairManifest(PairManifests(store, bands, bandLink, glassesManifest, toolkit), toolkit, connection, ::receiptKey, log)
    override val band: BandModel =
        LinkedBand(connection, bandLink, BandPair(connection, bands, bandLink, peers, bandSetup, pairManifest, lease, log), bandSetup, peers, bands)
    override val looks: LookBook = MetaLooks(
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
        kept = DefaultsKept("look."),
        pair = connection.pair,
        state = connection.state,
        login = login,
        loginChanges = loggedIn,
        log = log::add,
        locale = { NSLocale.currentLocale.let { l -> l.countryCode?.let { "${l.languageCode}_$it" } ?: "en_US" } },
        lensName = { code -> LENS_WORDS[code]?.let { runBlocking { getString(it) } } },
        download = ::picture,
    )
    override val loginRedirect: String get() = META_REDIRECT_URI
    // The App Store keeps its build up to date; the sideloaded one looks on GitHub.
    @OptIn(ExperimentalNativeApi::class)
    override val updates: UpdateModel = if (appStoreBuild) NoUpdates else IphoneUpdates(appVersion, looks = !Platform.isDebugBinary, scope)
    override val bugReports: BugReports = IosBugReports(importer.engine, importer.shelf)
    private val backupParts = BackupParts(heyMeta.store, heyMeta.chatGpt, heyMeta.hub.store, heyMeta.agents.store, live, toolkit, login, networkClients) { loggedIn.value = login.hasCachedLogin }
    override val backup: PhoneBackup = IosBackups(connection, glassesSettings, store, bands, updates, glassesTools.languages, backupParts, DefaultsKept("backup."), scope, log::add) { changed ->
        pairs.value = stored()
        // A restored pair this iPhone has met reconnects with its key; one from another phone waits to be linked.
        val chosen = store.chosen()
        if (chosen != null && isIdentifier(chosen.glassesAddress) && (changed || !connection.running.value || connection.state.value.link != LinkState.READY)) choose(chosen.serial)
    }

    init {
        scope.keepInBackground(connection, log)
        door.start()
        host.start()
        heyMeta.assistant.takeTimersFrom(timers)
        bringFocusBack(scope, connection.state, hearing, Interruptions(scope, heyMeta.assistant, calls()), start = glassesTools.hearing::startFocus, log = log::add)
        scope.feed(log, connection, quiet = emptySet(), notes = listOf("Settings: " to glassesSettings.notes, "Media: " to importer.notes, "Live: " to liveStream.notes, "Timers: " to timers.notes) + heyMeta.notes)
        // Each session: the glasses read this iPhone's notifications themselves, over ANCS.
        scope.launch {
            connection.state.map { it.link }.distinctUntilChanged().collect { link ->
                if (link == LinkState.READY) connection.submit { mux ->
                    mux.sendOnService(BtcProfiles.SERVICE, BtcProfiles.ANCS_ENABLE_REQUEST, ByteArray(0))
                }
            }
        }
        scope.launch {
            Bluetooth.ancs.filterNotNull().distinctUntilChanged().collect { shared ->
                log.add(if (shared) "iOS shares this iPhone's notifications with the glasses" else "iOS keeps this iPhone's notifications from the glasses: Share System Notifications is off")
            }
        }
        contactSync.start(scope)
        NSNotificationCenter.defaultCenter.addObserverForName(CNContactStoreDidChangeNotification, null, NSOperationQueue.mainQueue) { _ -> contactSync.changed() }
        // iOS does not say when the person allows contacts, but Visor turns active again after its question.
        NSNotificationCenter.defaultCenter.addObserverForName(UIApplicationDidBecomeActiveNotification, null, NSOperationQueue.mainQueue) { _ ->
            if (contactSync.refused && contacts.allowed) contactSync.changed()
        }
        // A stop from the import's questions also stops a Live that is still finding its network.
        importer.onStop = { if (liveStream.status.value.phase != LivePhase.IDLE && !liveStream.running.value) liveStream.stop() }
        // As on Android, nothing that needs Wi-Fi to the glasses starts while the Live or the mirror holds it.
        importer.ladder.busy = { if (liveStream.usingWifi) "Wi-Fi to the glasses is in use by the Live or the mirror" else null }
        importer.byItself.busy = { liveStream.usingWifi || heyMeta.assistant.liveAiPhase.value != LiveAiPhase.OFF }
        if (pairs.value.any { it.linked }) connect()
        // iOS can start Visor for the glasses after a restart, before the first unlock: the Keychain reads as empty till then.
        NSNotificationCenter.defaultCenter.addObserverForName(UIApplicationProtectedDataDidBecomeAvailable, null, NSOperationQueue.mainQueue) { _ ->
            keychainOpened()
        }
    }

    private fun keychainOpened() {
        val linkedBefore = pairs.value.any { it.linked }
        pairs.value = stored()
        bands.reread()
        loggedIn.value = login.hasCachedLogin
        // Pairs that read as none until now: the link starts as it would have at launch.
        if (linkedBefore || pairs.value.none { it.linked }) return
        log.add("App: the iPhone is unlocked, and Visor has read its pairs")
        if (!connection.running.value && !stoppedByUser) {
            Bluetooth.start()
            connect()
        }
    }

    override fun connect() {
        stoppedByUser = false
        // As Android's service: with Bluetooth refused there is no link to hold.
        if (bluetoothRefused()) return
        // One session: asked while one runs (a setup's end asks twice), it tries again at once, as Android's service
        // does. A second start would run a session beside the first.
        scope.launch {
            var running = false
            connection.restart(scope, null) { running = connection.running.value; running }
            if (running) connection.retryNow()
        }
    }

    /** The person is setting up calls and texts: the glasses connect PBAP and MAP to this iPhone. */
    fun connectCallsAndTexts() {
        scope.launch { start.connectCallsAndTexts() }
    }

    override fun choose(serial: String) {
        // A new session would end the Live's or an import's on Wi-Fi.
        if (liveStream.usingWifi || importer.importing.value) return
        stoppedByUser = false
        scope.launch {
            connection.stop()
            store.choose(serial)
            connection.start(scope)
        }
    }

    override fun disconnect() {
        stoppedByUser = true
        heyMeta.assistant.stopErrands()
        scope.launch { connection.stop() }
    }

    override fun forget(serial: String) {
        NSUserDefaults.standardUserDefaults.removeObjectForKey(SEEN + serial)
        importer.forget(serial)
        scope.launch {
            connection.stop()
            store.remove(serial)
            pairs.value = stored()
        }
    }

    override fun scan() {
        nearby.value = emptyList()
        scanJob?.cancel()
        scanJob = scope.launch {
            withContext(Dispatchers.Main) { Bluetooth.start() }
            // Each time Bluetooth is on: at once, once the person has answered iOS's question, or when it comes back on.
            // A phone with Bluetooth off or refused hears nothing; the list stays empty.
            Bluetooth.state.collect { state ->
                if (state == CBManagerStatePoweredOn) runCatching {
                    Bluetooth.scan { found -> nearby.update { list -> if (list.any { it.identifier == found.identifier }) list.map { if (it.identifier == found.identifier) found else it } else list + found } }
                }
            }
        }
    }

    override fun stopScan() {
        scanJob?.cancel()
        scanJob = null
        scope.launch { Bluetooth.stopScan() }
    }

    override fun link(serial: String, identifier: String) {
        store.update(serial) { it.copy(glassesAddress = identifier) }
        store.choose(serial)
        pairs.value = stored()
        stoppedByUser = false
        if (bluetoothRefused()) return
        // The pair now has this iPhone's id for its glasses: a session that runs starts again on it.
        scope.launch { connection.restart(scope, null) }
    }

    override val loginEnd = MutableStateFlow<LoginState?>(null)

    override fun beginLogin(): String {
        loginEnd.value = null
        return login.begin().url
    }

    override fun finishLogin(code: String) {
        loginEnd.value = LoginState.WORKING
        scope.launch {
            // As Android's login says it in the event log.
            log.add("Login: Meta handed a code; exchanging it")
            val refusal = runCatching { withContext(Dispatchers.IO) { login.finishCode(code) } }.exceptionOrNull()
            log.add(if (refusal == null) "Login: logged in to Meta" else "Login failed: ${refusal.message}")
            // Meta's page still knows the account it refused, and would send it back without asking who logs in.
            if (refusal is TokenError && !refusal.unreachable) forgetMetaPage()
            loggedIn.value = login.hasCachedLogin
            loginEnd.value = when (refusal) {
                null -> null
                is CodeRefused -> LoginState.REFUSED
                else -> LoginState.FAILED
            }
        }
    }

    override fun logOut() {
        loginEnd.value = null
        login.logOut()
        loggedIn.value = false
    }

    override fun setUp(found: NearbyGlasses) {
        setupJob?.cancel()
        setup.value = SetupProgress()
        scanJob?.cancel()
        scanJob = null
        setupJob = scope.launch {
            Bluetooth.stopScan()
            connection.stop()
            try {
                val result = provision(
                    transport = LeTransport(found.identifier, openMs = LeTransport.PAIRING_MS),
                    source = login,
                    existingKeyPem = store.ownerKeyPem(),
                    onStep = { step -> setup.value = SetupProgress(step) },
                )
                store.save(
                    IdentityBundle(
                        privateKeyPem = result.keyPem,
                        glassesAddress = found.identifier,
                        serial = result.serial,
                        createdAt = nowIso(),
                        provenance = "change-owner",
                        state = BundleState.VERIFIED,
                        devicePublicKey = result.deviceEcPublicKey ?: devicePublicKey(result.deviceCert),
                    ),
                )
                store.choose(result.serial)
                setup.update { SetupProgress(it?.step, done = result.serial) }
                pairs.value = stored()
                connect()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                log.add("Setup failed at ${setup.value?.step}: ${error.message}")
                setup.update { SetupProgress(it?.step, error.message ?: "", wrongOwner = error is WrongOwnerError, bond = bondProblem(error)) }
            }
        }
    }

    /** Reads the glasses' receipt key when this iPhone has none, as Android does: a change of owner with the same key. */
    private suspend fun receiptKey(identifier: String, serial: String) {
        if (store.load(serial)?.devicePublicKey != null) return
        log.add("Manifest: reading the glasses' key with a change of owner")
        connection.stop()
        val key = try {
            withTimeoutOrNull(PROVISION_MS) {
                provision(LeTransport(identifier, openMs = LeTransport.PAIRING_MS), login, store.ownerKeyPem())
            }?.let { it.deviceEcPublicKey ?: devicePublicKey(it.deviceCert) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            log.add("Manifest: the change of owner failed: ${error.message}")
            null
        }
        if (key != null) store.update(serial) { it.copy(devicePublicKey = key) }
        connect()
        if (key == null) throw ManifestError(ManifestError.Kind.FAILED, "Visor could not read the glasses' key from Meta.")
        withTimeoutOrNull(PROVISION_MS) { connection.state.first { it.link == LinkState.READY } }
            ?: throw ManifestError(ManifestError.Kind.FAILED, "The glasses did not come back after their key was read.")
    }

    override fun endSetUp() {
        setupJob?.cancel()
        setupJob = null
        setup.value = null
    }

    override fun importIdentity(json: String): Boolean {
        val bundles = runCatching { parseBundles(json) }.getOrDefault(emptyList())
        bundles.forEach(store::save)
        bundles.lastOrNull()?.let { store.choose(it.serial) }
        pairs.value = stored()
        return bundles.isNotEmpty()
    }

    private fun stored() = store.all().map { GlassesPair(it.serial, isIdentifier(it.glassesAddress)) }

    // A peripheral id from this iPhone, not an address from another phone.
    private fun isIdentifier(address: String) = address.length == 36 && address.count { it == '-' } == 4
}

/** svc100: the Display's apps ask who the phone is; an iPhone, platform 1. */
private class PeerInfo(appVersion: String) : Responder {

    private val body = PeerBuildInfo.appInfo(
        PhoneOs.IOS,
        appVersion,
        UIDevice.currentDevice.systemVersion,
        "Apple",
        UIDevice.currentDevice.identifierForVendor?.UUIDString.orEmpty(),
        machineModel(),
    )

    override suspend fun respond(message: DataXMessage, connection: DataXConnection) {
        val info = message.info
        if (info.serviceId != PeerBuildInfo.SERVICE || info.messageType != PeerBuildInfo.GET_INFO) return
        if ((info.channelId and 0x8000) == 0 || info.flags.isClosed) return
        connection.send(DataXConnection.mirror(info.channelId), body, messageType = PeerBuildInfo.APP_INFO)
    }
}

/** The model identifier, such as iPhone15,2. */
internal fun machineModel(): String = memScoped {
    val name = alloc<utsname>()
    if (uname(name.ptr) == 0) name.machine.toKString() else ""
}

/** Wi-Fi to the glasses for a pack, and airship over it, as Android's WifiCarrier. */
private class LiveCarrier(private val live: () -> LiveStream, private val airship: AirshipReceiver) : PackCarrier {
    override val data: SharedFlow<ServiceData> get() = live().wifiData

    override suspend fun overWifi(work: suspend (DataXConnection) -> String?): String? = live().overWifi(work)

    override suspend fun send(session: DataXConnection, namespace: String, name: String, path: String, uuid: ByteArray?, onProgress: (Long) -> Unit): String? =
        airship.send(session, namespace, name, DiskFile(path), uuid = uuid, onProgress = onProgress)
}

private const val SEEN = "seen."
private const val BAND_SHARED = "band.shared"
private const val BAND_RELAYED = "band.relayed"

// The change of owner that reads the glasses' key, and their coming back after it: as long as Android gives each.
private const val PROVISION_MS = 60_000L

/** Texts and times in the app's defaults, their keys after [prefix]. */
private class DefaultsKept(private val prefix: String) : Kept {
    private val defaults = NSUserDefaults.standardUserDefaults

    override fun texts(prefix: String): Map<String, String> {
        val start = this.prefix + prefix
        return defaults.dictionaryRepresentation().mapNotNull { (key, value) ->
            (key as? String)?.takeIf { it.startsWith(start) }?.let { k -> (value as? String)?.let { k.removePrefix(this.prefix) to it } }
        }.toMap()
    }

    override fun text(key: String): String? = defaults.stringForKey(prefix + key)
    override fun put(key: String, text: String?) = if (text == null) defaults.removeObjectForKey(prefix + key) else defaults.setObject(text, prefix + key)
    override fun time(key: String): Long = defaults.integerForKey(prefix + key)
    override fun putTime(key: String, at: Long) = defaults.setInteger(at, prefix + key)
}

/** The picture at [url], as Meta serves it. */
private fun picture(url: String): ImageBitmap {
    val data = checkNotNull(NSURL.URLWithString(url)?.let { NSData.dataWithContentsOfURL(it) }) { "no picture" }
    return Image.makeFromEncoded(data.toByteArray()).toComposeImageBitmap()
}

/** One id for this install at Meta, as the Android app keeps its own. */
internal fun metaDeviceId(): String {
    val defaults = NSUserDefaults.standardUserDefaults
    return defaults.stringForKey("meta.device") ?: Uuid.random().toString().also { defaults.setObject(it, "meta.device") }
}

/** The device id a Meta login from a backup was given for. */
internal fun keepMetaDeviceId(id: String) = NSUserDefaults.standardUserDefaults.setObject(id, "meta.device")
