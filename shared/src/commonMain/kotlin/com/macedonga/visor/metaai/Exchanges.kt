package com.macedonga.visor.metaai

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import com.macedonga.visor.ui.pluralStringResource
import com.macedonga.visor.ui.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.macedonga.visor.res.*
import com.macedonga.visor.res.Res
import com.macedonga.visor.ui.nowMillis
import com.macedonga.visor.core.assistant.ANSWER_CUT_SHORT
import com.macedonga.visor.core.assistant.ANSWER_TOO_LATE
import com.macedonga.visor.core.assistant.CameraAction
import com.macedonga.visor.core.assistant.MediaControl
import com.macedonga.visor.core.assistant.ON_GLASSES
import com.macedonga.visor.core.assistant.TurnRecord
import com.macedonga.visor.core.assistant.TurnSource
import com.macedonga.visor.core.assistant.mcp.ToolAction
import com.macedonga.visor.core.design.Visor
import com.macedonga.visor.gallery.PhotoLight
import com.macedonga.visor.home.rememberNow
import com.macedonga.visor.settings.CARD_RADIUS
import com.macedonga.visor.settings.SIDE
import com.macedonga.visor.ui.VisorIcons
import com.macedonga.visor.ui.asHeading
import kotlin.math.abs
import kotlin.math.ceil

private val LIGHT_OVERHANG = 96.dp
private const val WAITING_MS = 120_000L

/** Still waiting for its answer: asked moments ago, or asked again ([asking]). */
internal fun TurnRecord.awaiting(asking: Set<String> = emptySet(), now: Long = nowMillis()) =
    answer.isEmpty() && problem.isEmpty() && (now - at < WAITING_MS || interactionId in asking)

/** As tall as the parent and [amount] more above and below it. */
private fun Modifier.overhang(amount: Dp) = layout { measurable, constraints ->
    val extra = amount.roundToPx()
    val placeable = measurable.measure(constraints.copy(minHeight = constraints.minHeight + 2 * extra, maxHeight = constraints.maxHeight + 2 * extra))
    layout(constraints.maxWidth, constraints.maxHeight) { placeable.place(0, -extra) }
}

/** A day's lines: the diary's own voice, a step larger than the exchanges under it. */
@Composable
internal fun ledeStyle(): TextStyle = Visor.type.body.copy(fontSize = 19.sp, lineHeight = 27.sp, letterSpacing = (-0.012).em)

/** A day's title, which opens the calendar, its lines and its photos. */
@Composable
internal fun DayHead(day: DiaryDay, first: Boolean, onCalendar: () -> Unit, onPhoto: (String) -> Unit, onActions: () -> Unit) {
    val colors = Visor.colors
    val ago = epochDays(today()) - epochDays(day.date)
    val relative = ago == 0L || ago == 1L
    val full = fullDay(day.date)
    val sub = listOfNotNull(
        full.takeIf { relative },
        day.questions.takeIf { it > 0 }?.let { pluralStringResource(Res.plurals.meta_ai_questions, it, it) },
        day.notes.takeIf { it > 0 }?.let { pluralStringResource(Res.plurals.meta_ai_notes, it, it) },
    ).joinToString(" · ")
    Column(Modifier.fillMaxWidth().padding(top = if (first) 4.dp else 44.dp).animateContentSize()) {
        Row(
            Modifier
                .fillMaxWidth()
                .combinedClickable(interactionSource = null, indication = null, hapticFeedbackEnabled = false, onClick = onCalendar, onLongClick = onActions)
                .padding(horizontal = SIDE, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(dayTitle(day.date), style = Visor.type.heading, color = colors.textPrimary, modifier = Modifier.asHeading())
                Text(sub, style = Visor.type.label, color = colors.textSecondary, modifier = Modifier.padding(top = 2.dp))
            }
            Icon(VisorIcons.ChevronDown, stringResource(Res.string.meta_ai_pick_day), Modifier.size(18.dp), tint = colors.textTertiary)
        }
        day.lines?.let { lines ->
            Text(lines.text, style = ledeStyle(), color = colors.textPrimary, modifier = Modifier.padding(start = SIDE, end = SIDE, top = 10.dp))
        }
        val photos = day.photos
        if (photos.isNotEmpty()) PhotoStack(photos, onPhoto, Modifier.padding(start = SIDE, top = 16.dp))
    }
}

/** Up to four photos laid over each other like prints; each opens its exchange. */
@Composable
private fun PhotoStack(photos: List<TurnRecord>, onPhoto: (String) -> Unit, modifier: Modifier) {
    val shown = photos.take(4)
    Box(modifier.height(48.dp).width((48 + (shown.size - 1) * 34).dp)) {
        for ((i, turn) in shown.withIndex()) {
            key(turn.interactionId) {
                val image by rememberDiaryPhoto(turn.image, 192)
                Box(
                    Modifier
                        .offset(x = (i * 34).dp)
                        .size(48.dp)
                        .graphicsLayer { rotationZ = if (i % 2 == 0) -3f else 3f }
                        .clip(RoundedCornerShape(11.dp))
                        .border(2.dp, Visor.colors.canvas, RoundedCornerShape(11.dp))
                        .background(Visor.colors.raised)
                        .clickable { onPhoto(turn.interactionId) },
                ) {
                    image?.let { Image(it, stringResource(Res.string.gallery_photo), Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
                }
            }
        }
    }
}

/** One conversation of a day: its exchanges in order, and where it began if not today. */
@Composable
internal fun ConversationBlock(
    conversation: DiaryConversation,
    speech: Speech,
    asking: Set<String>,
    onActions: (TurnRecord) -> Unit,
    onPhoto: (String) -> Unit,
    onMemories: () -> Unit,
) {
    val now = rememberNow()
    Column(Modifier.fillMaxWidth().padding(vertical = 18.dp)) {
        conversation.startedOn?.let {
            Text(
                stringResource(Res.string.meta_ai_continues, dayTitle(it)),
                style = Visor.type.label,
                color = Visor.colors.textTertiary,
                modifier = Modifier.padding(start = SIDE, end = SIDE, bottom = 12.dp),
            )
        }
        for ((i, turn) in conversation.turns.withIndex()) {
            key(turn.interactionId) {
                if (i > 0) Spacer(Modifier.height(24.dp))
                Exchange(turn, speech.shownOf(turn), { onActions(turn) }, onPhoto, onMemories, waiting = turn.awaiting(asking, maxOf(now, nowMillis())))
            }
        }
    }
}

/** One question, its photo and its answer, revealed word by word while it is spoken. */
@Composable
internal fun Exchange(
    turn: TurnRecord,
    shown: Int,
    onActions: (() -> Unit)?,
    onPhoto: (String) -> Unit,
    onMemories: () -> Unit,
    waiting: Boolean = turn.awaiting(),
) {
    val colors = Visor.colors
    val photo = turn.image.takeIf { it.isNotEmpty() }
    val image by rememberDiaryPhoto(photo)
    Box(Modifier.fillMaxWidth()) {
        // Overhangs the exchange so the light fades out instead of ending at a hard edge.
        if (photo != null) PhotoLight(image, Modifier.matchParentSize().overhang(LIGHT_OVERHANG), level = 0.48f, radius = 0.5f)
        Column(
            Modifier
                .fillMaxWidth()
                .then(
                    if (onActions == null) Modifier
                    else Modifier.combinedClickable(interactionSource = null, indication = null, hapticFeedbackEnabled = false, onClick = onActions, onLongClick = onActions),
                )
                .padding(horizontal = SIDE),
        ) {
            val where = if (turn.source == TurnSource.PHONE && turn.from.isEmpty()) " · " + stringResource(Res.string.meta_ai_phone) else ""
            val offline = if (turn.offline) " · " + stringResource(Res.string.on_phone_offline) else ""
            Text(clockTime(turn.at) + where + offline, style = Visor.type.label, color = colors.textTertiary)
            Text(turn.questionWords(), style = Visor.type.body, color = colors.textSecondary, modifier = Modifier.padding(top = 4.dp))
            if (photo != null) {
                Box(
                    Modifier
                        .padding(vertical = 14.dp)
                        .fillMaxWidth()
                        .aspectRatio(4f / 5f)
                        .clip(RoundedCornerShape(CARD_RADIUS))
                        .background(colors.raised)
                        .clickable { onPhoto(photo) },
                ) {
                    image?.let { Image(it, stringResource(Res.string.gallery_photo), Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
                }
            } else {
                Spacer(Modifier.height(8.dp))
            }
            Answer(turn, shown, waiting)
            for (fact in turn.remembered) {
                Row(
                    Modifier.padding(top = 10.dp).clip(RoundedCornerShape(8.dp)).clickable(onClick = onMemories).padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(VisorIcons.Memory, null, Modifier.size(15.dp), tint = colors.textTertiary)
                    Text(
                        stringResource(Res.string.meta_ai_remembered, fact),
                        style = Visor.type.label,
                        color = colors.textTertiary,
                        modifier = Modifier.padding(start = 6.dp),
                    )
                }
            }
            // What the assistant did with the person's integrations, as quietly as what it remembered.
            for (action in turn.actions) {
                val tint = if (action.ok || action.running || action.stopped) colors.textTertiary else colors.signal
                val (by, did) = action.words()
                Row(
                    Modifier.padding(top = 10.dp).padding(vertical = 2.dp)
                        .then(if (action.errand.isEmpty()) Modifier else Modifier.semantics { liveRegion = LiveRegionMode.Polite }),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(VisorIcons.Plug, null, (if (action.running) Modifier.breathing() else Modifier).size(15.dp), tint = tint)
                    Text(
                        stringResource(
                            when {
                                action.ok -> Res.string.meta_ai_action
                                action.running -> Res.string.meta_ai_action_running
                                action.stopped -> Res.string.meta_ai_action_stopped
                                action.cut -> Res.string.meta_ai_action_unsure
                                else -> Res.string.meta_ai_action_failed
                            },
                            by, did,
                        ),
                        style = Visor.type.label,
                        color = tint,
                        modifier = Modifier.padding(start = 6.dp),
                    )
                }
                // What the notification said of it.
                if (action.said.isNotEmpty()) {
                    Text(action.said, style = Visor.type.body, color = colors.textPrimary, modifier = Modifier.padding(top = 4.dp))
                }
            }
        }
    }
}

@Composable
private fun speechNoteText(note: String): String? {
    val split = note.split(':')
    if (split.size == 2) {
        val why = when (split[0]) {
            "mismatch" -> stringResource(Res.string.meta_ai_speech_why_mismatch)
            "config" -> stringResource(Res.string.meta_ai_speech_why_config)
            "timeout" -> stringResource(Res.string.meta_ai_speech_why_timeout)
            else -> stringResource(Res.string.meta_ai_speech_why_other)
        }
        val outcome = when (split[1]) {
            "reserve" -> stringResource(Res.string.meta_ai_speech_reserve)
            "phone" -> stringResource(Res.string.meta_ai_speech_phone)
            "unknown" -> stringResource(Res.string.meta_ai_speech_unknown)
            "delivery" -> stringResource(Res.string.meta_ai_speech_delivery)
            "no_phone" -> stringResource(Res.string.meta_ai_speech_no_phone)
            "no_reserve" -> stringResource(Res.string.meta_ai_speech_no_reserve)
            else -> stringResource(Res.string.meta_ai_speech_failed)
        }
        return "$why $outcome"
    }
    return when (note) {
        "speech_phone" -> stringResource(Res.string.meta_ai_speech_phone)
        "speech_reserve" -> stringResource(Res.string.meta_ai_speech_reserve)
        "speech_failed" -> stringResource(Res.string.meta_ai_speech_failed)
        "speech_delivery" -> stringResource(Res.string.meta_ai_speech_delivery)
        "speech_no_phone" -> stringResource(Res.string.meta_ai_speech_no_phone)
        "speech_no_reserve" -> stringResource(Res.string.meta_ai_speech_no_reserve)
        else -> null
    }
}

/** Fades in and out while something is under way. */
@Composable
private fun Modifier.breathing(): Modifier {
    val t by rememberInfiniteTransition(label = "running").animateFloat(1f, 0.3f, infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "t")
    return graphicsLayer { alpha = t }
}

@Composable
private fun Answer(turn: TurnRecord, shown: Int, waiting: Boolean) {
    val colors = Visor.colors
    when {
        turn.problem == ON_GLASSES -> Text(stringResource(Res.string.meta_ai_on_glasses), style = Visor.type.label, color = colors.textTertiary)
        (turn.problem.isNotEmpty() && turn.problem != ANSWER_TOO_LATE && turn.problem != ANSWER_CUT_SHORT) || (turn.answer.isEmpty() && !waiting) ->
            Text(stringResource(Res.string.meta_ai_unanswered), style = Visor.type.label, color = colors.textTertiary)
        turn.answer.isEmpty() -> Thinking()
        else -> {
            // A turn that only acted keeps its actions' names as its answer.
            val silent = turn.actions.isNotEmpty() && turn.answer == turn.actions.joinToString { it.what }
            val text = if (silent) turn.actions.map { it.words().second }.joinToString(", ") else turn.answer
            // The words not yet spoken hold their place, so nothing moves as they come.
            val annotated = if (shown >= text.length) AnnotatedString(text) else buildAnnotatedString {
                append(text.substring(0, shown))
                withStyle(SpanStyle(color = Color.Transparent)) { append(text.substring(shown)) }
            }
            Text(annotated, style = Visor.type.body, color = colors.textPrimary)
            if (turn.problem.isNotEmpty()) {
                Text(stringResource(if (turn.problem == ANSWER_TOO_LATE) Res.string.meta_ai_too_late else Res.string.meta_ai_cut_short), style = Visor.type.label, color = colors.textTertiary, modifier = Modifier.padding(top = 6.dp))
            }
            speechNoteText(turn.speechNote)?.let { note ->
                Text(note, style = Visor.type.label, color = colors.textTertiary, modifier = Modifier.padding(top = 6.dp))
            }
        }
    }
}

/** Who did [ToolAction] and what, in the app's language for Visor's own tools; a server's words as it gave them. */
@Composable
private fun ToolAction.words(): Pair<String, String> {
    val camera = CameraAction.entries.firstOrNull { it.tool == kind }
    val control = MediaControl.entries.firstOrNull { it.name.lowercase() == kind }
    val by = if (camera != null) stringResource(Res.string.glasses_title) else server.ifEmpty { stringResource(Res.string.meta_ai_phone) }
    val did = when {
        kind == "directions" -> stringResource(Res.string.phone_directions, subject)
        kind == "play_media" -> if (subject.isEmpty()) stringResource(Res.string.gallery_play) else stringResource(Res.string.phone_play, subject)
        kind == "open_app" -> stringResource(Res.string.phone_open, subject)
        kind == "call" -> stringResource(Res.string.meta_ai_call, subject)
        kind == "send_text" -> stringResource(Res.string.meta_ai_text, subject)
        kind == "reply_message" -> stringResource(Res.string.meta_ai_reply, subject)
        kind == "find_phone" -> stringResource(Res.string.meta_ai_find_phone)
        kind == "set_reminder" -> stringResource(Res.string.meta_ai_reminder, subject)
        kind == "add_event" -> stringResource(Res.string.meta_ai_event, subject)
        kind == "delete_reminder" -> stringResource(Res.string.meta_ai_reminder_deleted, subject)
        control != null -> stringResource(
            when (control) {
                MediaControl.PAUSE -> Res.string.meta_ai_pause
                MediaControl.RESUME -> Res.string.meta_ai_resume
                MediaControl.NEXT -> Res.string.meta_ai_next
                MediaControl.PREVIOUS -> Res.string.meta_ai_previous
                MediaControl.STOP -> Res.string.meta_ai_stop
                MediaControl.RESTART -> Res.string.meta_ai_restart
            },
        )
        camera != null -> stringResource(
            when (camera) {
                CameraAction.TAKE_PHOTO -> Res.string.shutter_take_photo
                CameraAction.RECORD_VIDEO -> Res.string.shutter_record_video
                CameraAction.RECORD_HYPERLAPSE -> Res.string.meta_ai_hyperlapse
                CameraAction.STOP_RECORDING -> Res.string.live_stop_recording
            },
        )
        else -> what
    }
    return by to did
}

/** Three dots breathing one after the other: the model is on it. */
@Composable
internal fun Thinking() {
    val beat = rememberInfiniteTransition(label = "thinking")
    val t by beat.animateFloat(0f, 1f, infiniteRepeatable(tween(1200), RepeatMode.Restart), label = "t")
    Row(Modifier.padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (i in 0 until 3) {
            Box(
                Modifier
                    .size(6.dp)
                    .graphicsLayer {
                        val phase = ((t - i * 0.18f) % 1f + 1f) % 1f
                        alpha = 0.25f + 0.75f * (1f - abs(phase * 2f - 1f))
                    }
                    .clip(CircleShape)
                    .background(Visor.colors.textSecondary),
            )
        }
    }
}

/** A Live AI session, folded into one card: how long, a strip of what the camera saw, what was asked. */
@Composable
internal fun LiveBlock(conversation: DiaryConversation, onOpen: () -> Unit, onActions: () -> Unit) {
    val colors = Visor.colors
    val turns = conversation.turns
    val first = turns.first()
    val last = turns.last()
    val minutes = ceil((last.at + last.modelMs + SPOKEN_TAIL_MS - first.at) / 60_000.0).toInt().coerceAtLeast(1)
    Column(
        Modifier
            .padding(horizontal = 16.dp, vertical = 14.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(CARD_RADIUS))
            .background(colors.raised)
            .combinedClickable(hapticFeedbackEnabled = false, onClick = onOpen, onLongClick = onActions)
            .padding(18.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(VisorIcons.Live, null, Modifier.size(18.dp), tint = colors.textPrimary)
            Text(
                stringResource(Res.string.meta_ai_live_length, minutes),
                style = Visor.type.label,
                color = colors.textPrimary,
                modifier = Modifier.padding(start = 8.dp).weight(1f),
            )
            Text(clockTime(first.at), style = Visor.type.label, color = colors.textSecondary)
        }
        val frames = turns.filter { it.image.isNotEmpty() }.take(5)
        if (frames.isNotEmpty()) {
            Row(Modifier.padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (frame in frames) {
                    key(frame.interactionId) {
                        val image by rememberDiaryPhoto(frame.image, 160)
                        Box(Modifier.size(52.dp).clip(RoundedCornerShape(10.dp)).background(colors.control)) {
                            image?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
                        }
                    }
                }
            }
        }
        val voiceLabel = stringResource(Res.string.meta_ai_voice_question)
        Text(
            turns.joinToString(" · ") { it.question.trim().ifEmpty { if (it.audio.isNotEmpty()) voiceLabel else "…" } },
            style = Visor.type.body,
            color = colors.textSecondary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 12.dp),
        )
    }
}

@Composable
internal fun TurnRecord.questionWords(): String = when {
    question.isNotBlank() -> question
    from.isNotEmpty() -> from
    note != null -> stringResource(Res.string.meta_ai_note)
    audio.isNotEmpty() -> stringResource(Res.string.meta_ai_voice_question)
    else -> "…"
}

/** A photo on its own, lit by itself; a tap anywhere puts it back. */
@Composable
internal fun PhotoView(path: String, onClose: () -> Unit) {
    Dialog(onDismissRequest = onClose, properties = wholeScreen()) {
        val image by rememberDiaryPhoto(path, 2048)
        Box(
            Modifier.fillMaxSize().background(Color.Black).clickable(onClick = onClose),
            contentAlignment = Alignment.Center,
        ) {
            PhotoLight(image, Modifier.fillMaxSize(), level = 0.7f)
            image?.let {
                Image(it, stringResource(Res.string.gallery_photo), Modifier.fillMaxWidth().padding(16.dp).clip(RoundedCornerShape(18.dp)), contentScale = ContentScale.Fit)
            }
        }
    }
}

// How long the last answer of a session is taken to have gone on after it was ready.
private const val SPOKEN_TAIL_MS = 5_000L
