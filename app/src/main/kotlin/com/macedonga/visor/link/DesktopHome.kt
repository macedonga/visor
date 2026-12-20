package com.macedonga.visor.link

import com.macedonga.visor.core.connection.GlassesConnection
import com.macedonga.visor.core.design.Mood
import com.macedonga.visor.core.link.HomeState
import com.macedonga.visor.core.link.SeenPair
import com.macedonga.visor.core.media.MediaImport
import com.macedonga.visor.core.session.LinkState
import com.macedonga.visor.home.LastSeen
import com.macedonga.visor.home.levelPercent
import com.macedonga.visor.home.shownBattery
import com.macedonga.visor.outside.Outside
import com.macedonga.visor.stage.closedOf
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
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

/** What the Home says of the glasses, for a computer that says the same: the mood, the fold and the batteries. */
@Singleton
class DesktopHome @Inject constructor(
    outside: Outside,
    private val connection: GlassesConnection,
    private val media: MediaImport,
    private val lastSeen: LastSeen,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    // An import stops Bluetooth on purpose: until it is back the glasses still count as here, as on the Home.
    private val settling: Flow<Boolean> = channelFlow {
        var imported = false
        send(false)
        media.importing.collectLatest { on ->
            if (on) {
                imported = true
                send(false)
            } else if (imported) {
                send(true)
                withTimeoutOrNull(SETTLE_MS) { connection.state.first { it.link == LinkState.READY } }
                send(false)
            }
        }
        awaitClose()
    }

    private val pair: Flow<HomeState> = combine(outside.glimpse, connection.state, lastSeen.posture, lastSeen.battery, settling) { glimpse, state, posture, battery, settling ->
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

    val state: StateFlow<HomeState> = combine(pair, lastSeen.seen, connection.pair) { home, seen, current ->
        val facts = current?.let(seen::get)
        home.copy(
            freeMb = facts?.freeMb,
            volume = facts?.volume,
            temperature = facts?.temperatureC,
            pairs = seen.map { (serial, it) -> SeenPair(serial, it.folded, it.inCase, it.freeMb, it.volume, it.temperatureC) }.sortedBy { it.serial },
        )
    }.distinctUntilChanged().stateIn(scope, SharingStarted.Eagerly, HomeState(Mood.FAR.name.lowercase()))

    private companion object {
        const val SETTLE_MS = 25_000L
    }
}
