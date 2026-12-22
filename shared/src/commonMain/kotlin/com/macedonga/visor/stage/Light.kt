package com.macedonga.visor.stage

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import com.macedonga.visor.core.connection.CAMERA_VIDEO_STARTED
import com.macedonga.visor.core.connection.GlassesState
import com.macedonga.visor.core.design.LightFrame
import com.macedonga.visor.core.design.LightLook
import com.macedonga.visor.core.design.Mood
import com.macedonga.visor.core.session.LinkState
import com.macedonga.visor.ui.animationsOff

/** At or below this the battery counts as low. */
const val CRITICAL_PERCENT = 10

fun moodOf(state: GlassesState, live: Boolean): Mood {
    if (state.target == null) return Mood.ABSENT
    val device = state.device
    return when {
        state.link == LinkState.DISCONNECTED || state.link == LinkState.LOST -> Mood.FAR
        state.link != LinkState.READY -> Mood.SEARCHING
        live || device?.streamingActive == true || device?.camera == CAMERA_VIDEO_STARTED -> Mood.RECORDING
        device?.battery?.charging == true -> Mood.CHARGING
        (device?.battery?.percent ?: 100L) <= CRITICAL_PERCENT -> Mood.LOW_BATTERY
        else -> Mood.CONNECTED
    }
}

/** Steps [frame] towards [look] every frame while this is composed: it eases between moods, breathes, and drifts. */
@Composable
fun AnimateLight(frame: LightFrame, look: LightLook) {
    val current = rememberUpdatedState(look)
    LaunchedEffect(frame) {
        var last = 0L
        while (true) {
            frame.still = animationsOff()
            withFrameNanos { now ->
                frame.aim(current.value)
                val dt = if (last == 0L) 0f else ((now - last) / 1e9f).coerceAtMost(0.05f)
                last = now
                frame.step(dt)
            }
        }
    }
}
