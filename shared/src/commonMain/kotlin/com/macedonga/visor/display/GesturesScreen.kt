package com.macedonga.visor.display

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.macedonga.visor.core.design.Visor
import com.macedonga.visor.core.protocol.Band
import com.macedonga.visor.res.*
import com.macedonga.visor.res.Res
import com.macedonga.visor.settings.Footnote
import com.macedonga.visor.settings.RowFrame
import com.macedonga.visor.settings.Rows
import com.macedonga.visor.settings.SettingsPage
import com.macedonga.visor.settings.ValueRow
import com.macedonga.visor.ui.VisorIcons
import com.macedonga.visor.ui.rememberHaptics
import com.macedonga.visor.ui.stringResource
import kotlin.time.TimeSource
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.StringResource

/** One gesture to learn: what it does on the Display and how it is made. */
enum class Lesson(val title: StringResource, val how: StringResource) {
    SELECT(Res.string.lesson_select, Res.string.lesson_select_how),
    BACK(Res.string.lesson_back, Res.string.lesson_back_how),
    SCROLL(Res.string.lesson_scroll, Res.string.lesson_scroll_how),
    ASSISTANT(Res.string.lesson_assistant, Res.string.lesson_assistant_how),
    WAKE(Res.string.lesson_wake, Res.string.lesson_wake_how),
    APPS(Res.string.lesson_apps, Res.string.lesson_apps_how);

    companion object {
        /** Band events to lessons; a single tap waits DOUBLE_WINDOW_MS for a double. */
        suspend fun judge(gestures: Flow<Band.Gesture>, onLesson: suspend (Lesson) -> Unit) = coroutineScope {
            var pending: Job? = null
            var quietUntil = 0L
            val start = TimeSource.Monotonic.markNow()
            gestures.collect { g ->
                val now = start.elapsedNow().inWholeMilliseconds
                when {
                    g.derived == DERIVED_SINGLE_TAP -> {
                        pending?.cancel()
                        if (now < quietUntil) return@collect
                        val lesson = when (g.finger) {
                            FINGER_INDEX -> SELECT
                            FINGER_MIDDLE -> BACK
                            else -> null
                        } ?: return@collect
                        pending = launch {
                            delay(DOUBLE_WINDOW_MS)
                            onLesson(lesson)
                        }
                    }
                    g.derived == DERIVED_DOUBLE_TAP -> {
                        pending?.cancel()
                        when (g.finger) {
                            FINGER_MIDDLE -> onLesson(WAKE)
                            FINGER_THUMB, FINGER_INDEX -> onLesson(ASSISTANT)
                        }
                    }
                    // A hold, and a swipe, can come as more than one event: the first counts.
                    now < quietUntil -> Unit
                    g.derived == DERIVED_HOLD && g.finger == FINGER_MIDDLE -> {
                        pending?.cancel()
                        quietUntil = now + QUIET_MS
                        onLesson(APPS)
                    }
                    g.action in ACTION_UP..ACTION_RIGHT || g.derived in DERIVED_UP..DERIVED_RIGHT -> {
                        quietUntil = now + QUIET_MS
                        onLesson(SCROLL)
                    }
                }
            }
        }

        private const val FINGER_THUMB = 1
        private const val FINGER_INDEX = 2
        private const val FINGER_MIDDLE = 3
        private const val ACTION_UP = 6
        private const val ACTION_RIGHT = 9
        private const val DERIVED_SINGLE_TAP = 1
        private const val DERIVED_DOUBLE_TAP = 2
        private const val DERIVED_HOLD = 3
        private const val DERIVED_UP = 5
        private const val DERIVED_RIGHT = 8
        // Longer than the gap between a double tap's two taps.
        private const val DOUBLE_WINDOW_MS = 420L
        private const val QUIET_MS = 600L
    }
}

/** What the gestures page asks of the phone: the band of the glasses it is for, held while the page is open. */
interface GesturesModel {
    /** The glasses this phone is for have a band set up here. */
    val setUp: StateFlow<Boolean>

    /** The band is sending its gestures. */
    val listening: StateFlow<Boolean>
    val gestures: Flow<Band.Gesture>

    /** The band comes to the phone for the page, and goes back after it. */
    fun startLesson()
    fun endLesson()
}

/** Each band gesture with three dots that fill as the band hears it; the band is the phone's while open. [onBand] leads to the band's settings. */
@Composable
fun GesturesScreen(model: GesturesModel, onBand: () -> Unit) {
    val listening by model.listening.collectAsStateWithLifecycle()
    val setUp by model.setUp.collectAsStateWithLifecycle()
    DisposableEffect(Unit) {
        model.startLesson()
        onDispose { model.endLesson() }
    }
    val haptics = rememberHaptics()
    val counts = remember { mutableStateListOf(*Array(Lesson.entries.size) { 0 }) }
    LaunchedEffect(Unit) {
        Lesson.judge(model.gestures) { lesson ->
            val i = lesson.ordinal
            if (counts[i] >= GOAL) return@judge
            counts[i]++
            if (counts[i] < GOAL) haptics.tick(0.7f, touch = false) else haptics.done()
        }
    }
    SettingsPage(stringResource(Res.string.gestures_title)) {
        if (setUp && !listening) {
            item(key = "state") {
                Footnote(stringResource(Res.string.gestures_waiting))
                Spacer(Modifier.height(16.dp))
            }
        }
        if (!setUp) {
            item(key = "band") {
                Rows({ ValueRow(stringResource(Res.string.onboard_band_pair), null, onClick = onBand) })
                Spacer(Modifier.height(16.dp))
            }
        }
        item(key = "lessons") {
            val idle = !setUp || !listening
            Rows(
                *Lesson.entries.map { lesson ->
                    @Composable {
                        RowFrame(stringResource(lesson.title), onClick = null, sub = stringResource(lesson.how), dim = idle) { Progress(counts[lesson.ordinal]) }
                    }
                }.toTypedArray(),
            )
        }
    }
}

/** Three dots, one lit for each time the band heard it; a check once all are. */
@Composable
private fun Progress(count: Int) {
    if (count >= GOAL) {
        Icon(VisorIcons.Check, stringResource(Res.string.done), Modifier.padding(start = 12.dp).size(20.dp), tint = Color.White)
        return
    }
    val heard = stringResource(Res.string.lesson_progress, count, GOAL)
    Row(Modifier.padding(start = 12.dp).clearAndSetSemantics { contentDescription = heard }, horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
        repeat(GOAL) { i ->
            Box(Modifier.size(7.dp).clip(CircleShape).background(if (i < count) Color.White else Visor.colors.control))
        }
    }
}

private const val GOAL = 3
