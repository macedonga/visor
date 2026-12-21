package com.macedonga.visor.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.FirstBaseline
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.macedonga.visor.core.design.Visor
import com.macedonga.visor.core.link.LinkState
import com.macedonga.visor.desktop.App
import com.macedonga.visor.desktop.LiveCamera
import com.macedonga.visor.desktop.LiveState
import com.macedonga.visor.desktop.Serving
import com.macedonga.visor.desktop.T
import com.macedonga.visor.desktop.fill
import com.macedonga.visor.kit.protocol.Feeds
import com.macedonga.visor.kit.protocol.LiveConfig
import com.macedonga.visor.kit.protocol.LiveQuality
import kotlinx.coroutines.delay

/**
 * The glasses' camera, for other programs on this computer. Nothing is shown here: the page says how the camera is,
 * starts and stops it, and gives the address a program opens to see it.
 */
@Composable
fun LivePage(app: App) {
    val state by app.live.state.collectAsState()
    val readers by app.live.readers.collectAsState()
    val choices by app.prefs.value.collectAsState()
    val serving by app.local.state.collectAsState()
    val link by app.phone.state.collectAsState()
    // The pair in use, as the rail's head has it.
    val pair = shown(app, null)
    val notice = LocalNotice.current
    val clipboard = LocalClipboardManager.current
    val connected = link as? LinkState.Connected
    val running = state is LiveState.Starting || state is LiveState.On
    // The port another program holds, while it is still the one chosen.
    val taken = (serving as? Serving.Busy)?.port?.takeIf { it == choices.port }
    // The phone is here and the glasses are not: nothing to start, and nothing wrong.
    val away = connected != null && !pair.live
    val now = clock(running)

    PageColumn(720.dp) {
        // A phone whose Visor is older than the Live for computers: nothing on this page would work.
        if (connected != null && Feeds.CAMERA_LIVE.name !in connected.kit.feeds) {
            PageTitle(T.live)
            Card { RowFrame(T.liveOldPhone) }
            return@PageColumn
        }
        // Two lines high whatever it says, so the page under it never moves.
        PageTitle(T.live, under = { Box(Modifier.heightIn(min = 40.dp)) { Status(state, taken, away, now) } }) {
            when {
                state is LiveState.Starting -> Pill(T.cancel, { app.live.stop() }, quiet = true)
                state is LiveState.On -> Pill(T.stop, { app.live.stop() })
                else -> Pill(
                    T.liveStart,
                    { app.live.start(LiveConfig(LiveQuality(choices.liveQuality), choices.liveRate, choices.liveAudio)) },
                    enabled = connected != null && taken == null && !away,
                )
            }
        }
        LinkTrouble(app, Modifier.padding(bottom = 14.dp))
        // While pictures come, what was chosen is said in one line and the numbers take the choices' place.
        val on = state as? LiveState.On
        if (on != null) Running(on, readers, pair.battery?.takeIf { pair.live }, now) else Choices(app, locked = running)

        SectionLabel(T.liveOpenIn)
        Card {
            if (taken != null) {
                // Another port is the way out, and the address follows it.
                RowFrame(T.liveNextAddress) {
                    Text("127.0.0.1:${taken + 1}/live.ts", style = MONO, color = Visor.colors.textSecondary)
                    Pill(T.useThisPort, { app.prefs.change { it.copy(port = taken + 1) } }, Modifier.padding(start = 12.dp), quiet = true, small = true)
                }
            } else {
                Address(app) {
                    clipboard.setText(AnnotatedString(app.local.liveAddress))
                    notice.show(T.liveCopied)
                }
            }
            Hairline()
            Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
                listOf(T.liveObs1, T.liveObs2, T.liveObs3).forEachIndexed { i, step ->
                    Row(Modifier.padding(top = if (i == 0) 0.dp else 8.dp)) {
                        Text("${i + 1}", style = Visor.type.body, color = Visor.colors.textTertiary, modifier = Modifier.width(22.dp))
                        Text(step, style = Visor.type.body, color = Visor.colors.textSecondary)
                    }
                }
            }
        }
        Note(if (taken != null) T.liveUpdateObs else T.liveFooter, Modifier.padding(start = 16.dp, top = 10.dp))
    }
}

/** What the camera is asked for. Locked while it is being started: a Live is what it was started as. */
@Composable
private fun Choices(app: App, locked: Boolean) {
    val choices by app.prefs.value.collectAsState()
    Rows(
        {
            RowFrame(T.liveQuality, locked = locked) {
                Choice(QUALITIES, choices.liveQuality, !locked) { picked -> app.prefs.change { it.copy(liveQuality = picked) } }
            }
        },
        {
            RowFrame(T.liveRate, locked = locked) {
                Choice(LiveConfig.FRAME_RATES.map { it to T.fps.fill(it) }, choices.liveRate, !locked) { picked -> app.prefs.change { it.copy(liveRate = picked) } }
            }
        },
        {
            RowFrame(T.liveMics, locked = locked) {
                Toggle(choices.liveAudio, if (locked) null else { on -> app.prefs.change { it.copy(liveAudio = on) } }, locked = locked)
            }
        },
    )
}

/** The camera while it is on: for how long, how many programs read it, the glasses' battery, and what it sends. */
@Composable
private fun Running(on: LiveState.On, readers: Int, battery: Int?, now: Long) {
    // As tall as the choices it stands in for, so what is under it stays where it was.
    Box(Modifier.fillMaxWidth().height(CHOICES_HEIGHT), contentAlignment = Alignment.CenterStart) {
        Column(Modifier.padding(start = 16.dp)) {
            Readouts {
                Readout(elapsed(now - on.since), T.liveDuration, Visor.type.readout)
                Readout("$readers", if (readers == 1) T.liveProgramOne else T.livePrograms, SMALL, if (readers > 0) Visor.colors.textPrimary else Visor.colors.textSecondary)
                if (battery != null) Readout("$battery%", T.glasses, SMALL)
            }
            Text(
                listOfNotNull(
                    if (on.width != null && on.height != null) "${on.width} × ${on.height}" else null,
                    T.fps.fill(on.rate), codecWords(on.codec), if (on.audio) T.liveMicsOn else T.liveMicsOff,
                ).joinToString(" · "),
                style = Visor.type.label, color = Visor.colors.textTertiary, modifier = Modifier.padding(top = 14.dp),
            )
        }
    }
}

/** How the camera is, in the lines under the title: words, with the dot of a camera that is on. */
@Composable
private fun Status(state: LiveState, taken: Int?, away: Boolean, now: Long) {
    // Signal is for a Live that went wrong, never for one that has not been asked for.
    val failed = (state as? LiveState.Ended)?.takeIf { it.reason != "stopped" && (it.reason != "not_connected" || it.ran != null) }
    when {
        state is LiveState.Starting -> Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Spinner(14.dp, Visor.colors.textSecondary)
                Text(T.liveStarting.fill(elapsed(now - state.since)), style = Visor.type.body, color = Visor.colors.textSecondary, modifier = Modifier.padding(start = 10.dp))
            }
            Note(T.liveStartingNote, Modifier.padding(top = 4.dp))
        }
        state is LiveState.On -> Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(Visor.colors.signal))
            Text(T.liveNow, style = Visor.type.body, color = Visor.colors.textPrimary, modifier = Modifier.padding(start = 8.dp))
        }
        taken != null -> Text(T.livePortTaken.fill(taken), style = Visor.type.body, color = Visor.colors.signal)
        failed != null -> {
            val (words, hint) = when (failed.reason) {
                "not_connected" -> T.liveEndedGlasses to null
                "timeout" -> T.liveEndedTimeout.fill((LiveCamera.START_MS / 1000).toInt()) to T.liveEndedTimeoutHint
                "link" -> T.liveEndedLink to null
                else -> T.liveEndedOther.fill(failed.reason) to null
            }
            Column {
                Text(words, style = Visor.type.body, color = Visor.colors.signal)
                if (hint != null) Note(hint, Modifier.padding(top = 4.dp))
            }
        }
        away -> Text(T.liveEndedGlasses, style = Visor.type.body, color = Visor.colors.textSecondary)
        // Stopped on the glasses is how a Live is meant to end.
        state is LiveState.Ended && state.reason == "stopped" -> Text(
            state.ran?.let { T.liveEndedStoppedAfter.fill(elapsed(it)) } ?: T.liveEndedStopped,
            style = Visor.type.body, color = Visor.colors.textSecondary,
        )
        else -> Column {
            Text(T.liveAbout, style = Visor.type.body, color = Visor.colors.textSecondary)
            Note(T.liveLightNote, Modifier.padding(top = 4.dp))
        }
    }
}

/** The address a program opens, with its token hidden: the whole of it only ever goes to the clipboard. */
@Composable
private fun Address(app: App, onCopy: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    var renewing by remember { mutableStateOf(false) }
    if (renewing) {
        RowFrame(T.liveNewAddressAsk) {
            Pill(T.cancel, { renewing = false }, quiet = true, small = true)
            Pill(T.apiRenew, {
                app.local.renew()
                renewing = false
            }, Modifier.padding(start = 8.dp), small = true)
        }
        return
    }
    Row(Modifier.fillMaxWidth().height(52.dp).padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            app.local.address.removePrefix("http://") + "/live.ts?token=••••" + app.local.token.takeLast(4),
            style = MONO, color = Visor.colors.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
        )
        Pill(T.copy, onCopy, Modifier.padding(start = 12.dp), quiet = true, small = true)
        Box {
            RoundIcon(Icons.More, T.liveNewAddress, { menu = true }, Modifier.padding(start = 4.dp), size = 30.dp, tint = Visor.colors.textSecondary)
            DropdownMenu(menu, { menu = false }, containerColor = Visor.colors.control, shape = RoundedCornerShape(12.dp)) {
                DropdownMenuItem(
                    text = { Text(T.liveNewAddress, style = Visor.type.label, color = Visor.colors.textPrimary) },
                    onClick = {
                        menu = false
                        renewing = true
                    },
                    modifier = Modifier.height(34.dp),
                )
            }
        }
    }
}

/** A number and its name, for [Readouts]. */
@Composable
private fun Readout(value: String, label: String, style: TextStyle, color: Color = Visor.colors.textPrimary) {
    Text(value, style = style, color = color, maxLines = 1)
    Text(label, style = Visor.type.label, color = Visor.colors.textTertiary, maxLines = 1)
}

/** Numbers of different sizes on one baseline, their names on one line under it. The children come in twos. */
@Composable
private fun Readouts(content: @Composable () -> Unit) {
    Layout(content) { measurables, constraints ->
        val pairs = measurables.map { it.measure(constraints.copy(minWidth = 0, minHeight = 0)) }.chunked(2)
        val base = pairs.maxOf { it[0][FirstBaseline] }
        val names = base + 14.dp.roundToPx()
        val gap = 48.dp.roundToPx()
        layout(pairs.sumOf { maxOf(it[0].width, it[1].width) } + gap * (pairs.size - 1), names + pairs.maxOf { it[1].height }) {
            var x = 0
            for ((value, name) in pairs) {
                value.placeRelative(x, base - value[FirstBaseline])
                name.placeRelative(x, names)
                x += maxOf(value.width, name.width) + gap
            }
        }
    }
}

/** A quiet line that explains. */
@Composable
private fun Note(text: String, modifier: Modifier = Modifier) {
    Text(text, style = Visor.type.label, color = Visor.colors.textTertiary, modifier = modifier)
}

/** The time, each second while [ticking]. */
@Composable
internal fun clock(ticking: Boolean): Long {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(ticking) {
        while (ticking) {
            now = System.currentTimeMillis()
            delay(1_000 - now % 1_000)
        }
    }
    return now
}

private fun elapsed(ms: Long): String {
    val seconds = (ms / 1000).coerceAtLeast(0)
    val rest = "%d:%02d".format(seconds / 60 % 60, seconds % 60)
    return if (seconds >= 3600) "${seconds / 3600}:" + rest.padStart(5, '0') else rest
}

private fun codecWords(codec: String) = when (codec) {
    "video/hevc" -> "HEVC"
    "video/avc" -> "H.264"
    else -> codec
}

// The small numbers beside the time: its weight, at their size.
private val SMALL: TextStyle
    @Composable get() = Visor.type.readout.copy(fontSize = 24.sp, lineHeight = 28.sp, letterSpacing = (-0.02).em)

// Three rows and the two hairlines between them.
private val CHOICES_HEIGHT = 158.dp

// Upright, as the glasses film.
private val QUALITIES = listOf("low" to "360 × 640", "medium" to "504 × 896", "high" to "720 × 1280", "full_hd" to "1080 × 1920")
