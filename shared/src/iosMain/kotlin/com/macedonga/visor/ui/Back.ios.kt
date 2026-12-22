package com.macedonga.visor.ui

import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState

// The screens that take the way back, newest last.
private val handlers = mutableListOf<() -> Unit>()

/** The iPhone's way back: the newest screen that takes it gets the swipe. */
@Composable
fun EdgeBack(enabled: Boolean, onBack: () -> Unit) {
    val current by rememberUpdatedState(onBack)
    if (enabled) DisposableEffect(Unit) {
        val handler = { current() }
        handlers += handler
        onDispose { handlers -= handler }
    }
}

/** The strip at the left edge where a swipe to the right goes back, as on any iPhone screen. */
@Composable
fun BackEdge() {
    // VoiceOver's two-finger scrub reaches Compose as Escape, which goes back here. Only while VoiceOver is on: a handler
    // also turns on Compose's own edge swipe, which then stands in for the strip.
    val voiceOver = rememberVoiceOver()
    NavigationBackHandler(rememberNavigationEventState(NavigationEventInfo.None), isBackEnabled = voiceOver) { handlers.lastOrNull()?.invoke() }
    Box(
        Modifier.fillMaxHeight().width(20.dp).pointerInput(voiceOver) {
            var dragged = 0f
            detectHorizontalDragGestures(
                onDragStart = { dragged = 0f },
                onDragEnd = { if (!voiceOver && dragged > 60.dp.toPx()) handlers.lastOrNull()?.invoke() },
            ) { _, amount -> dragged += amount }
        },
    )
}
