package com.macedonga.visor.computers

import com.macedonga.visor.core.connection.GlassesState
import com.macedonga.visor.core.design.Mood
import com.macedonga.visor.core.link.HomeState
import com.macedonga.visor.core.link.SeenPair
import com.macedonga.visor.core.session.LinkState
import com.macedonga.visor.home.LastBattery
import com.macedonga.visor.home.LastPosture
import com.macedonga.visor.home.SeenBook
import com.macedonga.visor.home.levelPercent
import com.macedonga.visor.home.restingMood
import com.macedonga.visor.home.shownBattery
import com.macedonga.visor.stage.closedOf
import com.macedonga.visor.stage.moodOf
import kotlin.concurrent.Volatile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withTimeoutOrNull

/** The home's word and numbers for the pair, as a widget, a tile and a computer show them. */
data class PairGlance(
    val mood: Mood,
    /** Connected, so the numbers are live. */
    val here: Boolean,
    val glasses: Int?,
    val charging: Boolean,
    val case: Int?,
)

/** The home's word for the pair from its link. Once a try has gone unanswered the reconnect ladder flips between trying and failing; like the home, it keeps one word. */
class Glancer {
    @Volatile
    private var unanswered = false

    /** A tap asked for a fresh try: the next attempt shows as searching again. */
    fun retrying() {
        unanswered = false
    }

    fun glance(
        state: GlassesState,
        running: Boolean,
        battery: LastBattery?,
        posture: LastPosture,
        nearby: Boolean,
        liveOn: Boolean,
        importing: Boolean,
        paired: Boolean?,
    ): PairGlance {
        // A stopped connection keeps its last state; only a running one is still talking to the glasses.
        val ready = running && state.link == LinkState.READY
        if (ready) unanswered = false
        else if (state.failure != null || state.link == LinkState.LOST) unanswered = true
        val trying = running && state.target != null && !unanswered && state.link != LinkState.DISCONNECTED
        val mood = when {
            paired == false -> Mood.ABSENT
            importing -> Mood.IMPORTING
            liveOn && !ready -> Mood.RECORDING
            ready -> moodOf(state, liveOn)
            trying -> Mood.SEARCHING
            else -> restingMood(posture, nearby)
        }
        val shown = shownBattery(mood, state.device?.battery?.takeIf { ready }, state.device?.case?.levelPercent(), battery)
        return PairGlance(
            mood = mood,
            here = shown.here,
            glasses = shown.glasses,
            // Docked, they charge as far as anyone can tell from the last thing they said.
            charging = if (shown.here) state.device?.battery?.charging == true else mood == Mood.IN_CASE,
            case = shown.case,
        )
    }
}

/** What the Home says of the glasses, for a computer that says the same: the mood, the fold, the batteries and each pair's last readings. */
fun homeStates(
    glance: Flow<PairGlance>,
    glasses: StateFlow<GlassesState>,
    importing: StateFlow<Boolean>,
    seen: SeenBook,
    pair: StateFlow<String?>,
    scope: CoroutineScope,
): StateFlow<HomeState> {
    // An import stops Bluetooth on purpose: until it is back the glasses still count as here, as on the Home.
    val settling: Flow<Boolean> = channelFlow {
        var imported = false
        send(false)
        importing.collectLatest { on ->
            if (on) {
                imported = true
                send(false)
            } else if (imported) {
                send(true)
                withTimeoutOrNull(SETTLE_MS) { glasses.first { it.link == LinkState.READY } }
                send(false)
            }
        }
        awaitClose()
    }
    val pairNow: Flow<HomeState> = combine(glance, glasses, seen.posture, seen.battery, settling) { glimpse, state, posture, battery, settling ->
        val held = settling && state.link != LinkState.READY && glimpse.mood != Mood.ABSENT && glimpse.mood != Mood.IMPORTING
        val mood = if (held) Mood.CONNECTED else glimpse.mood
        // The glimpse's batteries are for its own mood: a pair that is only searching shows none.
        val shown = if (held) shownBattery(mood, null, state.device?.case?.levelPercent(), battery) else null
        HomeState(
            mood = mood.name.lowercase(),
            closed = closedOf(state, mood, posture.folded),
            battery = if (shown != null) shown.glasses else glimpse.glasses,
            case = if (shown != null) shown.case else glimpse.case,
            live = glimpse.here,
            charging = glimpse.here && state.device?.battery?.charging == true,
            caseCharging = glimpse.here && state.device?.case?.charging == true,
        )
    }
    return combine(pairNow, seen.seen, pair) { home, all, current ->
        val facts = current?.let(all::get)
        home.copy(
            freeMb = facts?.freeMb,
            volume = facts?.volume,
            temperature = facts?.temperatureC,
            pairs = all.map { (serial, it) -> SeenPair(serial, it.folded, it.inCase, it.freeMb, it.volume, it.temperatureC) }.sortedBy { it.serial },
        )
    }.distinctUntilChanged().stateIn(scope, SharingStarted.Eagerly, HomeState(Mood.FAR.name.lowercase()))
}

private const val SETTLE_MS = 25_000L
