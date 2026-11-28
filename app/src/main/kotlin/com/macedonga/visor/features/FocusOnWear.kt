package com.macedonga.visor.features

import com.macedonga.visor.core.assistant.Hearing
import com.macedonga.visor.core.assistant.HearingRun
import com.macedonga.visor.core.connection.GlassesConnection
import com.macedonga.visor.core.session.LinkState
import com.macedonga.visor.log.EventLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * With the switch on, conversation focus starts a few seconds after the glasses report DON, once per wearing (#137).
 * A reconnect shorter than [SHORT_GAP_MS] while worn is the same wearing; after a longer one a DON counts again.
 * Focus already on or paused, as reported since the link came back, is left alone.
 */
fun keepFocusOnWear(scope: CoroutineScope, connection: GlassesConnection, features: Features, hearing: Hearing, log: EventLog) {
    scope.launch {
        var was: Boolean? = null
        var downAt = 0L
        var upAt = 0L
        connection.state.map { if (it.link == LinkState.READY) it.device?.worn else null }.distinctUntilChanged().collectLatest { worn ->
            val now = System.currentTimeMillis()
            if (worn == null) {
                if (downAt == 0L) downAt = now
                return@collectLatest
            }
            val longGap = downAt != 0L && now - downAt > SHORT_GAP_MS
            if (downAt != 0L) upAt = now
            downAt = 0L
            val putOn = worn && (was != true || longGap)
            was = worn
            if (!putOn || !features.focusOnWear.value) return@collectLatest
            // Taken off or dropped within this time, it was an adjustment: the next value cancels the wait.
            delay(SETTLE_MS)
            val h = hearing.state.value
            val run = h.runFor(Feature.CONVERSATION_FOCUS)
            if (h.at >= upAt && (run == HearingRun.ON || run.paused)) return@collectLatest
            log.add("Conversation focus: the glasses were put on, starting it")
            features.startFocus()
        }
    }
}

private const val SHORT_GAP_MS = 60_000L
private const val SETTLE_MS = 4_000L
