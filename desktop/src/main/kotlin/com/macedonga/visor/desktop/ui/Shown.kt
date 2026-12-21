package com.macedonga.visor.desktop.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import com.macedonga.visor.core.design.Mood
import com.macedonga.visor.core.link.LinkState
import com.macedonga.visor.desktop.App
import com.macedonga.visor.desktop.T
import com.macedonga.visor.desktop.WRITTEN
import com.macedonga.visor.desktop.fill
import com.macedonga.visor.kit.protocol.GlassesPair
import com.macedonga.visor.kit.protocol.Link
import kotlinx.coroutines.delay

/**
 * One pair as the Home and the rail show it: the pair in use as the phone's Home has it now, another pair as the
 * phone last heard from it.
 */
class Shown(
    val pair: GlassesPair?,
    /** Not the pair the phone connects to: it can be asked for. */
    val other: Boolean,
    val mood: Mood,
    val closed: Boolean,
    /** Read now, not remembered. */
    val live: Boolean,
    val battery: Int?,
    val case: Int?,
    /** The batteries as last read, also while the phone is away. */
    val lastBattery: Int?,
    val lastCase: Int?,
    val charging: Boolean,
    val caseCharging: Boolean,
    val freeMb: Long?,
    val volume: Int?,
    val temperature: Double?,
    /** When the phone last heard from a pair that is not in use. */
    val seen: Long?,
    val name: String,
)

/** [serial]'s pair, or the pair in use for null or a serial the phone no longer knows. */
@Composable
fun shown(app: App, serial: String?): Shown {
    val state by app.phone.state.collectAsState()
    val status by app.phone.status.collectAsState()
    val home by app.phone.home.collectAsState()
    val pairs by app.phone.pairs.collectAsState()
    val online = state is LinkState.Connected
    val active = pairs.firstOrNull { it.serial == status?.serial } ?: pairs.firstOrNull { it.active }
    val pair = serial?.let { s -> pairs.firstOrNull { it.serial == s } } ?: active
    val seen = home?.pairs?.firstOrNull { it.serial == pair?.serial }
    if (pair != null && active != null && pair.serial != active.serial) {
        // As on the phone: a pair that is not connected sits as it was left.
        val mood = when {
            seen?.inCase == true -> Mood.IN_CASE
            seen?.folded == true -> Mood.ASLEEP
            else -> Mood.FAR
        }
        return Shown(
            pair, other = true, mood, closed = true, live = false, pair.battery, pair.caseBattery, pair.battery, pair.caseBattery, charging = false, caseCharging = false,
            seen?.freeMb, seen?.volume, seen?.temperature, pair.lastSeen, pairName(pair.name, pair.look),
        )
    }
    val mood = moodOf(state, status, home)
    val there = online && status?.link == Link.CONNECTED
    val h = home
    return Shown(
        pair,
        other = false,
        mood,
        // The phone's Home says how the pair shows and which batteries it reads; an older phone leaves that to the glasses.
        closed = !online || (h?.closed ?: !(there && status?.folded != true)),
        live = online && (h?.live ?: there),
        battery = if (!online) null else if (h != null) h.battery else status?.battery?.takeIf { there },
        case = if (!online) null else if (h != null) h.case else status?.caseBattery?.takeIf { there },
        lastBattery = h?.battery ?: status?.battery,
        lastCase = h?.case ?: status?.caseBattery,
        charging = online && (h?.charging ?: (there && status?.charging == true)),
        caseCharging = online && h?.caseCharging == true,
        freeMb = h?.freeMb ?: seen?.freeMb,
        volume = h?.volume ?: seen?.volume,
        temperature = h?.temperature ?: seen?.temperature,
        seen = null,
        name = pairName(pair?.name ?: status?.name, pair?.look),
    )
}

/** The clock, for words that age: it moves twice a minute. */
@Composable
fun rememberNow(): Long {
    val now by produceState(System.currentTimeMillis()) {
        while (true) {
            delay(30_000)
            value = System.currentTimeMillis()
        }
    }
    return now
}

/** How long ago, in one short unit, as the phone says it. */
@Composable
fun ago(at: Long): String {
    val minutes = ((rememberNow() - at) / 60_000).coerceAtLeast(0)
    return when {
        minutes < 1 -> T.agoNow
        minutes < 60 -> T.agoMinutes.fill(minutes)
        minutes < 2 * 60 -> T.agoHour
        minutes < 24 * 60 -> T.agoHours.fill(minutes / 60)
        minutes < 2 * 24 * 60 -> T.agoDay
        else -> T.agoDays.fill(minutes / (24 * 60))
    }
}

/** A temperature the way this computer's country writes it. */
fun temperatureWords(celsius: Double): String =
    if (WRITTEN.country in FAHRENHEIT) "%.0f°F".format(WRITTEN, celsius * 9 / 5 + 32) else "%.0f\u00A0°C".format(WRITTEN, celsius)

private val FAHRENHEIT = setOf("US", "BS", "BZ", "KY", "PW", "LR")
