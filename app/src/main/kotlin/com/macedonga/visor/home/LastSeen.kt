package com.macedonga.visor.home

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import com.macedonga.visor.core.connection.GlassesConnection
import com.macedonga.visor.core.connection.GlassesLink
import com.macedonga.visor.core.connection.GlassesState
import com.macedonga.visor.core.connection.productId
import com.macedonga.visor.core.media.LivePhase
import com.macedonga.visor.core.media.LiveStream
import com.macedonga.visor.core.session.LinkState
import com.macedonga.visor.core.settings.GlassesSettings
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.json.JSONObject

/** How each pair was when last heard from, kept across launches; one per process, written by the service, read by every screen. */
@Singleton
class LastSeen @Inject constructor(
    @ApplicationContext private val context: Context,
    private val connection: GlassesConnection,
    private val settings: GlassesSettings,
    live: LiveStream,
) : SeenBook {
    private val prefs = context.getSharedPreferences("pairs_seen", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val savedAt = mutableMapOf<String, Long>()
    private val _seen = MutableStateFlow(prefs.all.mapNotNull { (serial, text) -> (text as? String)?.let(::decode)?.let { serial to it } }.toMap())

    /** Every pair heard from, by serial. */
    override val seen: StateFlow<Map<String, PairSeen>> = _seen.asStateFlow()

    private val current = combine(connection.pair, _seen) { serial, all -> serial?.let(all::get) }
    override val battery: StateFlow<LastBattery?> = current.map { it?.battery }.distinctUntilChanged().stateIn(scope, SharingStarted.Eagerly, null)
    override val posture: StateFlow<LastPosture> =
        current.map { it?.posture ?: LastPosture(false, false) }.distinctUntilChanged().stateIn(scope, SharingStarted.Eagerly, LastPosture(false, false))

    /** The selected pair's model, connected or not; null until it has once said. */
    override val product: StateFlow<Int?> = current.map { it?.product }.distinctUntilChanged().stateIn(scope, SharingStarted.Eagerly, null)

    init {
        // The pair Visor is for has its readings from the start.
        scope.launch { connection.pair.filterNotNull().collect { serial -> if (serial !in _seen.value) update(serial) { it } } }
        scope.launch { connection.state.collect(::record) }
        // The glasses' own name, unless one given here is still on its way to them.
        scope.launch {
            settings.state.map { Triple(it.pair, it.readAt != null, it.stored[NAME_KEY]) }.distinctUntilChanged().collect { (serial, wasRead, stored) ->
                if (serial == null || !wasRead) return@collect
                val mine = _seen.value[serial]?.takeIf { it.nameToSend }?.name
                when {
                    mine == null -> {
                        update(serial) { it.copy(name = stored?.takeIf { n -> n.isNotBlank() && n != LEFTOVER_NAME }) }
                        // A test write's leftover name is cleared.
                        if (stored == LEFTOVER_NAME) settings.writeQuietly(NAME_KEY, "")
                    }
                    stored == mine -> update(serial) { it.copy(nameToSend = false) }
                    else -> settings.write(NAME_KEY, mine)
                }
            }
        }
        // The glasses stream only open and out of the case, so a running Live says how they sit.
        scope.launch {
            live.status.collect { status ->
                val serial = connection.pair.value
                if (status.phase == LivePhase.RUNNING && serial != null) update(serial) { it.copy(folded = false, inCase = false) }
            }
        }
    }

    /** Keep what [state] says about its pair: the connection's own, or a quick look at another pair. */
    fun record(state: GlassesState) {
        val target = state.target ?: return
        productId(state.info?.build)?.let { id -> if (_seen.value[target.serial]?.product != id) update(target.serial) { it.copy(product = id) } }
        state.device ?: return
        update(target.serial) { it.heard(state, System.currentTimeMillis(), heldVolume(context, (target.link as? GlassesLink.Bluetooth)?.address)) }
    }

    /** Call [serial] [name]: the glasses take it at once when they are here, else when they are next connected. */
    override fun rename(serial: String, name: String) {
        val here = connection.state.value.let { it.target?.serial == serial && it.link == LinkState.READY } && settings.state.value.pair == serial
        val sent = here && settings.write(NAME_KEY, name)
        update(serial) { it.copy(name = name, nameToSend = !sent) }
    }

    /** Hold [seen] for [serial] in memory only: a debug build's demo pair. */
    @Synchronized
    fun keep(serial: String, seen: PairSeen) {
        _seen.value = _seen.value + (serial to seen)
    }

    /** A pair forgotten: what it last said goes too. */
    @Synchronized
    fun forget(serial: String) {
        _seen.value = _seen.value - serial
        savedAt.remove(serial)
        prefs.edit().remove(serial).apply()
    }

    // The connection, a quick look and the name all write here, from their own threads.
    @Synchronized
    private fun update(serial: String, change: (PairSeen) -> PairSeen) {
        val was = _seen.value[serial] ?: migrated()
        val now = change(was)
        if (now == _seen.value[serial]) return
        _seen.value = _seen.value + (serial to now)
        // Every reading moves the time; the file follows only a change, or a minute.
        if (now.copy(at = 0) != was.copy(at = 0) || now.at - (savedAt[serial] ?: 0) > SAVE_EVERY_MS) {
            savedAt[serial] = now.at
            prefs.edit().putString(serial, encode(now)).apply()
        }
    }

    /** The single-pair readings the "home" file held, moved to the first pair heard from. */
    private fun migrated(): PairSeen {
        val home = context.getSharedPreferences(HOME_PREFS, Context.MODE_PRIVATE)
        if (!home.contains("glasses") && !home.contains("folded") && !home.contains("free_mb")) return PairSeen()
        val old = PairSeen(
            glasses = home.getInt("glasses", -1).takeIf { it >= 0 },
            case = home.getInt("case", -1).takeIf { it >= 0 },
            at = home.getLong("at", 0),
            folded = home.getBoolean("folded", false),
            inCase = home.getBoolean("in_case", false),
            freeMb = home.getLong("free_mb", -1).takeIf { it >= 0 },
            volume = home.getInt("volume", -1).takeIf { it in 0..100 },
            temperatureC = home.getFloat("temperature", Float.NaN).takeIf { !it.isNaN() }?.toDouble(),
        )
        home.edit().remove("glasses").remove("case").remove("at").remove("folded").remove("in_case")
            .remove("free_mb").remove("volume").remove("temperature").apply()
        return old
    }

    private fun encode(s: PairSeen): String = JSONObject().apply {
        s.glasses?.let { put("glasses", it) }
        s.case?.let { put("case", it) }
        if (s.caseCharging) put("case_charging", true)
        put("at", s.at)
        put("folded", s.folded)
        put("in_case", s.inCase)
        s.freeMb?.let { put("free_mb", it) }
        s.volume?.let { put("volume", it) }
        s.temperatureC?.let { put("temperature", it) }
        s.name?.let { put("name", it) }
        if (s.nameToSend) put("name_to_send", true)
        s.product?.let { put("product", it) }
    }.toString()

    private fun decode(text: String): PairSeen? = runCatching {
        val o = JSONObject(text)
        PairSeen(
            glasses = o.optInt("glasses", -1).takeIf { it >= 0 },
            case = o.optInt("case", -1).takeIf { it >= 0 },
            caseCharging = o.optBoolean("case_charging"),
            at = o.optLong("at", 0),
            folded = o.optBoolean("folded"),
            inCase = o.optBoolean("in_case"),
            freeMb = o.optLong("free_mb", -1).takeIf { it >= 0 },
            volume = o.optInt("volume", -1).takeIf { it in 0..100 },
            temperatureC = o.optDouble("temperature").takeIf { !it.isNaN() },
            name = o.optString("name").takeIf { it.isNotEmpty() },
            nameToSend = o.optBoolean("name_to_send"),
            product = o.optInt("product", -1).takeIf { it >= 0 },
        )
    }.getOrNull()

    companion object {
        const val NAME_KEY = PAIR_NAME_KEY
        const val LEFTOVER_NAME = "VisorTest"
        const val NAME_MAX = PAIR_NAME_MAX
        private const val SAVE_EVERY_MS = 60_000L
        private const val HOME_PREFS = "home"
    }
}

/** The phone's media volume in percent while media plays to the glasses at [address] (AVRCP absolute volume), else null. */
private fun heldVolume(context: Context, address: String?): Int? {
    address ?: return null
    val audio = context.getSystemService(AudioManager::class.java) ?: return null
    val route = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        audio.getAudioDevicesForAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build())
    } else {
        audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList()
    }
    val glasses = route.any { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP && it.address.equals(address, ignoreCase = true) }
    val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
    if (!glasses || max <= 0) return null
    return audio.getStreamVolume(AudioManager.STREAM_MUSIC) * 100 / max
}
