package com.macedonga.visor.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.macedonga.visor.core.design.Visor
import com.macedonga.visor.core.link.LinkState
import com.macedonga.visor.desktop.App
import com.macedonga.visor.desktop.CameraState
import com.macedonga.visor.desktop.LiveState
import com.macedonga.visor.desktop.Serving
import com.macedonga.visor.desktop.T
import com.macedonga.visor.desktop.fill
import com.macedonga.visor.kit.protocol.Feeds
import com.macedonga.visor.kit.protocol.LiveConfig
import com.macedonga.visor.kit.protocol.LiveQuality
import kotlinx.coroutines.delay

/**
 * The glasses' camera, for other programs on this computer. Nothing is shown here: the page starts and stops the
 * camera, says how it is beside its title, and gives the two ways a program gets the picture: an address to open,
 * and a camera the computer lists.
 */
@Composable
fun LivePage(app: App) {
    val state by app.live.state.collectAsState()
    val readers by app.live.readers.collectAsState()
    val choices by app.prefs.value.collectAsState()
    val serving by app.local.state.collectAsState()
    val link by app.phone.state.collectAsState()
    val camera by app.camera.state.collectAsState()
    // The pair in use, as the rail's head has it.
    val pair = shown(app, null)
    val connected = link as? LinkState.Connected
    val running = state is LiveState.Starting || state is LiveState.On
    // The port another program holds, while it is still the one chosen.
    val taken = (serving as? Serving.Busy)?.port?.takeIf { it == choices.port }
    // The phone is here and the glasses are not: nothing to start, and nothing wrong.
    val away = connected != null && !pair.live
    // A phone whose Visor is older than the Live for computers.
    val old = connected != null && Feeds.CAMERA_LIVE.name !in connected.kit.feeds
    val now = clock(running)
    val stopping = rememberPending()

    Page(T.live, trailing = {
        Status(state, old, now)
        when {
            state is LiveState.Starting -> Pill(T.cancel, { app.live.stop() }, quiet = true, other = T.liveStart)
            state is LiveState.On || stopping.busy -> Pill(T.stop, { stopping.run { app.live.stop() } }, busy = stopping.busy, other = T.liveStart)
            else -> Pill(
                T.liveStart,
                { app.live.start(LiveConfig(LiveQuality(choices.liveQuality), choices.liveRate, choices.liveAudio)) },
                enabled = connected != null && taken == null && !away && !old, other = T.cancel,
                // Nothing stands on the page for glasses that are away: the button says it when it is pressed.
                why = (stopWords(app) ?: T.glassesNotReady).takeIf { connected == null || away },
            )
        }
    }) {
        // What the camera is asked for. While it runs the rows stay where they are and say what it sends.
        val on = state as? LiveState.On
        Rows(
            {
                RowFrame(T.liveQuality, value = on?.let { live -> if (live.width != null && live.height != null) "${live.width} × ${live.height}" else QUALITIES.firstOrNull { it.first == choices.liveQuality }?.second }) {
                    if (on == null) Choice(QUALITIES, choices.liveQuality, !running) { picked -> app.prefs.change { it.copy(liveQuality = picked) } }
                }
            },
            {
                RowFrame(T.liveRate, value = on?.let { T.fps.fill(it.rate) }) {
                    if (on == null) Choice(LiveConfig.FRAME_RATES.map { it to T.fps.fill(it) }, choices.liveRate, !running) { picked -> app.prefs.change { it.copy(liveRate = picked) } }
                }
            },
            {
                RowFrame(T.liveMics) {
                    Toggle(on?.audio ?: choices.liveAudio, if (running) null else { mics -> app.prefs.change { it.copy(liveAudio = mics) } }, locked = running)
                }
            },
        )
        Gap(Frame.BLOCK)
        Rows(
            { Stream(app, taken, readers > 0) },
            // Only where this computer can have one.
            if (camera != CameraState.None) {
                { Webcam(app, camera) }
            } else null,
        )
    }
}

/** How the camera is, beside the title: a few words, with the dot of a camera that is on. Signal is for one that went wrong. */
@Composable
private fun Status(state: LiveState, old: Boolean, now: Long) {
    val body = Visor.type.body
    val pad = Modifier.padding(end = 8.dp)
    when {
        old -> Text(T.updatePhone, style = body, color = Visor.colors.signal, maxLines = 1, modifier = pad)
        state is LiveState.Starting -> Row(pad, verticalAlignment = Alignment.CenterVertically) {
            Spinner(14.dp, Visor.colors.textSecondary)
            Text(T.liveStartingAt.fill(elapsed(now - state.since)), style = body.copy(fontFeatureSettings = "tnum"), color = Visor.colors.textSecondary, maxLines = 1, modifier = Modifier.padding(start = 10.dp))
        }
        state is LiveState.On -> Row(pad, verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(Visor.colors.signal))
            Text(T.liveAt.fill(elapsed(now - state.since)), style = body.copy(fontFeatureSettings = "tnum"), color = Visor.colors.textPrimary, maxLines = 1, modifier = Modifier.padding(start = 8.dp))
        }
        // Stopped on the glasses is how a Live is meant to end.
        state is LiveState.Ended && state.reason == "stopped" -> Text(T.liveStoppedOnGlasses, style = body, color = Visor.colors.textSecondary, maxLines = 1, modifier = pad)
        state is LiveState.Ended -> Text(
            when (state.reason) {
                // What came of the press. One that was running says what took it.
                "not_connected" -> if (state.ran == null) T.liveNotStarted else T.glassesAway
                "timeout" -> T.liveNoAnswer
                "link" -> listOfNotNull(T.liveLinkLost, state.ran?.let { elapsed(it) }).joinToString(" · ")
                else -> T.liveNotStarted
            },
            style = body, color = Visor.colors.signal, maxLines = 1, modifier = pad,
        )
    }
}

/**
 * The address a program opens to see the Live, with its token hidden: the whole of it only ever goes to the
 * clipboard. A port another program holds is said here, with the next one as the way out.
 */
@Composable
private fun Stream(app: App, taken: Int?, read: Boolean) {
    var menu by remember { mutableStateOf(false) }
    var renewing by remember { mutableStateOf(false) }
    val moving = rememberPending()
    if (renewing) {
        RowFrame(T.replaceAddressAsk) {
            Pill(T.cancel, { renewing = false }, quiet = true, small = true)
            Pill(T.replace, {
                app.local.renew()
                renewing = false
            }, Modifier.padding(start = 8.dp), small = true)
        }
        return
    }
    if (taken != null) {
        RowFrame(T.stream, problem = T.portTaken.fill(taken)) {
            Pill(T.usePort.fill(taken + 1), { moving.run { app.prefs.change { it.copy(port = taken + 1) } } }, quiet = true, small = true, busy = moving.busy)
        }
        return
    }
    RowFrame(T.stream) {
        Text(
            if (read) T.inUse else app.local.address.removePrefix("http://") + "/live.ts?token=••••" + app.local.token.takeLast(4),
            style = if (read) Visor.type.body else MONO, color = Visor.colors.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false),
        )
        CopyPill({ app.local.liveAddress }, Modifier.padding(start = 12.dp))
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

/**
 * The camera this computer lists, the kind a call or a recorder picks. It is there for as long as its switch is on,
 * whether the Live runs or not, and opening it never starts the glasses' camera.
 */
@Composable
private fun Webcam(app: App, camera: CameraState) {
    val on = camera as? CameraState.On
    // On, and no program gets a picture from it: not on the computer's list, or nothing here decodes the glasses' pictures.
    val wrong = on != null && (on.unlisted || on.blind)
    RowFrame(T.webcam, problem = T.unavailable.takeIf { wrong }) {
        if (on != null && !wrong) Text(if (on.watched) T.inUse else T.webcamReady, style = Visor.type.body, color = Visor.colors.textSecondary, modifier = Modifier.padding(end = 14.dp))
        Toggle(on != null, { app.camera.set(it) })
    }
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

// Upright, as the glasses film.
private val QUALITIES = listOf("low" to "360 × 640", "medium" to "504 × 896", "high" to "720 × 1280", "full_hd" to "1080 × 1920")
