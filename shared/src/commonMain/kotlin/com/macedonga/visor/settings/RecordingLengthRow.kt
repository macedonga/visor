package com.macedonga.visor.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.macedonga.visor.core.media.LengthFault
import com.macedonga.visor.core.media.RecordingLength
import com.macedonga.visor.res.*
import com.macedonga.visor.res.Res
import com.macedonga.visor.ui.stringResource

internal const val VIDEO_LENGTH = "video_duration_ms"

private val LENGTHS = listOf(60_000L, 180_000L, 300_000L, 600_000L)

/** How long a Display recording may run. The glasses' configuration is read only once a length is picked. */
@Composable
internal fun RecordingLengthRow(length: RecordingLength) {
    val host = LocalHost.current
    val state by length.state.collectAsStateWithLifecycle()
    var sheet by remember { mutableStateOf(false) }
    val title = stringResource(Res.string.recording_length)
    val now = state.ms
    if (state.absent) {
        ValueRow(title, stringResource(Res.string.features_unavailable), onClick = null, dim = true)
        return
    }
    ValueRow(
        title, if (now == null) stringResource(Res.string.settings_not_read) else lengthWords(now),
        onClick = { if (!state.busy) sheet = true },
        locked = !host.ready, busy = state.busy,
        problem = when (state.fault) {
            LengthFault.NOT_READ -> stringResource(Res.string.features_not_read)
            LengthFault.NOT_SENT -> stringResource(Res.string.features_problem)
            LengthFault.KEPT -> stringResource(Res.string.settings_kept)
            LengthFault.UNCONFIRMED -> stringResource(Res.string.features_unconfirmed)
            null -> null
        },
    )
    if (sheet) ChoiceSheet(
        title,
        // A length set by hand on the flags' page is listed too.
        (LENGTHS + listOfNotNull(now)).distinct().sorted().map { Triple(it, lengthWords(it), null) },
        now,
        onPick = { if (it != now || state.fault != null) length.set(it) },
        onDismiss = { sheet = false },
    )
}

/** In the words of "Video length", which has the same lengths. */
@Composable
private fun lengthWords(ms: Long): String =
    if (ms in LENGTHS) LocalHost.current.deck.words(VIDEO_LENGTH, ms.toString()) else stringResource(Res.string.span_seconds, (ms / 1000).toInt())
