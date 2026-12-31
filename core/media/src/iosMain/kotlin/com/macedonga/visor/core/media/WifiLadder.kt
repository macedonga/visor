package com.macedonga.visor.core.media

import com.macedonga.visor.core.connection.GlassesConnection
import com.macedonga.visor.core.connection.GlassesLink
import com.macedonga.visor.core.connection.GlassesWifi
import com.macedonga.visor.core.connection.WIFI_STATUS_OK
import com.macedonga.visor.core.connection.WIFI_STATUS_WRONG_PASSWORD
import com.macedonga.visor.core.protocol.fmt
import com.macedonga.visor.core.protocol.nanoTime
import com.macedonga.visor.core.protocol.secureRandomBytes
import com.macedonga.visor.core.session.DataXConnection
import com.macedonga.visor.core.session.LinkState
import kotlin.concurrent.Volatile
import kotlin.coroutines.resume
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import platform.Foundation.NSBundle
import platform.Foundation.NSCocoaErrorDomain
import platform.Foundation.NSLocale
import platform.Foundation.NSUserDefaults
import platform.Foundation.countryCode
import platform.Foundation.currentLocale
import platform.NetworkExtension.NEHotspotConfiguration
import platform.NetworkExtension.NEHotspotConfigurationErrorDomain
import platform.NetworkExtension.NEHotspotConfigurationManager
import platform.UIKit.UIDevice

/** Joins [ssid] as an accessory's network: null once the phone is on it, else why not. */
fun interface AccessoryJoin {
    /** With [ask] false it joins only a network iOS already keeps for the glasses, and shows nothing. */
    suspend fun join(ssid: String, passphrase: String, ask: Boolean): String?
}

/**
 * The import's network on an iPhone, which joins networks and owns none. Tried in this order: a network both are on,
 * which the glasses join from the ones they keep; the glasses' own network, joined as an accessory's where the build has
 * [accessory], then by iOS for the app; the same network, joined by the person in Settings while [ask] shows its name
 * and password.
 */
class WifiLadder(
    private val connection: GlassesConnection,
    private val wifi: GlassesWifi,
    private val accessory: AccessoryJoin? = null,
) : ImportNetwork {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val defaults = NSUserDefaults.standardUserDefaults
    private val answers = Channel<Answer>(Channel.CONFLATED)

    // The last import telling the glasses to let go of its network; the next one waits for it.
    private var goodbye: Job? = null

    private val _ask = MutableStateFlow<WifiAsk?>(null)

    /** What the import waits on the person for, or null. */
    val ask: StateFlow<WifiAsk?> = _ask.asStateFlow()

    /** The answer to [WifiAsk.Home]: the network this phone is on, open when [password] is empty. */
    fun home(name: String, password: String) {
        answers.trySend(Answer.Network(name, password))
    }

    /** The other answer to [WifiAsk.Home]: go on with the glasses' own network. */
    fun glassesNetwork() {
        answers.trySend(Answer.Glasses)
    }

    /** Forget what is kept for the pair [serial]. */
    fun forget(serial: String) {
        for (key in listOf(NAME, KEY, LAST, HOTSPOT_WORKED)) defaults.removeObjectForKey(key + serial)
    }

    override fun state(): String = "iOS ${UIDevice.currentDevice.systemVersion}, Wi-Fi ${wifiAddress()?.let { "at $it" } ?: "on no network"}"

    /** Why Wi-Fi to the glasses is taken now, or null: the app says, from the Live and the mirror. */
    var busy: () -> String? = { null }

    /** Set while an import runs on its own: it takes only the ways that ask the person nothing. */
    @Volatile var unattended = false

    /** Whether an import for the pair [serial] has a way that asks nothing: one an import by hand opened before. */
    fun silentWay(serial: String): Boolean = defaults.boolForKey(LOCAL_REACHED) &&
        (defaults.stringForKey(LAST + serial) != null || (accessory != null && defaults.boolForKey(HOTSPOT_WORKED + serial)))

    // Where the glasses are on the network they host for an import.
    @Volatile private var host: String? = null

    /** Whether [address] is this phone's on the network the glasses host, where only they are. */
    fun onGlasses(address: String): Boolean = host?.substringBeforeLast('.') == address.substringBeforeLast('.')

    /** Whether this copy can join the glasses' own network with nobody's help. */
    val joinsGlasses: Boolean get() = accessory != null

    override fun blocked(): ImportNetwork.Blocked? = busy()?.let { ImportNetwork.Blocked(ImportProblem.Kind.WIFI_BUSY, it) }

    override fun open(say: (String) -> Unit): ImportNetwork.Path = Climb(say)

    private sealed interface Answer {
        data class Network(val name: String, val password: String) : Answer
        data object Glasses : Answer
    }

    private inner class Climb(private val say: (String) -> Unit) : ImportNetwork.Path {
        // What the glasses were asked for, so they can be told to let go of it.
        private var hosting = false
        private var joined = false
        @Volatile private var socket: OpenSocket? = null

        // Passwords typed in this import, by network.
        private val typed = HashMap<String, String>()

        // iOS asked the person about the local network as this import began: the first reach waits for the answer.
        private var asking = false

        private val alone = unattended

        override suspend fun prepare() {
            goodbye?.join()
        }

        override suspend fun join(before: suspend (DataXConnection) -> Unit): GlassesLink.Wifi {
            askLocalNetwork()
            // Every step is asked over Bluetooth, which the import before this one may still be bringing back.
            val ready = withTimeoutOrNull(BLUETOOTH_MS) { connection.state.first { it.link == LinkState.READY } }
            val serial = ready?.target?.serial ?: throw WifiUnavailable("no glasses connected")
            // The capture requests go with the first thing the glasses are asked, once.
            var first: (suspend (DataXConnection) -> Unit)? = before
            val once: suspend (DataXConnection) -> Unit = { link -> first?.let { first = null; it(link) } }
            try {
                return sharedNetwork(serial, once) ?: glassesNetwork(serial, once)
            } finally {
                _ask.value = null
            }
        }

        /**
         * Until Visor has reached the glasses once on Wi-Fi, a byte to a neighbour on this phone's network: iOS asks about
         * the local network now, while the glasses join, and not under the first reach.
         */
        private fun askLocalNetwork() {
            if (defaults.boolForKey(LOCAL_REACHED)) return
            val own = wifiAddress() ?: return
            val neighbour = own.substringBeforeLast('.') + if (own.endsWith(".1")) ".2" else ".1"
            say("iOS may ask whether Visor can find devices on the local network")
            touchLocalNetwork(neighbour)
            asking = true
        }

        /** A network both are on: the glasses join one they keep and this phone reaches them there. Null to go on. */
        private suspend fun sharedNetwork(serial: String, before: suspend (DataXConnection) -> Unit): GlassesLink.Wifi? {
            if (wifiAddress() == null) return null.also { say("This phone is on no Wi-Fi network") }
            var names = wifi.saved() ?: return null.also { say("The glasses did not list their Wi-Fi networks") }
            if (names.isEmpty() && !alone) names = listOfNotNull(askHome())
            val last = defaults.stringForKey(LAST + serial)
            if (alone) names = names.filter { it == last }
            for (name in names.sortedByDescending { it == last }.take(SHARED_TRIES)) {
                say("Asking the glasses to join $name")
                val result = joinGlasses(connection, name, typed[name] ?: wifi.keyOf(name).orEmpty(), timeoutMs = JOIN_MS, before = before)
                    ?: return null.also { say("The glasses did not answer the Wi-Fi join") }
                if (!result.ok) {
                    say("The glasses could not join $name (${result.statusName})")
                    continue
                }
                joined = true
                val address = checkNotNull(result.address)
                say("The glasses joined $name at $address")
                reach(address, result.port, tries = REACH_TRIES)?.let {
                    defaults.setObject(name, LAST + serial)
                    return it
                }
                // Nothing answered: this phone is on another network.
                say("This phone is not on $name")
                connection.submit { runCatching { it.sendOnService(SVC_ATC, MT_LEAVE_ACCESS_POINT, ByteArray(0)) } }
                joined = false
            }
            return null
        }

        /** The person names the network this phone is on and the glasses keep it. Null when they chose the glasses' own. */
        private suspend fun askHome(): String? {
            // An answer left over from an import before this one is not for this question.
            answers.tryReceive()
            _ask.value = WifiAsk.Home()
            while (true) {
                val answer = answers.receive()
                if (answer !is Answer.Network) return null.also { _ask.value = null }
                _ask.value = WifiAsk.Home(checking = true)
                say("Saving ${answer.name} to the glasses")
                when (wifi.save(answer.name, answer.password, open = answer.password.isEmpty())) {
                    WIFI_STATUS_OK -> {
                        typed[answer.name] = answer.password
                        _ask.value = null
                        return answer.name
                    }
                    WIFI_STATUS_WRONG_PASSWORD -> _ask.value = WifiAsk.Home(wrongPassword = true)
                    else -> _ask.value = WifiAsk.Home(failed = true)
                }
            }
        }

        /** The glasses host a network under a name and password kept for this pair, and this phone joins it. */
        private suspend fun glassesNetwork(serial: String, before: suspend (DataXConnection) -> Unit): GlassesLink.Wifi {
            if (alone && (accessory == null || !defaults.boolForKey(HOTSPOT_WORKED + serial))) throw WifiUnavailable("no network with the glasses without asking")
            val name = kept(NAME + serial) { "Visor-%04x".fmt(secureRandomBytes(2).let { ((it[0].toInt() and 0xFF) shl 8) or (it[1].toInt() and 0xFF) }) }
            val password = kept(KEY + serial) { secureRandomBytes(PASSWORD_LENGTH).map { ALPHABET[(it.toInt() and 0xFF) % ALPHABET.length] }.joinToString("") }
            val country = NSLocale.currentLocale.countryCode?.takeIf { it.length == 2 } ?: "US"
            say("Asking the glasses to host $name")
            hosting = true
            val info = withTimeoutOrNull(HOST_MS) {
                connection.serviceData
                    .onSubscription { connection.submit { before(it); createSoftAp(it, name, password, country) } }
                    .first { it.serviceId == SVC_ATC && it.messageType == MT_SOFT_AP_INFO }
                    .let { parseSoftApInfo(it.payload, name, password) }
            } ?: throw WifiUnavailable("the glasses did not answer", ImportProblem.Kind.GLASSES_DID_NOT_JOIN)
            if (!info.ok) throw WifiUnavailable("the glasses could not host a network (${info.statusName})", ImportProblem.Kind.GLASSES_DID_NOT_JOIN)
            val address = checkNotNull(info.address)
            host = address
            say("The glasses host ${info.ssid} at $address:${info.port}")

            val was = wifiAddress()
            // As an accessory's, iOS asks the person once for this network, then joins it without asking.
            if (accessory != null) {
                // Empty once joined; null when no answer came.
                val why = withTimeoutOrNull(ACCESSORY_MS) { withContext(Dispatchers.Main) { accessory.join(info.ssid, info.password, ask = !alone).orEmpty() } } ?: "no answer"
                if (why.isEmpty()) {
                    say("This phone joined ${info.ssid} as the glasses' network")
                    reach(address, info.port, tries = JOINED_TRIES)?.let { return it.also { defaults.setBool(true, HOTSPOT_WORKED + serial) } }
                } else {
                    say("No accessory join of ${info.ssid} ($why)")
                }
            }
            // iOS may ask about a join that is not an accessory's.
            if (alone) throw WifiUnavailable("this phone did not join ${info.ssid} on its own")

            // Once iOS has said this copy of Visor may not join networks itself, the join is by hand from the start.
            if (defaults.stringForKey(HOTSPOT_REFUSED) != appBuild()) {
                val refused = joinHotspot(info.ssid, info.password)
                if (refused == null) {
                    say("This phone joined ${info.ssid}")
                    reach(address, info.port, tries = JOINED_TRIES)?.let { return it }
                } else {
                    say("iOS did not join ${info.ssid} for Visor (${refused.why})")
                    if (refused.forThisCopy) {
                        defaults.setObject(appBuild(), HOTSPOT_REFUSED)
                        say("The glasses' network is joined in Settings from now on, until Visor is updated")
                    }
                }
            }

            // By hand: the screen shows the name and the password, and the phone's Wi-Fi address says when it is done.
            _ask.value = WifiAsk.Join(info.ssid, info.password)
            say("Waiting for this phone to join ${info.ssid}")
            return withTimeoutOrNull(BY_HAND_MS) { watch(address, info.port, was) }
                ?: throw WifiUnavailable("this phone did not join ${info.ssid}")
        }

        /** Returns once this phone reaches the glasses: tried when Wi-Fi's address changes, and now and then while it has one. */
        private suspend fun watch(address: String, port: Int, was: String?): GlassesLink.Wifi {
            var last = was
            var triedAt = 0L
            while (true) {
                val now = wifiAddress()
                val changed = now != null && now != last
                last = now
                if (changed) say("This phone's Wi-Fi is at $now")
                if (now != null && (changed || nanoTime() / 1_000_000 - triedAt > RETRY_MS)) {
                    reach(address, port, tries = 1)?.let { return it }
                    triedAt = nanoTime() / 1_000_000
                }
                delay(1_000)
            }
        }

        /**
         * An open connection to the glasses, or null when none came in [tries], a few seconds apart. The first reach after
         * iOS asked about the local network goes on for [PROMPT_MS], while the question may still be on the screen.
         */
        private suspend fun reach(address: String, port: Int, tries: Int): GlassesLink.Wifi? {
            val until = if (asking) nanoTime() / 1_000_000 + PROMPT_MS else 0L
            asking = false
            var attempt = 0
            var why = ""
            while (attempt < tries || nanoTime() / 1_000_000 < until) {
                if (attempt > 0) delay(REACH_GAP_MS)
                attempt++
                try {
                    // Kept at once, so an import ended while it opens still closes it.
                    val open = withContext(Dispatchers.IO) { OpenSocket(tcpConnect(address, port, REACH_MS)).also { socket = it } }
                    say("Reached the glasses at $address")
                    defaults.setBool(true, LOCAL_REACHED)
                    return GlassesLink.Wifi(address, port, open)
                } catch (none: NoConnection) {
                    why = none.message.orEmpty()
                }
            }
            if (attempt > 1) say("Could not reach the glasses: $why")
            return null
        }

        override suspend fun leave() {
            _ask.value = null
            host = null
            // Closed here only when no session took it.
            socket?.close()
            val message = when {
                hosting -> MT_DESTROY_SOFT_AP
                joined -> MT_LEAVE_ACCESS_POINT
                else -> return
            }
            // Bluetooth comes back after this: the glasses are told on the session that returns.
            goodbye = scope.launch {
                withTimeoutOrNull(BLUETOOTH_MS) { connection.state.first { it.link == LinkState.READY } } ?: return@launch
                connection.submit { runCatching { it.sendOnService(SVC_ATC, message, ByteArray(0)) } }
            }
        }
    }

    private fun kept(key: String, make: () -> String): String =
        defaults.stringForKey(key)?.takeIf { it.isNotEmpty() } ?: make().also { defaults.setObject(it, key) }

    /** Why iOS did not join; [forThisCopy] when the app's signature lacks the Hotspot Configuration entitlement. */
    private class Refusal(val why: String, val forThisCopy: Boolean)

    /** Null when iOS joined [name], or was on it already; else why it did not. */
    private suspend fun joinHotspot(name: String, password: String): Refusal? {
        val answer = withTimeoutOrNull(HOTSPOT_MS) {
            withContext(Dispatchers.Main) {
                suspendCancellableCoroutine<Refusal> { waiting ->
                    // With the Hotspot Configuration entitlement in the app's signature iOS joins here; any error goes on to the join by hand.
                    val configuration = NEHotspotConfiguration(sSID = name, passphrase = password, isWEP = false)
                    configuration.joinOnce = false
                    NEHotspotConfigurationManager.sharedManager.applyConfiguration(configuration) { error ->
                        val why = error?.takeIf { it.code != ALREADY_ASSOCIATED }?.let {
                            // Without the entitlement iOS answers with its internal error, or its helper refuses the call.
                            val unsigned = (it.domain == NEHotspotConfigurationErrorDomain && it.code == HOTSPOT_INTERNAL) ||
                                (it.domain == NSCocoaErrorDomain && it.code in XPC_REFUSED)
                            Refusal("${it.domain} ${it.code}", unsigned)
                        }
                        if (waiting.isActive) waiting.resume(why ?: JOINED)
                    }
                }
            }
        }
        return when {
            answer == null -> Refusal("no answer", false)
            answer === JOINED -> null
            else -> answer
        }
    }

    /** This build of the app, to try iOS's own join again after an update. */
    private fun appBuild(): String {
        val info = NSBundle.mainBundle
        return "${info.objectForInfoDictionaryKey("CFBundleShortVersionString")} ${info.objectForInfoDictionaryKey("CFBundleVersion")}"
    }

    private companion object {
        // The app's defaults, a key for each pair: the glasses' network as Visor names it, and the network that last worked.
        const val NAME = "wifi.hotspot.name."
        const val KEY = "wifi.hotspot.key."
        const val LAST = "wifi.shared."
        // Whether iOS has joined the glasses' network as an accessory's before.
        const val HOTSPOT_WORKED = "wifi.hotspot.worked."
        // The app's build when iOS said it may not join networks for it, and whether Wi-Fi has ever reached the glasses.
        const val HOTSPOT_REFUSED = "wifi.hotspot.refused"
        const val LOCAL_REACHED = "wifi.local.reached"

        const val ALPHABET = "abcdefghijkmnopqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        const val PASSWORD_LENGTH = 20

        const val BLUETOOTH_MS = 60_000L
        const val JOIN_MS = 45_000L
        const val HOST_MS = 30_000L
        const val HOTSPOT_MS = 15_000L
        // The picker waits on the person, the first time.
        const val ACCESSORY_MS = 3 * 60_000L
        const val BY_HAND_MS = 5 * 60_000L

        // How long a connection to an address on this phone's own network may take to open.
        const val REACH_MS = 4_000
        const val REACH_GAP_MS = 3_000L
        const val REACH_TRIES = 3
        const val JOINED_TRIES = 4
        const val RETRY_MS = 5_000L
        const val SHARED_TRIES = 2
        const val PROMPT_MS = 30_000L

        // NEHotspotConfigurationErrorAlreadyAssociated and NEHotspotConfigurationErrorInternal.
        const val ALREADY_ASSOCIATED = 13L
        const val HOTSPOT_INTERNAL = 8L
        // NSXPCConnectionInterrupted and NSXPCConnectionInvalid.
        val XPC_REFUSED = setOf(4097L, 4099L)

        val JOINED = Refusal("", false)
    }
}
