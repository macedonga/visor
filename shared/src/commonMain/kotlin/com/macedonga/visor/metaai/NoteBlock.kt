package com.macedonga.visor.metaai

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.macedonga.visor.core.assistant.NoteState
import com.macedonga.visor.core.assistant.TurnRecord
import com.macedonga.visor.core.design.Visor
import com.macedonga.visor.gallery.ClipSource
import com.macedonga.visor.gallery.VideoBar
import com.macedonga.visor.gallery.duration
import com.macedonga.visor.gallery.rememberPlayback
import com.macedonga.visor.res.*
import com.macedonga.visor.res.Res
import com.macedonga.visor.settings.ActionPill
import com.macedonga.visor.settings.CARD_RADIUS
import com.macedonga.visor.settings.RoundIcon
import com.macedonga.visor.ui.VisorIcons
import com.macedonga.visor.ui.stringResource

/** A voice note on one card: its title and summary, its words, all of them after a tap, and its recording. */
@Composable
internal fun NoteBlock(turn: TurnRecord, playing: Boolean, onPlay: () -> Unit, onStopped: () -> Unit, onAgain: () -> Unit, onActions: () -> Unit) {
    val colors = Visor.colors
    val note = turn.note ?: return
    var whole by rememberSaveable(turn.interactionId) { mutableStateOf(false) }
    Column(
        Modifier
            .padding(horizontal = 16.dp, vertical = 14.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(CARD_RADIUS))
            .background(colors.raised)
            .combinedClickable(hapticFeedbackEnabled = false, onClick = { whole = !whole }, onLongClick = onActions)
            .animateContentSize()
            .padding(18.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(VisorIcons.Mic, null, Modifier.size(18.dp), tint = colors.textPrimary)
            Text(
                stringResource(if (note.state == NoteState.RECORDING) Res.string.meta_ai_note_recording else Res.string.meta_ai_note),
                style = Visor.type.label,
                color = colors.textPrimary,
                modifier = Modifier.padding(start = 8.dp).weight(1f),
            )
            Text(clockTime(turn.at), style = Visor.type.label, color = colors.textSecondary)
        }
        if (turn.question.isNotEmpty()) {
            Text(turn.question, style = Visor.type.body, color = colors.textPrimary, modifier = Modifier.padding(top = 12.dp))
        }
        if (turn.answer.isNotEmpty()) {
            Text(turn.answer, style = Visor.type.body, color = colors.textSecondary, modifier = Modifier.padding(top = 4.dp))
        }
        if (note.words.isNotEmpty()) {
            Text(
                note.words,
                style = Visor.type.label,
                color = colors.textTertiary,
                maxLines = if (whole) Int.MAX_VALUE else 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 12.dp),
            )
        }
        if (note.state == NoteState.WRITING) Thinking()
        val failed = when {
            note.state != NoteState.DONE -> null
            note.words.isEmpty() -> Res.string.meta_ai_note_unheard
            turn.problem.isNotEmpty() -> Res.string.meta_ai_note_no_summary
            else -> null
        }
        if (failed != null) {
            Row(
                Modifier.padding(top = 12.dp).fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(stringResource(failed), style = Visor.type.label, color = colors.textSecondary, modifier = Modifier.weight(1f))
                ActionPill(stringResource(Res.string.try_again), onAgain, quiet = true)
            }
        }
        // Not while it grows: a player takes the file as it was when it opened it.
        if (note.state != NoteState.RECORDING && note.lengthMs > 0) {
            // The icon's own room is wider than its mark: in line with the text over it.
            val bar = Modifier.padding(top = 6.dp).offset(x = (-12).dp)
            if (playing) {
                // Scrolled away, the player is gone: coming back must not start it again.
                DisposableEffect(Unit) { onDispose { onStopped() } }
                VideoBar(rememberPlayback(ClipSource(turn.audio, sound = true), autoplay = true), bar)
            } else {
                Row(bar, verticalAlignment = Alignment.CenterVertically) {
                    RoundIcon(VisorIcons.Play, stringResource(Res.string.gallery_play), onPlay)
                    Text(duration(note.lengthMs), style = Visor.type.label, color = colors.textSecondary)
                }
            }
        }
    }
}
