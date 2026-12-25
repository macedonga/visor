@file:OptIn(ExperimentalCoroutinesApi::class)

package com.macedonga.visor.features

import com.macedonga.visor.core.assistant.Assistant
import com.macedonga.visor.core.assistant.AssistantPhase
import com.macedonga.visor.core.assistant.Hearing
import com.macedonga.visor.core.assistant.HearingCause
import com.macedonga.visor.core.assistant.HearingMode
import com.macedonga.visor.core.assistant.HearingRefusal
import com.macedonga.visor.core.assistant.HearingRun
import com.macedonga.visor.core.assistant.LiveAiPhase
import com.macedonga.visor.core.connection.GlassesState
import com.macedonga.visor.core.protocol.currentTimeMillis
import com.macedonga.visor.core.session.LinkState
import kotlin.concurrent.Volatile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.launch

/**
 * With the switch on ([wanted]), conversation focus [start]s a few seconds after the glasses report DON, once per
 * wearing (#137). A reconnect shorter than [SHORT_GAP_MS] while worn is the same wearing; after a longer one a DON
 * counts again. Focus already on or paused, as reported since the link came back, is left alone.
 */
fun keepFocusOnWear(scope: CoroutineScope, glasses: StateFlow<GlassesState>, hearing: Hearing, wanted: () -> Boolean, start: () -> Unit, log: (String) -> Unit) {
    scope.launch {
        var was: Boolean? = null
        var downAt = 0L
        var upAt = 0L
        glasses.map { if (it.link == LinkState.READY) it.device?.worn else null }.distinctUntilChanged().collectLatest { worn ->
            val now = currentTimeMillis()
            if (worn == null) {
                if (downAt == 0L) downAt = now
                return@collectLatest
            }
            val longGap = downAt != 0L && now - downAt > SHORT_GAP_MS
            if (downAt != 0L) upAt = now
            downAt = 0L
            val putOn = worn && (was != true || longGap)
            was = worn
            if (!putOn || !wanted()) return@collectLatest
            // Taken off or dropped within this time, it was an adjustment: the next value cancels the wait.
            delay(SETTLE_MS)
            val h = hearing.state.value
            val run = h.runFor(HearingPage.FOCUS)
            if (h.at >= upAt && (run == HearingRun.ON || run.paused)) return@collectLatest
            log("Conversation focus: the glasses were put on, starting it")
            start()
        }
    }
}

/** What takes the glasses' microphone from conversation focus: a question, Live AI, or a call as [calls] tells them. */
class Interruptions(scope: CoroutineScope, private val assistant: Assistant, calls: Flow<Boolean>) {
    private val inCall = calls.stateIn(scope, SharingStarted.Eagerly, false)

    @Volatile
    private var callAt = 0L

    init {
        scope.launch { inCall.collect { if (it) callAt = currentTimeMillis() } }
    }

    val busy: Flow<Boolean> = combine(assistant.phase, assistant.hears, assistant.liveAiPhase, inCall) { phase, hears, live, call ->
        call || hears || live != LiveAiPhase.OFF || phase == AssistantPhase.THINKING || phase == AssistantPhase.SPEAKING
    }

    fun beganIn(times: LongRange): Boolean = assistant.turnAt in times || callAt in times
}

/**
 * Conversation focus that a call or an answer ended [start]s again once that is over, within the same wearing. The
 * glasses pause it for a call and carry on by themselves, but end it when the pause is long, or when their assistant
 * takes over. A gesture of the wearer's gives no cause either, so what cannot be told apart is taken for their own doing
 * and left alone.
 */
fun bringFocusBack(scope: CoroutineScope, glasses: StateFlow<GlassesState>, hearing: Hearing, interruptions: Interruptions, start: () -> Unit, log: (String) -> Unit) {
    val wearing = glasses.map { g -> g.device?.worn?.takeIf { g.link == LinkState.READY }?.let { g.target?.serial to it } }.distinctUntilChanged()
        .transformLatest {
            if (it == null) delay(SHORT_GAP_MS)
            emit(it)
        }.distinctUntilChanged()
    val quiet = combine(glasses, interruptions.busy) { g, busy -> g.link == LinkState.READY && !busy }.distinctUntilChanged()
    scope.launch {
        wearing.collectLatest { pair ->
            if (pair?.second != true) return@collectLatest
            while (true) {
                hearing.state.first { it.runFor(HearingPage.FOCUS) == HearingRun.ON }
                val onAt = currentTimeMillis()
                if (!hearing.interrupted(interruptions) || hearing.stoppedAt >= onAt) continue
                log("Conversation focus: a call or an answer ended it, it starts again after")
                for (wait in BACK_MS) {
                    quiet.transformLatest {
                        if (it) {
                            delay(wait)
                            emit(Unit)
                        }
                    }.first()
                    val run = hearing.state.value.run
                    if (hearing.stoppedAt >= onAt || run == HearingRun.ON || run.paused) break
                    log("Conversation focus: starting it again")
                    start()
                    if (hearing.awaitRunning(HearingMode.FOCUS)) break
                    if (hearing.state.value.refusal.let { it != null && it !in PASSING }) break
                }
            }
        }
    }
}

/** Waits for running focus to end; true when an interruption ended it. */
private suspend fun Hearing.interrupted(interruptions: Interruptions): Boolean {
    var leftAt = 0L
    var byHand = false
    var call = false
    val end = state.first { s ->
        val run = s.runFor(HearingPage.FOCUS)
        if (run == HearingRun.ON) {
            leftAt = 0L
            byHand = false
            call = false
        } else {
            if (leftAt == 0L) leftAt = currentTimeMillis()
            byHand = byHand || run == HearingRun.PAUSED_BY_USER
            call = call || s.cause == HearingCause.PHONE_CALL
        }
        run != HearingRun.ON && !run.paused
    }
    val endedAt = currentTimeMillis()
    if (byHand || end.run != HearingRun.OFF || end.refusal != null) return false
    // The phone can hear of the question or the call a moment after focus went.
    delay(HEAR_MS)
    fun began(at: Long) = interruptions.beganIn(at - BEFORE_MS..at + HEAR_MS)
    return when (end.cause) {
        HearingCause.PHONE_CALL -> true
        HearingCause.TIMEOUT -> call || began(leftAt)
        // Within a call's pause, only one as long as the glasses allow is not the wearer's gesture.
        HearingCause.NONE -> began(endedAt) || (call && endedAt - leftAt > LONG_PAUSE_MS)
        else -> false
    }
}

private const val SHORT_GAP_MS = 60_000L
private const val SETTLE_MS = 4_000L
private const val BEFORE_MS = 2_000L
private const val HEAR_MS = 1_500L
private const val LONG_PAUSE_MS = 180_000L

// How long it has to be quiet before each try. The first leaves room for an answer the glasses still speak, or the next question.
private val BACK_MS = listOf(12_000L, 15_000L, 30_000L, 60_000L, 120_000L)
private val PASSING = setOf(HearingRefusal.UNKNOWN, HearingRefusal.BT_REQUIRED, HearingRefusal.ENABLE_FAILED)
