@file:OptIn(KitInternal::class)

package com.macedonga.visor.link

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import com.macedonga.visor.BuildConfig
import com.macedonga.visor.core.link.Changed
import com.macedonga.visor.core.link.HomeState
import com.macedonga.visor.core.link.Link
import com.macedonga.visor.core.link.LinkCode
import com.macedonga.visor.core.link.LinkServer
import com.macedonga.visor.core.link.LinkStore
import com.macedonga.visor.core.link.Peer
import com.macedonga.visor.core.link.PhoneReport
import com.macedonga.visor.core.link.SettingsTopics
import com.macedonga.visor.kit.protocol.KitInternal
import com.macedonga.visor.kit.protocol.Scope
import com.macedonga.visor.kit.server.Caller
import com.macedonga.visor.log.EventLog
import com.macedonga.visor.outside.KitHost
import com.macedonga.visor.settings.Pins
import com.macedonga.visor.stage.StagePose
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

/**
 * The door for Visor on a computer. The phone keeps the glasses; a linked computer dials this door over the local
 * network and works them through the kit, as a program on the network door does, with a fixed set of scopes. The door
 * is open only while a computer is linked or one is about to be.
 */
@Singleton
class DesktopDoor @Inject constructor(
    @ApplicationContext private val context: Context,
    kit: KitHost,
    library: DesktopLibrary,
    private val settings: DesktopSettings,
    private val home: DesktopHome,
    private val pins: Pins,
    private val log: EventLog,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val store = LinkStore(File(context.filesDir, "link"))
    private val server = LinkServer(
        store, kit.dispatcher, { Caller(UID, it.name, network = true) }, library,
        mapOf(
            Link.SETTINGS_TOPICS to { _: JsonElement? -> Json.encodeToJsonElement(SettingsTopics.serializer(), settings.topics()) },
            Link.HOME to { _: JsonElement? -> Json.encodeToJsonElement(HomeState.serializer(), home.state.value) },
            Link.REPORT to { _: JsonElement? -> Json.encodeToJsonElement(PhoneReport.serializer(), report()) },
        ),
        app = BuildConfig.VERSION_NAME, name = ::phoneName, log = { log.add("Computers: $it") }, poses = true,
    )

    /** The linked computers. */
    val computers: StateFlow<List<Peer>> = store.peers

    // For a computer's diagnostics file: this phone, and the event log's lines about the glasses' link, their media
    // and settings, and this door. A line about anything else stays here: what the assistant heard, a call, a message.
    private fun report() = PhoneReport(
        facts = mapOf(
            "app" to "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})" + if (BuildConfig.DEBUG) " debug" else "",
            "system" to "Android ${Build.VERSION.RELEASE} (${Build.VERSION.SDK_INT})",
            "device" to "${Build.MANUFACTURER} ${Build.MODEL}",
            "computers" to "${store.peers.value.size} linked, ${connected.value.size} connected",
        ),
        lines = log.lines.value.filter { line -> REPORTED.any { line.startsWith(it, STAMP) } }.takeLast(REPORT_LINES),
    )

    /** The ids of the ones connected now. */
    val connected: StateFlow<Set<String>> = server.connected

    /**
     * What the assistant's model is told about the computers while none can be asked: nothing while one offers its
     * tools. [offering] names the ones that do.
     */
    fun note(offering: Set<String>): String {
        val linked = store.peers.value
        val here = linked.filter { it.id in connected.value }
        fun named(peers: List<Peer>, between: String) = peers.joinToString(between) { it.name }
        return when {
            linked.isEmpty() -> " No computer is connected to Visor. If the wearer asks for something on a computer, say that none is connected."
            here.isEmpty() -> " The wearer's computer ${named(linked, " or ")} is not connected now: it is off, asleep, on another network, or " +
                "Visor is closed on it. If they ask for something on it, say so briefly."
            here.none { it.name in offering } -> " The wearer's computer ${named(here, " and ")} is connected but offers the assistant nothing: " +
                "the assistant may be switched off in Visor's preferences on it. If they ask for something on it, say so briefly."
            else -> ""
        }
    }

    /** A computer that just linked. */
    val linked: SharedFlow<Peer> = server.linked

    private val _asked = MutableStateFlow<LinkCode?>(null)

    /** A code that was read, until the person says whether to link its computer. */
    val asked: StateFlow<LinkCode?> = _asked.asStateFlow()

    /** True while the phone waits for the computer whose code it read. */
    val waiting: StateFlow<Boolean> = MutableStateFlow(false).also { waiting ->
        scope.launch { server.offer.map { it != null }.collect { waiting.value = it } }
    }

    private val _blocked = MutableStateFlow(false)

    /** The door's port is taken by something else on the phone. */
    val blocked: StateFlow<Boolean> = _blocked.asStateFlow()

    private val nsd = context.getSystemService(NsdManager::class.java)
    private var announced: NsdManager.RegistrationListener? = null

    // Files on their way to a computer: the Wi-Fi must not doze off under them.
    private val wifi by lazy {
        context.getSystemService(WifiManager::class.java).createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "visor:computers").apply {
            setReferenceCounted(false)
        }
    }

    // And the processor must not sleep between two blocks of a file while the screen is off.
    private val awake by lazy {
        context.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "visor:computers").apply {
            setReferenceCounted(false)
        }
    }

    /** For the app's start: follows the linked computers for as long as the process lives. */
    fun start() {
        scope.launch {
            // A computer removed here keeps the door open until it has asked and heard it.
            combine(store.peers, server.offer, store.gone) { peers, offer, gone -> peers.isNotEmpty() || offer != null || gone.isNotEmpty() }.distinctUntilChanged().collectLatest { wanted ->
                if (!wanted) return@collectLatest close()
                // A busy port is tried again: whatever held it may be gone by then.
                while (!open()) delay(REOPEN_MS)
            }
        }
        scope.launch {
            server.moving.map { it > 0 }.distinctUntilChanged().collect { moving ->
                runCatching {
                    if (moving) {
                        wifi.acquire()
                        awake.acquire(MOVING_LIMIT_MS)
                    } else {
                        if (wifi.isHeld) wifi.release()
                        if (awake.isHeld) awake.release()
                    }
                }
            }
        }
        // Pins moved on the phone: the computer lays its settings out again.
        scope.launch { pins.ids.drop(1).collect { server.changed(Changed.SETTINGS) } }
        scope.launch { home.state.drop(1).collect { server.changed(Changed.HOME) } }
        // The Home's pair, frame by frame, only while a computer shows it.
        scope.launch { server.following.collect { StagePose.listener = if (it) server::pose else null } }
    }

    /** Takes a scanned code or an opened link. False when it is not a computer's code. */
    fun read(text: String): Boolean {
        _asked.value = LinkCode.parse(text) ?: return false
        return true
    }

    /** The person said yes to [code]: its computer may link for the next two minutes. */
    fun accept(code: LinkCode) {
        _asked.value = null
        server.offer(code)
    }

    fun decline() {
        _asked.value = null
    }

    fun stopWaiting() = server.withdraw()

    fun unlink(id: String) {
        store.dismiss(id)
        server.drop(id)
    }

    private fun open(): Boolean {
        if (server.running) return true
        try {
            server.start()
            _blocked.value = false
        } catch (e: IOException) {
            if (!_blocked.value) log.add("Computers: the door did not open: ${e.message}")
            _blocked.value = true
            return false
        }
        log.add("Computers: the door is open on port ${server.port}")
        announce()
        return true
    }

    private fun close() {
        if (server.running) log.add("Computers: the door is closed")
        server.stop()
        _blocked.value = false
        announced?.let { runCatching { nsd?.unregisterService(it) } }
        announced = null
    }

    // So the computer finds the phone by name on the network instead of knocking on every address.
    private fun announce() {
        val info = NsdServiceInfo().apply {
            serviceName = "Visor ${store.identity.id}"
            serviceType = Link.SERVICE
            port = server.port
            setAttribute("id", store.identity.id)
        }
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) = Unit
            override fun onServiceUnregistered(info: NsdServiceInfo) = Unit
            override fun onUnregistrationFailed(info: NsdServiceInfo, error: Int) = Unit
            override fun onRegistrationFailed(info: NsdServiceInfo, error: Int) {
                log.add("Computers: the door is not announced on the network ($error)")
            }
        }
        try {
            nsd?.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
            announced = listener
        } catch (e: RuntimeException) {
            // Without it the computer still finds the door by its last address or by a sweep.
            log.add("Computers: the door is not announced on the network: ${e.message}")
        }
    }

    private fun phoneName(): String =
        runCatching { Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME) }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: Build.MODEL.orEmpty().ifBlank { "Phone" }

    companion object {
        /** The uid a linked computer's calls carry, next to the network door's -1 and a web app's -2. */
        const val UID = -3

        // No file takes longer; a lock that outlives a broken transfer ends here.
        private const val MOVING_LIMIT_MS = 60 * 60_000L
        private const val REOPEN_MS = 20_000L

        // A line of the event log opens with its time, "12:34:56.789  ", and then says what it is about.
        private const val STAMP = 14
        private const val REPORT_LINES = 1000
        private val REPORTED = listOf(
            "Computers: ", "Kit: ", "Glasses: ", "Glasses build: ", "No glasses", "Link: ", "Link handshake: ", "Reason: ", "Connect failed: ",
            "Verdict: ", "Device status", "Hinge: ", "Charging: ", "Power: ", "Warning: ", "LE: ", "Wi-Fi link: ", "Media: ", "Albums: ",
            "Pictures: ", "Fetch: ", "Settings: ", "Live: ", "Capture: ", "Camera: ",
        )

        /**
         * What a linked computer may do: see the glasses, switch pairs, bring captures over, change settings, and
         * offer the assistant its tools.
         */
        val SCOPES: Set<Scope> = setOf(Scope.STATE, Scope.PAIRS, Scope.CAMERA, Scope.SETTINGS, Scope.ASSISTANT)
    }
}
