package com.macedonga.visor.core.media

import android.Manifest
import android.annotation.SuppressLint
import android.app.LocaleManager
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSpecifier
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pGroup
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.HandlerThread
import android.os.Looper
import android.telephony.TelephonyManager
import com.macedonga.visor.core.connection.GlassesConnection
import com.macedonga.visor.core.connection.GlassesLink
import com.macedonga.visor.core.session.DataXConnection
import java.math.BigInteger
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.net.SocketFactory
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The phone on the glasses' own network, beside its own and not in place of it: Android asks the person to allow
 * the join, and the network carries no internet, so the phone keeps its own for everything else.
 */
class GlassesNetwork(private val context: Context) {
    private var callback: ConnectivityManager.NetworkCallback? = null

    suspend fun join(ssid: String, password: String, timeoutMs: Int = 60_000): Network = suspendCancellableCoroutine { waiting ->
        val manager = context.getSystemService(ConnectivityManager::class.java)
        val specifier = WifiNetworkSpecifier.Builder().setSsid(ssid).setWpa2Passphrase(password).build()
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(specifier)
            .build()
        val answered = AtomicBoolean(false)
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                if (answered.compareAndSet(false, true)) waiting.resume(network)
            }

            override fun onUnavailable() {
                if (answered.compareAndSet(false, true)) waiting.resumeWithException(WifiUnavailable("the phone did not join the glasses' network"))
            }
        }
        callback = cb
        manager.requestNetwork(request, cb, timeoutMs)
        waiting.invokeOnCancellation { leave() }
    }

    fun leave() {
        val cb = callback ?: return
        callback = null
        runCatching { context.getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(cb) }
    }
}

/** The country code the glasses' network starts with: the mobile network's, else the phone's region. */
fun countryCode(context: Context): String =
    context.getSystemService(TelephonyManager::class.java)?.networkCountryIso?.uppercase()?.takeIf { it.length == 2 }
        ?: phoneCountry(context).takeIf { it.length == 2 } ?: "US"

/** Not the default locale's: a language chosen for Visor alone names no country. */
private fun phoneCountry(context: Context): String =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) context.getSystemService(LocaleManager::class.java).systemLocales[0].country
    else Locale.getDefault().country

/**
 * What Wi-Fi Direct needs at runtime: location before Android 13, Nearby devices from 13, and from
 * 17 local network access too, without which the glasses' socket silently never answers.
 */
val wifiDirectPermissions: Array<String> = when {
    Build.VERSION.SDK_INT >= 37 -> arrayOf(Manifest.permission.NEARBY_WIFI_DEVICES, Manifest.permission.ACCESS_LOCAL_NETWORK)
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> arrayOf(Manifest.permission.NEARBY_WIFI_DEVICES)
    else -> arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
}

fun wifiDirectAllowed(context: Context): Boolean =
    wifiDirectPermissions.all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

/** What reaching the glasses over a local network or SoftAP needs at runtime: local network access from Android 17. */
val localNetworkPermissions: Array<String> = when {
    Build.VERSION.SDK_INT >= 37 -> arrayOf(Manifest.permission.ACCESS_LOCAL_NETWORK)
    else -> emptyArray()
}

fun localNetworkAllowed(context: Context): Boolean =
    localNetworkPermissions.all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

fun wifiIsOn(context: Context): Boolean = context.getSystemService(WifiManager::class.java)?.isWifiEnabled == true

/** The SSID of the Wi-Fi network the phone is on, when Android gives it. */
@Suppress("DEPRECATION")
fun phoneWifiSsid(context: Context): String? =
    context.getSystemService(WifiManager::class.java)?.connectionInfo?.ssid
        ?.removeSurrounding("\"")
        ?.takeIf { it.isNotBlank() && it != "<unknown ssid>" }

/** True when the phone has a path to a LAN or routed network: Wi-Fi on, Ethernet, or a VPN. */
fun lanReachable(context: Context): Boolean {
    if (wifiIsOn(context)) return true
    val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
    val caps = cm.activeNetwork?.let(cm::getNetworkCapabilities) ?: return false
    return caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) || caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
}

/**
 * Socket factory for reaching the glasses on a regular Wi-Fi network. Null uses the phone's default route
 * (Wi-Fi with internet, Ethernet, or VPN); when the phone is on an offline Wi-Fi while cellular is default,
 * this binds to the Wi-Fi network so local addresses stay reachable.
 */
@Suppress("DEPRECATION")
fun lanSocketFactory(context: Context): SocketFactory? {
    val cm = context.getSystemService(ConnectivityManager::class.java) ?: return null
    val active = cm.activeNetwork?.let(cm::getNetworkCapabilities)
    if (active != null && (
            active.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                active.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ||
                active.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
            )
    ) {
        return null
    }
    val wifi = cm.allNetworks.firstOrNull { net ->
        val caps = cm.getNetworkCapabilities(net)
        caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) && !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
    } ?: return null
    return wifi.socketFactory.takeIf { runCatching { it.createSocket().close() }.isSuccess }
}

/**
 * Sockets for glasses at [address] on this phone's own group when a VPN would take what goes there: by turns a plain
 * one, which a VPN may pass on, and one bound to the phone's address on the group. Null when the way there is open.
 */
fun pastVpn(context: Context, address: String): SocketFactory? {
    val cm = context.getSystemService(ConnectivityManager::class.java) ?: return null
    if (cm.activeNetwork?.let(cm::getNetworkCapabilities)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) != true) return null
    val glasses = InetAddress.getByName(address)
    val near = runCatching {
        NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isPointToPoint }.flatMap { it.interfaceAddresses }
            .filter { it.address is Inet4Address && sameNetwork(it.address, glasses, it.networkPrefixLength.toInt()) }.map { it.address }
    }.getOrDefault(emptyList())
    // Connecting a datagram socket sends nothing, and shows the address the phone would send from.
    val from = runCatching { DatagramSocket().use { it.connect(glasses, 9); it.localAddress } }.getOrNull()
    return if (near.isEmpty() || from in near) null else TurnsBound(near.first())
}

private fun sameNetwork(a: InetAddress, b: InetAddress, prefix: Int): Boolean {
    fun network(x: InetAddress) = BigInteger(1, x.address).shiftRight(32 - prefix)
    return a.address.size == b.address.size && network(a) == network(b)
}

private class TurnsBound(private val own: InetAddress) : SocketFactory() {
    private val asked = AtomicInteger()

    override fun createSocket() = Socket().apply { if (asked.getAndIncrement() % 2 == 1) bind(InetSocketAddress(own, 0)) }
    override fun createSocket(host: String, port: Int) = Socket(host, port, own, 0)
    override fun createSocket(host: InetAddress, port: Int) = Socket(host, port, own, 0)
    override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int) = Socket(host, port, localHost, localPort)
    override fun createSocket(host: InetAddress, port: Int, localHost: InetAddress, localPort: Int) = Socket(host, port, localHost, localPort)
}

/** The frequency of the network the phone itself is on, or 0. */
@Suppress("DEPRECATION")
fun phoneWifiMhz(context: Context): Int = context.getSystemService(WifiManager::class.java)?.connectionInfo?.frequency?.takeIf { it > 0 } ?: 0

/**
 * Whether the phone's radio takes turns between its own network on [own] and a group on [group] MHz: two channels
 * of one band always, and of two bands on a phone that cannot use both at once. The group then misses the glasses'
 * frames whenever the radio is away, and a moving pair loses the link.
 */
fun radioTakesTurns(context: Context, own: Int, group: Int): Boolean {
    if (own <= 0 || own == group) return false
    if ((own < 3000) == (group < 3000)) return true
    return Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE || context.getSystemService(WifiManager::class.java)?.isDualBandSimultaneousSupported != true
}

private const val ALPHABET = "abcdefghijkmnopqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789"

internal fun randomPassword(): String =
    SecureRandom().let { r -> (1..20).map { ALPHABET[r.nextInt(ALPHABET.length)] }.joinToString("") }

/** A Wi-Fi Direct group this phone owns, the way the Meta app does it. The glasses only join. */
class PhoneGroup(private val context: Context, private val note: (String) -> Unit = {}) {
    /** What the glasses are told to join: ours, or Android's own when it would only make one of its own. */
    var ssid = "DIRECT-Vi-Visor"
        private set
    var passphrase: String = randomPassword()
        private set

    private val manager: WifiP2pManager? = context.getSystemService(WifiP2pManager::class.java)
    private var channel: WifiP2pManager.Channel? = null

    // The glasses look for the group on the channel they last joined it on and answer INTERNAL_ERROR for half a
    // minute before they scan further, so each group goes up where the last one was when Android allows it. The
    // phone's own network's channel comes first: there the radio never has to leave the group.
    private val prefs = context.getSharedPreferences("wifi_direct", Context.MODE_PRIVATE)

    // Radar channels the glasses did not join on when another one worked, such as 5300 and 5520 MHz (#255). Others are
    // not kept: a pair whose Wi-Fi is restarting refuses any channel for a while.
    private val shunned: Set<String> get() = prefs.getStringSet(SHUNNED_MHZ, null).orEmpty()

    /** Where the group is, in MHz. */
    private var upOn = 0

    /** The glasses joined: later groups go up here, and not on [failed], where they had not joined just before. */
    fun joined(failed: Int = 0) {
        val now = shunned - upOn.toString() + setOfNotNull(failed.takeIf { it in RADAR_MHZ && it != upOn }?.toString())
        prefs.edit().putInt(LAST_MHZ, upOn).putStringSet(SHUNNED_MHZ, now).apply()
    }

    /** The group again on another channel, after the glasses did not join on this one: the one they left, or 0 when Android has no other. */
    suspend fun elsewhere(): Int {
        val from = upOn
        remove()
        return try {
            if (create(not = from) == from) 0 else from
        } catch (unavailable: WifiUnavailable) {
            note("Wi-Fi Direct: ${unavailable.message}")
            0
        }
    }

    private fun pick(band: Int, not: Int): Int {
        val skip = shunned + not.toString()
        val known = listOf(phoneWifiMhz(context), prefs.getInt(LAST_MHZ, 0)).filter { inBand(it, band) }
        known.firstOrNull { it.toString() !in skip }?.let { return it }
        // Left to itself, Android takes the phone's own channel again.
        return if (known.isEmpty() && not == 0) 0 else OPEN_MHZ.firstOrNull { inBand(it, band) && it.toString() !in skip } ?: 0
    }

    /**
     * [band] [BAND_2GHZ] or [BAND_5GHZ] pins the group to 2.4 or 5 GHz; [BAND_AUTO] lets the phone choose. Returns the
     * frequency in MHz. A dropped channel or a group a killed run left up can make the first try fail, so a fresh
     * channel tries again, and last Android makes a group with a name and password of its own. [not] is a channel to
     * keep off.
     */
    @SuppressLint("MissingPermission")
    suspend fun create(band: Int = BAND_AUTO, not: Int = 0): Int {
        val m = manager ?: throw WifiUnavailable("this phone has no Wi-Fi Direct")
        val first = pick(band, not)
        var why = ""
        var answered = false
        for (attempt in 0 until ATTEMPTS) {
            channel?.close()
            val ch = m.initialize(context, p2pLooper) { note("Wi-Fi Direct: Android dropped the channel") }
                ?: throw WifiUnavailable("Wi-Fi Direct would not start")
            channel = ch
            val state = withTimeoutOrNull(P2P_MILLIS) { suspendCancellableCoroutine { cont -> m.requestP2pState(ch) { cont.resume(it) } } }
            note("Wi-Fi Direct try ${attempt + 1}: state ${when (state) { null -> "no answer"; WifiP2pManager.WIFI_P2P_STATE_ENABLED -> "on"; else -> "off" }}")
            if (state != null) answered = true
            if (state == WifiP2pManager.WIFI_P2P_STATE_DISABLED) {
                why = "Wi-Fi Direct is off on this phone"
                delay(RETRY_MILLIS)
                continue
            }
            // A group left up answers "removed" at once and goes a moment later; creating before it has gone fails.
            val removed = act { m.removeGroup(ch, it) }
            note("Wi-Fi Direct try ${attempt + 1}: old group ${if (removed == null) "removed" else reason(removed)}")
            if (removed == null) {
                for (i in 0 until 12) {
                    groupInfo(m, ch) ?: break
                    delay(250)
                }
            }
            val own = attempt == ATTEMPTS - 1
            val mhz = if (attempt == 0) first else 0
            val refused = if (own) act { m.createGroup(ch, it) } else act { m.createGroup(ch, config(band, mhz), it) }
            val which = if (own) "Android's own group" else "our group" + if (mhz > 0) " on $mhz MHz" else ""
            note("Wi-Fi Direct try ${attempt + 1}: $which ${if (refused == null) "accepted" else reason(refused)}")
            if (refused == null) {
                // createGroup only accepts the request; the group is up once it reports an owner.
                var up: WifiP2pGroup? = null
                for (i in 0 until 40) {
                    up = groupInfo(m, ch)?.takeIf { it.isGroupOwner }
                    if (up != null) break
                    delay(250)
                }
                when {
                    up == null -> why = "the group never came up"
                    // Android's own group takes no band, and a Live at 5 GHz crashes the glasses' Wi-Fi in seconds.
                    !inBand(up.frequency, band) -> why = "the group came up on ${up.frequency} MHz"
                    else -> {
                        if (own) {
                            ssid = up.networkName
                            passphrase = up.passphrase
                        }
                        upOn = up.frequency
                        return up.frequency
                    }
                }
                note("Wi-Fi Direct try ${attempt + 1}: $why")
            } else {
                if (refused != NO_ANSWER) answered = true
                why = reason(refused)
            }
            delay(RETRY_MILLIS)
        }
        // A group left up on the wrong band, or late, goes with the channel.
        channel?.let { ch ->
            if (answered) act { m.removeGroup(ch, it) }
            ch.close()
        }
        channel = null
        throw WifiUnavailable(
            "the phone would not create a Wi-Fi Direct group ($why)",
            if (answered) ImportProblem.Kind.WIFI_FAILED else ImportProblem.Kind.WIFI_STUCK,
        )
    }

    private suspend fun groupInfo(m: WifiP2pManager, ch: WifiP2pManager.Channel): WifiP2pGroup? =
        withTimeoutOrNull(P2P_MILLIS) { suspendCancellableCoroutine<WifiP2pGroup?> { cont -> m.requestGroupInfo(ch) { cont.resume(it) } } }

    // A frequency and a band are exclusive in the builder.
    private fun config(band: Int, mhz: Int) = WifiP2pConfig.Builder().setNetworkName(ssid).setPassphrase(passphrase).apply {
        when {
            mhz > 0 -> setGroupOperatingFrequency(mhz)
            band == BAND_2GHZ -> setGroupOperatingBand(WifiP2pConfig.GROUP_OWNER_BAND_2GHZ)
            band == BAND_5GHZ -> setGroupOperatingBand(WifiP2pConfig.GROUP_OWNER_BAND_5GHZ)
        }
    }.build()

    private fun inBand(mhz: Int, band: Int) = when (band) {
        BAND_2GHZ -> mhz in 2400..2500
        BAND_5GHZ -> mhz in 4900..5900
        else -> mhz > 0
    }

    suspend fun remove() {
        val m = manager ?: return
        val ch = channel ?: return
        act { m.removeGroup(ch, it) }
        ch.close()
        channel = null
    }

    private companion object {
        const val ATTEMPTS = 3
        const val RETRY_MILLIS = 1_000L
        const val LAST_MHZ = "last_mhz"
        const val SHUNNED_MHZ = "shunned_mhz"
        val RADAR_MHZ = 5250..5730

        // 5 GHz channels no radar shares.
        val OPEN_MHZ = listOf(5180, 5220)

        fun reason(code: Int) = when (code) {
            NO_ANSWER -> "Android did not answer"
            WifiP2pManager.P2P_UNSUPPORTED -> "unsupported"
            WifiP2pManager.BUSY -> "busy"
            WifiP2pManager.ERROR -> "internal error"
            else -> "error $code"
        }
    }
}

/** Wi-Fi Direct answers on a thread of its own, so nothing on the main thread can hold them up. */
private val p2pLooper: Looper by lazy { HandlerThread("visor-p2p").apply { start() }.looper }

/** A WifiP2pManager call: null on success, else its failure reason; NO_ANSWER past P2P_MILLIS, since a dropped channel never calls back. */
private suspend fun act(call: (WifiP2pManager.ActionListener) -> Unit): Int? {
    val answer = withTimeoutOrNull(P2P_MILLIS) {
        suspendCancellableCoroutine<Int> { cont ->
            call(
                object : WifiP2pManager.ActionListener {
                    override fun onSuccess() = cont.resume(SUCCESS)
                    override fun onFailure(reason: Int) = cont.resume(reason)
                },
            )
        }
    } ?: return NO_ANSWER
    return answer.takeIf { it != SUCCESS }
}

private const val SUCCESS = Int.MIN_VALUE
private const val P2P_MILLIS = 8_000L
private const val NO_ANSWER = -1

/** The import's network on Android: a Wi-Fi Direct group this phone owns, which the glasses join as an access point. */
class PhoneGroupNetwork(private val context: Context, private val connection: GlassesConnection) : ImportNetwork {

    /** What Android has granted that Wi-Fi Direct and the session over it can need, for the event log. */
    override fun state(): String {
        val wanted = listOf(
            "NEARBY_WIFI_DEVICES", "ACCESS_LOCAL_NETWORK", "ACCESS_FINE_LOCATION", "BLUETOOTH_CONNECT",
        )
        val states = wanted.joinToString(", ") { name ->
            val granted = context.checkSelfPermission("android.permission.$name") == PackageManager.PERMISSION_GRANTED
            "$name ${if (granted) "yes" else "NO"}"
        }
        return "Android ${Build.VERSION.SDK_INT}, Wi-Fi ${if (wifiIsOn(context)) "on" else "off"}: $states"
    }

    override fun blocked(): ImportNetwork.Blocked? = when {
        !wifiIsOn(context) -> ImportNetwork.Blocked(ImportProblem.Kind.WIFI_OFF, "Turn on Wi-Fi first: media comes over Wi-Fi Direct")
        !wifiDirectAllowed(context) -> ImportNetwork.Blocked(ImportProblem.Kind.NOT_ALLOWED, "Allow Wi-Fi Direct first")
        else -> null
    }

    override fun open(say: (String) -> Unit): ImportNetwork.Path = object : ImportNetwork.Path {
        private val group = PhoneGroup(context, say)

        override suspend fun prepare() {
            say("Starting Wi-Fi Direct")
            group.create()
        }

        override suspend fun join(before: suspend (DataXConnection) -> Unit): GlassesLink.Wifi {
            say("Asking the glasses to join ${group.ssid}")
            var result = ask(before)
            var failed = 0
            if (!result.ok && result.retryable) {
                say("The glasses could not join Wi-Fi Direct (${result.statusName}): trying another channel")
                failed = group.elsewhere()
                // What the import wants was asked for with the first join.
                if (failed > 0) result = ask {}
            }
            if (!result.ok) throw WifiUnavailable("the glasses could not join Wi-Fi Direct (${result.statusName})", ImportProblem.Kind.GLASSES_DID_NOT_JOIN)
            group.joined(failed)
            say("The glasses joined at ${result.address}")
            val address = checkNotNull(result.address)
            return GlassesLink.Wifi(address, result.port, pastVpn(context, address))
        }

        private suspend fun ask(before: suspend (DataXConnection) -> Unit): JoinResult =
            joinGlasses(connection, group.ssid, group.passphrase, timeoutMs = JOIN_TIMEOUT_MILLIS, before = before)
                ?: throw WifiUnavailable("the glasses did not answer the Wi-Fi join", ImportProblem.Kind.GLASSES_DID_NOT_JOIN)

        override suspend fun leave() = group.remove()
    }

    private companion object {
        const val JOIN_TIMEOUT_MILLIS = 45_000L
    }
}
