package com.macedonga.visor.media

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.macedonga.visor.core.design.Visor
import com.macedonga.visor.core.media.ScreencastFault
import com.macedonga.visor.core.media.ScreencastPhase
import com.macedonga.visor.core.media.ScreencastState
import com.macedonga.visor.res.Res
import com.macedonga.visor.res.connect_first
import com.macedonga.visor.res.mirror_asleep
import com.macedonga.visor.res.mirror_flag_not_sent
import com.macedonga.visor.res.mirror_needs_restart
import com.macedonga.visor.res.mirror_no_answer
import com.macedonga.visor.res.mirror_no_flag
import com.macedonga.visor.res.mirror_no_wifi
import com.macedonga.visor.res.mirror_not_read
import com.macedonga.visor.res.mirror_start
import com.macedonga.visor.res.mirror_starting
import com.macedonga.visor.res.mirror_stop
import com.macedonga.visor.res.mirror_timeout
import com.macedonga.visor.res.mirror_title
import com.macedonga.visor.res.mirror_unknown
import com.macedonga.visor.settings.ActionPill
import com.macedonga.visor.settings.SIDE
import com.macedonga.visor.settings.SettingsPage
import com.macedonga.visor.ui.stringResource
import kotlinx.coroutines.flow.StateFlow

/** The Display's own screen on the phone: the glasses' screencast, and a view the phone draws its H.264 in. */
interface PhoneMirror {
    val state: StateFlow<ScreencastState>

    fun start()

    fun stop()

    /** Where the picture shows, square, black until it comes. */
    @Composable
    fun Picture(modifier: Modifier)
}

/** The Display's screen, on the phone. Closing the page stops the stream. */
@Composable
fun MirrorPage(model: PhoneMirror) {
    val state by model.state.collectAsStateWithLifecycle()
    val active = state.phase == ScreencastPhase.STARTING || state.phase == ScreencastPhase.LIVE
    DisposableEffect(model) { onDispose { model.stop() } }

    SettingsPage(title = stringResource(Res.string.mirror_title)) {
        item(key = "picture") {
            model.Picture(Modifier.fillMaxWidth().aspectRatio(1f).background(Color.Black))
        }
        item(key = "controls") {
            Box(Modifier.padding(horizontal = SIDE, vertical = 12.dp)) {
                if (active) ActionPill(stringResource(Res.string.mirror_stop), { model.stop() }, quiet = true)
                else ActionPill(stringResource(Res.string.mirror_start), { model.start() })
            }
        }
        item(key = "state") {
            val phrase = phraseOf(state)
            if (phrase != null) Text(
                phrase,
                style = Visor.type.label,
                color = if (state.phase == ScreencastPhase.FAILED) Visor.colors.signal else Visor.colors.textSecondary,
                modifier = Modifier.padding(horizontal = SIDE),
            )
        }
    }
}

@Composable
private fun phraseOf(s: ScreencastState): String? = when (s.phase) {
    ScreencastPhase.IDLE, ScreencastPhase.LIVE -> null
    ScreencastPhase.STARTING -> stringResource(Res.string.mirror_starting)
    ScreencastPhase.FAILED -> when (s.fault) {
        ScreencastFault.NOT_CONNECTED -> stringResource(Res.string.connect_first)
        ScreencastFault.NOT_READ -> stringResource(Res.string.mirror_not_read)
        ScreencastFault.NO_FLAG -> stringResource(Res.string.mirror_no_flag)
        ScreencastFault.FLAG_NOT_SENT -> stringResource(Res.string.mirror_flag_not_sent)
        ScreencastFault.NEEDS_RESTART -> stringResource(Res.string.mirror_needs_restart)
        ScreencastFault.NO_WIFI -> stringResource(Res.string.mirror_no_wifi)
        ScreencastFault.NO_ANSWER -> stringResource(Res.string.mirror_no_answer)
        ScreencastFault.ASLEEP -> stringResource(Res.string.mirror_asleep)
        ScreencastFault.GLASSES_TIMEOUT -> stringResource(Res.string.mirror_timeout)
        ScreencastFault.UNKNOWN, null -> stringResource(Res.string.mirror_unknown)
    }
}
