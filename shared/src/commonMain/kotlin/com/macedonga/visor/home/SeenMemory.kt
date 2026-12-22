package com.macedonga.visor.home

import com.macedonga.visor.core.session.LinkState
import com.macedonga.visor.core.settings.SettingsBook
import com.macedonga.visor.core.connection.GlassesState
import com.macedonga.visor.core.connection.productId
import com.macedonga.visor.ui.nowMillis
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** Where what the pairs last said is kept across launches: one line of text for each serial. */
interface SeenKept {
    fun all(): Map<String, String>
    fun put(serial: String, text: String)
}

/**
 * What each pair last said, read from [kept] at launch and written back as it changes. With [settings] a pair takes a
 * name: the glasses keep it as a setting.
 */
class SeenMemory(
    scope: CoroutineScope,
    private val state: StateFlow<GlassesState>,
    pair: StateFlow<String?>,
    private val kept: SeenKept? = null,
    private val settings: SettingsBook? = null,
) : SeenBook {
    private val all = MutableStateFlow(kept?.all().orEmpty().mapNotNull { (serial, text) -> decodeSeen(text)?.let { serial to it } }.toMap())
    private val savedAt = mutableMapOf<String, Long>()
    override val seen: StateFlow<Map<String, PairSeen>> = all

    private val current = combine(pair, all) { serial, seen -> serial?.let(seen::get) }
    override val battery: StateFlow<LastBattery?> = current.map { it?.battery }.distinctUntilChanged().stateIn(scope, SharingStarted.Eagerly, null)
    override val posture: StateFlow<LastPosture> =
        current.map { it?.posture ?: LastPosture(false, false) }.distinctUntilChanged().stateIn(scope, SharingStarted.Eagerly, LastPosture(false, false))
    override val product: StateFlow<Int?> = current.map { it?.product }.distinctUntilChanged().stateIn(scope, SharingStarted.Eagerly, null)

    init {
        scope.launch {
            state.collect { now ->
                val serial = now.target?.serial ?: return@collect
                change(serial) { was -> was.heard(now, nowMillis()).let { it.copy(product = productId(now.info?.build) ?: it.product) } }
            }
        }
        // The glasses' own name, unless one given here is still on its way to them.
        if (settings != null) scope.launch {
            settings.state.map { Triple(it.pair, it.readAt != null, it.stored[PAIR_NAME_KEY]) }.distinctUntilChanged().collect { (serial, wasRead, stored) ->
                if (serial == null || !wasRead) return@collect
                val mine = all.value[serial]?.takeIf { it.nameToSend }?.name
                when {
                    mine == null -> change(serial) { it.copy(name = stored?.takeIf { n -> n.isNotBlank() }) }
                    stored == mine -> change(serial) { it.copy(nameToSend = false) }
                    else -> settings.write(PAIR_NAME_KEY, mine)
                }
            }
        }
    }

    override fun rename(serial: String, name: String) {
        settings ?: return
        val here = state.value.let { it.target?.serial == serial && it.link == LinkState.READY } && settings.state.value.pair == serial
        val sent = here && settings.write(PAIR_NAME_KEY, name)
        change(serial) { it.copy(name = name, nameToSend = !sent) }
    }

    /** A pair forgotten: what it last said goes too. */
    fun forget(serial: String) {
        all.update { it - serial }
        savedAt.remove(serial)
    }

    // The link and the name both write here.
    private fun change(serial: String, how: (PairSeen) -> PairSeen) {
        var was = PairSeen()
        var now = was
        all.update { seen ->
            was = seen[serial] ?: PairSeen()
            now = how(was)
            if (now == was) seen else seen + (serial to now)
        }
        if (now == was) return
        // Every reading moves the time; the file follows only a change, or a minute.
        if (now.copy(at = 0) != was.copy(at = 0) || now.at - (savedAt[serial] ?: 0) > SAVE_EVERY_MS) {
            savedAt[serial] = now.at
            kept?.put(serial, now.encoded())
        }
    }
}

private const val SAVE_EVERY_MS = 60_000L

/** A pair's readings as one line of JSON, under the names the Android app keeps them by. */
fun PairSeen.encoded(): String = buildJsonObject {
    glasses?.let { put("glasses", it) }
    case?.let { put("case", it) }
    if (caseCharging) put("case_charging", true)
    put("at", at)
    put("folded", folded)
    put("in_case", inCase)
    freeMb?.let { put("free_mb", it) }
    volume?.let { put("volume", it) }
    temperatureC?.let { put("temperature", it) }
    name?.let { put("name", it) }
    if (nameToSend) put("name_to_send", true)
    product?.let { put("product", it) }
}.toString()

fun decodeSeen(text: String): PairSeen? = runCatching {
    val o = Json.parseToJsonElement(text).jsonObject
    PairSeen(
        glasses = o["glasses"]?.jsonPrimitive?.intOrNull?.takeIf { it >= 0 },
        case = o["case"]?.jsonPrimitive?.intOrNull?.takeIf { it >= 0 },
        caseCharging = o["case_charging"]?.jsonPrimitive?.booleanOrNull == true,
        at = o["at"]?.jsonPrimitive?.longOrNull ?: 0,
        folded = o["folded"]?.jsonPrimitive?.booleanOrNull == true,
        inCase = o["in_case"]?.jsonPrimitive?.booleanOrNull == true,
        freeMb = o["free_mb"]?.jsonPrimitive?.longOrNull?.takeIf { it >= 0 },
        volume = o["volume"]?.jsonPrimitive?.intOrNull?.takeIf { it in 0..100 },
        temperatureC = o["temperature"]?.jsonPrimitive?.doubleOrNull,
        name = o["name"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotEmpty() },
        nameToSend = o["name_to_send"]?.jsonPrimitive?.booleanOrNull == true,
        product = o["product"]?.jsonPrimitive?.intOrNull?.takeIf { it >= 0 },
    )
}.getOrNull()
