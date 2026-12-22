package com.macedonga.visor.home

import com.macedonga.visor.core.connection.Battery
import com.macedonga.visor.core.connection.CaseBattery
import com.macedonga.visor.core.connection.GlassesState
import com.macedonga.visor.core.connection.HINGE_CLOSED
import com.macedonga.visor.core.design.Mood
import com.macedonga.visor.core.session.LinkState
import kotlinx.coroutines.flow.StateFlow

/** The glasses' batteries as last read, for when they are out of reach. */
data class LastBattery(val glasses: Int, val case: Int?, val at: Long)

/** How the glasses were the last time they said: folded, docked in the case. Their sleep looks like silence. */
data class LastPosture(val folded: Boolean, val inCase: Boolean)

/** Not talking to the phone now: out of reach, still looking, asleep or docked. */
private val Mood.away: Boolean get() = this == Mood.FAR || this == Mood.ABSENT || this == Mood.SEARCHING || this == Mood.ASLEEP || this == Mood.IN_CASE

/** The batteries a status line shows; [here] when they are live. */
class ShownBattery(val here: Boolean, val glasses: Int?, val case: Int?)

fun shownBattery(mood: Mood, live: Battery?, liveCase: Int?, remembered: LastBattery?): ShownBattery {
    val here = live != null && !mood.away
    // Asleep or docked, the last percentage is still close to true; out of reach or still looking, it would mislead.
    val keep = mood == Mood.ASLEEP || mood == Mood.IN_CASE || !mood.away
    return ShownBattery(
        here = here,
        glasses = if (here) live.percent.toInt() else remembered?.glasses?.takeIf { keep },
        case = if (here) liveCase ?: remembered?.case else remembered?.case?.takeIf { keep },
    )
}

/** The word for a pair that has gone quiet, from how it last was. */
fun restingMood(posture: LastPosture, nearby: Boolean): Mood = when {
    posture.inCase -> Mood.IN_CASE
    posture.folded || nearby -> Mood.ASLEEP
    else -> Mood.FAR
}

/** What the glasses report besides their battery, live or as last read. */
data class GlassesFacts(val freeMb: Long? = null, val volume: Int? = null, val temperatureC: Double? = null)

/** The case's charge in percent, from its level on the glasses' own scale when no percent came; known with the case away too. */
fun CaseBattery.levelPercent(): Int? = when {
    !known || scale <= 0 -> null
    else -> percent ?: (level * 100L / scale).toInt()
}

/** One pair as last heard from: batteries, how it sat, the home's numbers, and the name it gave itself. */
data class PairSeen(
    val glasses: Int? = null,
    val case: Int? = null,
    // The case was on its charger at that reading.
    val caseCharging: Boolean = false,
    val at: Long = 0,
    val folded: Boolean = false,
    val inCase: Boolean = false,
    val freeMb: Long? = null,
    val volume: Int? = null,
    val temperatureC: Double? = null,
    val name: String? = null,
    // Named here while away: the glasses take the name when they are next connected.
    val nameToSend: Boolean = false,
    // The model, from the build the glasses last gave: what the app shows for this pair while it is away.
    val product: Int? = null,
) {
    val battery: LastBattery? get() = glasses?.let { LastBattery(it, case, at) }
    val posture: LastPosture get() = LastPosture(folded, inCase)
    val facts: GlassesFacts get() = GlassesFacts(freeMb, volume, temperatureC)
}

/**
 * What [state] adds to a pair's last readings at [now]. [heldVolume] is the phone's own volume for the glasses, for
 * until they report theirs.
 */
fun PairSeen.heard(state: GlassesState, now: Long, heldVolume: Int? = null): PairSeen {
    val device = state.device ?: return this
    val battery = device.battery
    var seen = this
    if (battery != null) {
        // With no new case reading, one taken while it charged is out of date.
        val case = device.case?.levelPercent()
        seen = seen.copy(
            glasses = battery.percent.toInt(), at = now,
            case = case ?: this.case.takeUnless { caseCharging },
            caseCharging = case != null && device.case?.charging == true,
        )
    }
    // The case's "present" only says the case is known; charging folded is what says they sit in it.
    if (state.link == LinkState.READY) {
        val inCase = battery?.charging?.let { it && device.hinge != "OPEN" }
        seen = seen.copy(folded = device.hinge?.let { it == HINGE_CLOSED } ?: folded, inCase = inCase ?: this.inCase)
    }
    // A volume the glasses have not reported comes as -1: until they do, the one the phone holds for them.
    return seen.copy(
        freeMb = device.storage?.freeMb?.takeIf { it >= 0 } ?: freeMb,
        volume = device.volume?.percent?.toInt()?.takeIf { it in 0..100 } ?: heldVolume ?: volume,
        temperatureC = battery?.temperatureC?.takeIf { it > -40 && it < 100 } ?: temperatureC,
    )
}

/** How each pair was when last heard from, as the screens read it. */
interface SeenBook {
    /** Every pair heard from, by serial. */
    val seen: StateFlow<Map<String, PairSeen>>

    /** The pair Visor is for: its batteries, how it sat and its model, as last read. */
    val battery: StateFlow<LastBattery?>
    val posture: StateFlow<LastPosture>
    val product: StateFlow<Int?>

    /** Call [serial] [name]: the glasses take it at once when they are here, else when they are next connected. */
    fun rename(serial: String, name: String)
}

/** The longest name a pair takes. */
const val PAIR_NAME_MAX = 40

/** The glasses' setting that holds the name. */
const val PAIR_NAME_KEY = "device_custom_name"
