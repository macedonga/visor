@file:OptIn(KitInternal::class, ExperimentalForeignApi::class)

package com.macedonga.visor.shared

import com.macedonga.visor.computers.ComputerDoor
import com.macedonga.visor.computers.Computers
import com.macedonga.visor.computers.Glancer
import com.macedonga.visor.computers.GlassesAnswers
import com.macedonga.visor.computers.LiveAnswers
import com.macedonga.visor.computers.SettingsAnswers
import com.macedonga.visor.computers.ToolOffers
import com.macedonga.visor.computers.homeStates
import com.macedonga.visor.computers.settingsTopics
import com.macedonga.visor.core.connection.GlassesConnection
import com.macedonga.visor.core.link.Changed
import com.macedonga.visor.core.connection.isDisplayProduct
import com.macedonga.visor.core.link.DoorShut
import com.macedonga.visor.core.link.HomeState
import com.macedonga.visor.core.link.Library
import com.macedonga.visor.core.link.Link
import com.macedonga.visor.core.link.LinkCode
import com.macedonga.visor.core.link.LinkServer
import com.macedonga.visor.core.link.LinkStore
import com.macedonga.visor.core.link.Peer
import com.macedonga.visor.core.link.PhoneReport
import com.macedonga.visor.core.link.SettingsTopics
import com.macedonga.visor.core.link.StoreDir
import com.macedonga.visor.core.media.LiveSettings
import com.macedonga.visor.core.media.LiveStream
import com.macedonga.visor.core.session.LinkState
import com.macedonga.visor.core.settings.GlassesSettings
import com.macedonga.visor.home.SeenBook
import com.macedonga.visor.kit.protocol.Feeds
import com.macedonga.visor.kit.protocol.Hello
import com.macedonga.visor.kit.protocol.KitInternal
import com.macedonga.visor.kit.protocol.Methods
import com.macedonga.visor.kit.protocol.Scope
import com.macedonga.visor.kit.protocol.Topics
import com.macedonga.visor.kit.server.Caller
import com.macedonga.visor.kit.server.Dispatcher
import com.macedonga.visor.kit.server.Gate
import com.macedonga.visor.kit.server.Routes
import com.macedonga.visor.log.LogBook
import com.macedonga.visor.settings.Topic
import com.macedonga.visor.stage.StagePose
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import org.jetbrains.compose.resources.getString
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationDidBecomeActiveNotification
import platform.UIKit.UIBackgroundTaskIdentifier
import platform.UIKit.UIBackgroundTaskInvalid
import platform.UIKit.UIDevice

/**
 * The door for Visor on a computer, on an iPhone. The phone keeps the glasses; a linked computer dials this door over
 * the local network and works them through the kit with the scopes Android gives it. The door is open only while a
 * computer is linked or one is about to be; when iOS takes the listener back, it opens again as Visor comes to the front.
 */
internal class IosComputers(
    private val connection: GlassesConnection,
    private val settings: GlassesSettings,
    glasses: GlassesAnswers,
    live: LiveStream,
    liveSettings: () -> LiveSettings,
    val tools: ToolOffers,
    library: Library,
    private val seen: SeenBook,
    importing: StateFlow<Boolean>,
    paired: Flow<Boolean>,
    private val log: LogBook,
    private val version: String,
    private val scope: CoroutineScope,
) : ComputerDoor {
    private val store = LinkStore(StoreDir(appFiles() + "/link"))

    private val glancer = Glancer()
    private val home: StateFlow<HomeState> = homeStates(
        combine(
            combine(connection.state, connection.running, ::Pair),
            combine(seen.battery, seen.posture, ::Pair),
            combine(live.running, importing, paired, ::Triple),
        ) { (state, running), (battery, posture), (liveOn, importing, paired) ->
            // Near is connected, as the iPhone's home has it.
            glancer.glance(state, running, battery, posture, state.link == LinkState.READY, liveOn, importing, paired)
        }.distinctUntilChanged(),
        connection.state, importing, seen, connection.pair, scope,
    )

    private val camera = LiveAnswers(live, liveSettings, log::add)
    private val answers = SettingsAnswers(connection, settings)

    private val gate = object : Gate {
        override fun admit(uid: Int): Caller? = null

        // Visor on a linked computer: the person linked it by its code, so it asks for nothing more.
        override fun granted(caller: Caller): Set<Scope> = if (caller.uid == Computers.UID) Computers.SCOPES else emptySet()

        override fun grants(): Map<String, Set<Scope>> = emptyMap()

        override fun setGranted(packageName: String, scopes: Set<Scope>): Boolean = false

        override fun greeted(caller: Caller, hello: Hello) {
            log.add("VDK: ${caller.packageName} connected with VDK ${hello.kit}, protocol ${hello.protocol}")
        }
    }

    // What a linked computer asks for, in the bodies Android's routes use.
    private val routes = Routes().apply {
        answer(Methods.GLASSES_STATUS) { _, _ -> glasses.status(glasses.known()) }
        stream(Topics.GLASSES_STATUS) { _, _ -> glasses.statusChanges() }
        answer(Methods.GLASSES_PAIRS) { _, _ -> glasses.pairsNow() }
        stream(Topics.GLASSES_PAIRS) { _, _ -> glasses.pairChanges() }
        answer(Methods.GLASSES_SELECT) { _, selection -> glasses.select(selection.serial) }

        answer(Methods.CAMERA_PHOTO) { caller, request -> glasses.photo(caller, request.import) }
        answer(Methods.CAMERA_VIDEO_START) { _, request -> glasses.videoStart(request.kind) }
        answer(Methods.CAMERA_VIDEO_STOP) { _, _ -> glasses.videoStop() }
        feed(Feeds.CAMERA_LIVE) { caller, config -> camera.watch(caller, config) }
        answer(Methods.CAMERA_LIVE_PHOTO) { caller, _ -> camera.photo(caller) }

        answer(Methods.CAPTURES_LIST) { caller, _ -> glasses.captures(caller) }
        answer(Methods.CAPTURES_IMPORT) { caller, request -> glasses.import(caller, request.id) }
        stream(Topics.CAPTURES_AVAILABLE) { caller, _ -> glasses.available(caller) }
        stream(Topics.CAPTURES_PROGRESS) { _, _ -> glasses.progress() }
        stream(Topics.CAPTURES_IMPORTED) { caller, _ -> glasses.imported(caller) }
        stream(Topics.CAPTURES_FAILED) { _, _ -> glasses.failures() }

        stream(Topics.ASSISTANT_TOOLS) { caller, offer -> tools.offer(caller.packageName, offer.tools, caller.uid == Computers.UID) }
        answer(Methods.ASSISTANT_TOOLS_ANSWER) { caller, answer -> tools.answer(caller.packageName, answer) }

        answer(Methods.SETTINGS_LIST) { _, query -> answers.list(query) }
        answer(Methods.SETTINGS_GET) { _, request -> answers.get(request.key) }
        answer(Methods.SETTINGS_SET) { _, write -> answers.set(write.key, write.value) }
        stream(Topics.SETTINGS_CHANGES) { _, query -> answers.changes(query) }
    }

    private val dispatcher = Dispatcher(version, gate, routes, log::add)

    private val server = LinkServer(
        store, dispatcher, { Caller(Computers.UID, it.name, network = true) }, library,
        mapOf(
            Link.SETTINGS_TOPICS to { _: JsonElement? -> Json.encodeToJsonElement(SettingsTopics.serializer(), topics()) },
            Link.HOME to { _: JsonElement? -> Json.encodeToJsonElement(HomeState.serializer(), home.value) },
            Link.REPORT to { _: JsonElement? -> Json.encodeToJsonElement(PhoneReport.serializer(), report()) },
        ),
        app = version, name = { UIDevice.currentDevice.name }, log = { log.add("Computers: $it") }, poses = true,
    )

    override val computers: StateFlow<List<Peer>> get() = store.peers
    override val connected: StateFlow<Set<String>> get() = server.connected
    override val linked: SharedFlow<Peer> get() = server.linked

    private val _asked = MutableStateFlow<LinkCode?>(null)
    override val asked: StateFlow<LinkCode?> = _asked.asStateFlow()

    override val waiting: StateFlow<Boolean> = server.offer.map { it != null }.stateIn(scope, SharingStarted.Eagerly, false)

    private val _blocked = MutableStateFlow(false)
    override val blocked: StateFlow<Boolean> = _blocked.asStateFlow()

    private val _refused = MutableStateFlow(false)

    /** iOS keeps Visor off the local network, so no computer can reach the door. */
    val refused: StateFlow<Boolean> = _refused.asStateFlow()

    // Bumped when Visor comes to the front and when iOS shuts the listener: the door opens again if it should be open.
    private val nudge = MutableStateFlow(0)

    // While a file is on its way, iOS gives Visor time to finish it in the background.
    private var task: UIBackgroundTaskIdentifier = UIBackgroundTaskInvalid

    /** For the app's start: follows the linked computers for as long as Visor runs. */
    fun start() {
        scope.launch {
            // A computer removed here keeps the door open until it has asked and heard it.
            val wanted = combine(store.peers, server.offer, store.gone) { peers, offer, gone -> peers.isNotEmpty() || offer != null || gone.isNotEmpty() }
                .distinctUntilChanged()
            combine(wanted, nudge) { want, _ -> want }.collectLatest { want ->
                if (!want) return@collectLatest close()
                while (!open()) delay(REOPEN_MS)
            }
        }
        // A listener iOS took back is opened again after a moment, so one that keeps failing does not spin.
        scope.launch {
            server.shut.collect {
                delay(AGAIN_MS)
                nudge.update { it + 1 }
            }
        }
        NSNotificationCenter.defaultCenter.addObserverForName(UIApplicationDidBecomeActiveNotification, null, NSOperationQueue.mainQueue) { _ ->
            nudge.update { it + 1 }
        }
        scope.launch {
            server.moving.map { it > 0 }.distinctUntilChanged().collect { moving -> withContext(Dispatchers.Main) { keepRunning(moving) } }
        }
        scope.launch { home.drop(1).collect { server.changed(Changed.HOME) } }
        // The Home's pair, frame by frame, only while a computer shows it.
        scope.launch { server.following.collect { StagePose.listener = if (it) server::pose else null } }
    }

    /** What the assistant's model is told about the computers while none can be asked. */
    fun note(): String = Computers.note(store.peers.value, connected.value, tools.computers())

    override fun read(text: String): Boolean {
        _asked.value = LinkCode.parse(text) ?: return false
        return true
    }

    override fun accept(code: LinkCode) {
        _asked.value = null
        server.offer(code)
        // The local network may have been refused at the last try: this one asks again.
        nudge.update { it + 1 }
    }

    override fun decline() {
        _asked.value = null
    }

    override fun stopWaiting() = server.withdraw()

    override fun unlink(id: String) {
        store.dismiss(id)
        server.drop(id)
    }

    private fun open(): Boolean {
        if (server.running) return true
        try {
            server.start()
        } catch (e: Exception) {
            val shut = e as? DoorShut
            if (!_blocked.value && !_refused.value) log.add("Computers: the door did not open: ${e.message}")
            _blocked.value = shut?.portTaken == true
            _refused.value = shut?.networkDenied == true
            return false
        }
        _blocked.value = false
        _refused.value = false
        // The listener says on Bonjour where it is, as Android's NSD does.
        log.add("Computers: the door is open on port ${server.port}")
        return true
    }

    private fun close() {
        if (server.running) log.add("Computers: the door is closed")
        server.stop()
        _blocked.value = false
        _refused.value = false
    }

    private fun keepRunning(moving: Boolean) {
        val app = UIApplication.sharedApplication
        if (moving && task == UIBackgroundTaskInvalid) {
            task = app.beginBackgroundTaskWithName("visor.computers") { keepRunning(false) }
        } else if (!moving && task != UIBackgroundTaskInvalid) {
            app.endBackgroundTask(task)
            task = UIBackgroundTaskInvalid
        }
    }

    private fun topics(): SettingsTopics {
        // The product the Settings page filters by: as read now, else as it last said.
        val product = settings.state.value.product ?: seen.product.value
        // As this phone's Settings show them: the band is the Display's, and hearing has its pages on the others.
        val shown = { topic: Topic ->
            when (topic) {
                Topic.BAND -> isDisplayProduct(product)
                Topic.HEARING -> !isDisplayProduct(product)
                else -> true
            }
        }
        return settingsTopics(product, settings, emptyList(), shown) { runBlocking { getString(it) } }
    }

    // For a computer's diagnostics file: this phone, and the event log's lines it may read.
    private fun report() = PhoneReport(
        facts = mapOf(
            "app" to version,
            "system" to "iOS ${UIDevice.currentDevice.systemVersion}",
            "device" to "Apple ${machineModel()}",
            "computers" to "${store.peers.value.size} linked, ${connected.value.size} connected",
        ),
        lines = Computers.reported(log.lines.value),
    )

    private companion object {
        const val REOPEN_MS = 20_000L
        const val AGAIN_MS = 2_000L
    }
}
