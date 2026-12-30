package com.macedonga.visor.metaai

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import com.macedonga.visor.ui.pluralStringResource
import com.macedonga.visor.ui.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.macedonga.visor.res.*
import com.macedonga.visor.res.Res
import com.macedonga.visor.ui.nowMillis
import com.macedonga.visor.core.assistant.NoteState
import com.macedonga.visor.core.assistant.ON_GLASSES
import com.macedonga.visor.core.assistant.Provider
import com.macedonga.visor.core.assistant.TurnRecord
import com.macedonga.visor.core.assistant.date
import com.macedonga.visor.core.design.LightFrame
import com.macedonga.visor.core.design.Visor
import com.macedonga.visor.home.rememberNow
import com.macedonga.visor.settings.ApprovalCards
import com.macedonga.visor.settings.ActionPill
import com.macedonga.visor.settings.BAR
import com.macedonga.visor.settings.BarShade
import com.macedonga.visor.settings.RoundIcon
import com.macedonga.visor.settings.SIDE
import com.macedonga.visor.settings.SheetBody
import com.macedonga.visor.settings.SheetTitle
import com.macedonga.visor.settings.TopBar
import com.macedonga.visor.settings.UndoPill
import com.macedonga.visor.settings.VisorSheet
import com.macedonga.visor.stage.AnimateLight
import com.macedonga.visor.stage.LightPool
import com.macedonga.visor.ui.VisorIcons
import com.macedonga.visor.ui.asHeading
import com.macedonga.visor.ui.rememberHaptics
import com.macedonga.visor.core.assistant.LocalDate
import kotlin.math.max
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/** What the actions sheet was opened on. */
private sealed interface Pressed {
    data class OnTurn(val turn: TurnRecord, val conversation: DiaryConversation) : Pressed
    data class OnDay(val day: DiaryDay) : Pressed
    data class OnLive(val conversation: DiaryConversation) : Pressed
    data class OnNote(val turn: TurnRecord) : Pressed
}

private fun dayKey(date: LocalDate) = "day-$date"
private fun talkKey(date: LocalDate, id: String) = "c-$date-$id"

/** Meta AI: the diary by day, newest first, with the composer at the foot. */
@OptIn(ExperimentalUuidApi::class)
@Composable
fun MetaAiPage(model: MetaAi, onSettings: () -> Unit, onMemories: () -> Unit, onSession: (String) -> Unit) {
    val colors = Visor.colors
    val phone = LocalAssistantPhone.current
    val haptics = rememberHaptics()
    val scope = rememberCoroutineScope()
    val days by model.days.collectAsStateWithLifecycle()
    val turns by model.turns.collectAsStateWithLifecycle()
    val config by model.config.collectAsStateWithLifecycle()
    val glasses by model.glasses.collectAsStateWithLifecycle()
    val phase by model.phase.collectAsStateWithLifecycle()
    val livePhase by model.livePhase.collectAsStateWithLifecycle()
    val deleted by model.deleted.collectAsStateWithLifecycle()
    val asking by model.asking.collectAsStateWithLifecycle()

    // The voice notes are the wearer's own words: nothing here was asked with them.
    val asked = remember(turns) { turns.filter { it.note == null } }

    // The assistant's light: what it is doing, and the colours of a photo it has just been shown.
    val light = remember { LightFrame() }
    val attention = rememberUpdatedState(glasses.device?.assistantAttention)
    val speech = rememberSpeech(asked, { attention.value }, light, model)
    var phoneListening by remember { mutableStateOf(false) }
    val configured = config.hasModel
    val now = rememberNow()
    val newest = asked.lastOrNull()
    val waiting = asked.takeLast(4).any { it.awaiting(asking) }
    val mood = assistantMood(attention.value, phase, livePhase, phoneListening, waiting, speech.active, configured)
    val tintPhoto by rememberDiaryPhoto(newest?.image?.takeIf { it.isNotEmpty() && nowMillis() - newest.at < TINT_MS }, 64)
    val tint = remember(tintPhoto) { tintPhoto?.let(::averageColor) }
    AnimateLight(light, lookOf(mood, colors, tint))

    // Which conversation the composer would add to: one picked, a new one, or the one still open.
    var continuing by rememberSaveable { mutableStateOf<String?>(null) }
    var fresh by rememberSaveable { mutableStateOf(false) }
    val open = remember(turns, now) { model.openConversation() }
    val target = continuing ?: open.takeUnless { fresh }
    // Its Muse remembers the one chat whatever the diary's conversations are: none to pick or leave.
    val oneChat = config.provider == Provider.MUSE && config.museOneChat
    val targetLabel = target?.takeUnless { oneChat }?.let { id ->
        turns.lastOrNull { it.conversation == id }?.let { t -> if (t.date == today()) clockTime(t.at) else dayTitle(t.date) + ", " + clockTime(t.at) }
    }

    var calendar by rememberSaveable { mutableStateOf(false) }
    var searching by rememberSaveable { mutableStateOf(false) }
    var pressed by remember { mutableStateOf<Pressed?>(null) }
    var viewing by rememberSaveable { mutableStateOf<String?>(null) }
    // The voice note being played: one at a time.
    var playing by remember { mutableStateOf<String?>(null) }

    val showEmpty = days.isEmpty() && configured
    // Every item's key in order, with the day it belongs to.
    val approvals by model.agents.approvals.collectAsStateWithLifecycle()
    val keys = remember(days, configured, approvals.isEmpty()) {
        buildList<Pair<String, LocalDate?>> {
            if (approvals.isNotEmpty()) add(APPROVALS to null)
            if (!configured) add(SET_UP to null)
            if (showEmpty) add(EMPTY to null)
            for (day in days) {
                add(dayKey(day.date) to day.date)
                for (c in day.conversations) add(talkKey(day.date, c.id) to day.date)
            }
        }
    }
    val list = rememberLazyListState()
    fun scrollTo(key: String) {
        val i = keys.indexOfFirst { it.first == key }
        if (i >= 0) scope.launch { list.animateScrollToItem(i) }
    }
    fun keyOf(turn: TurnRecord) = talkKey(turn.date, turn.conversation.ifEmpty { turn.interactionId })
    val shownDay by remember(keys) {
        derivedStateOf { keys.getOrNull(list.firstVisibleItemIndex)?.second ?: days.firstOrNull()?.date }
    }

    // A new question while the top is in view: the page follows it.
    LaunchedEffect(newest?.interactionId) {
        if (newest != null && nowMillis() - newest.at < FOLLOW_MS && list.firstVisibleItemIndex <= 2) list.animateScrollToItem(0)
    }
    // Days come into view with their lines written, or written again after a deletion.
    val dayOfKey by rememberUpdatedState(remember(days) { days.associateBy({ dayKey(it.date) }, { it.date }) })
    LaunchedEffect(list) {
        snapshotFlow { list.layoutInfo.visibleItemsInfo.mapNotNull { item -> (item.key as? String)?.let { dayOfKey[it] } } }
            .distinctUntilChanged()
            .collect { visible -> visible.forEach { model.writeLines(it) } }
    }

    BoxWithConstraints(Modifier.fillMaxSize().background(colors.canvas)) {
        val density = LocalDensity.current
        val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
        val fadePx = with(density) { LIGHT_FADE.toPx() }
        val scrolled by remember { derivedStateOf { if (list.firstVisibleItemIndex > 0) 1f else (list.firstVisibleItemScrollOffset / fadePx).coerceIn(0f, 1f) } }
        val awake by animateFloatAsState(if (mood == AssistantMood.REST || mood == AssistantMood.UNSET) 0f else 1f, tween(600), label = "awake")

        LightPool(
            light, Offset(0.5f, 0.2f), Size(0.62f, 0.4f), Size(0.001f, 0.001f),
            Modifier
                .fillMaxWidth()
                .height(maxWidth * 1.25f)
                .graphicsLayer { alpha = max(1f - scrolled * 0.9f, awake) },
        )

        // The composer's height, with the keyboard under it: the diary's end scrolls clear of both.
        var composerPx by remember { mutableIntStateOf(0) }
        LazyColumn(
            state = list,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = top + BAR + 8.dp, bottom = max(180.dp, with(density) { composerPx.toDp() } + 32.dp)),
        ) {
            if (approvals.isNotEmpty()) {
                item(key = APPROVALS) { ApprovalCards(approvals, model.agents::resolve, Modifier.padding(bottom = 24.dp)) }
            }
            if (!configured) {
                item(key = SET_UP) {
                    ActionPill(stringResource(Res.string.meta_ai_set_up), onSettings, Modifier.padding(horizontal = SIDE).padding(bottom = 28.dp))
                }
            }
            if (showEmpty) {
                item(key = EMPTY) {
                    Text(
                        stringResource(Res.string.meta_ai_empty_title),
                        style = Visor.type.heading,
                        color = colors.textPrimary,
                        modifier = Modifier.padding(horizontal = SIDE).padding(top = 12.dp).asHeading(),
                    )
                }
            }
            for ((d, day) in days.withIndex()) {
                item(key = dayKey(day.date)) {
                    DayHead(
                        day, first = d == 0,
                        onCalendar = {
                            haptics.tick(0.4f)
                            searching = false
                            calendar = true
                        },
                        onPhoto = { id -> day.photos.firstOrNull { it.interactionId == id }?.let { scrollTo(keyOf(it)) } },
                        onActions = {
                            haptics.tick(0.6f)
                            pressed = Pressed.OnDay(day)
                        },
                    )
                }
                for ((i, c) in day.conversations.withIndex()) {
                    item(key = talkKey(day.date, c.id)) {
                        Column(Modifier.animateItem()) {
                            if (i > 0) Box(Modifier.padding(horizontal = SIDE).fillMaxWidth().height(1.dp).background(colors.hairline))
                            val note = c.note
                            if (note != null) {
                                NoteBlock(
                                    note, playing == note.interactionId,
                                    onPlay = { playing = note.interactionId },
                                    onStopped = { if (playing == note.interactionId) playing = null },
                                    onAgain = { model.askAgain(note.interactionId) },
                                    onActions = {
                                        haptics.tick(0.6f)
                                        pressed = Pressed.OnNote(note)
                                    },
                                )
                            } else if (c.live) {
                                LiveBlock(
                                    c,
                                    onOpen = { onSession(c.id) },
                                    onActions = {
                                        haptics.tick(0.6f)
                                        pressed = Pressed.OnLive(c)
                                    },
                                )
                            } else {
                                ConversationBlock(
                                    c, speech, asking,
                                    onActions = { turn ->
                                        haptics.tick(0.6f)
                                        pressed = Pressed.OnTurn(turn, c)
                                    },
                                    onPhoto = { viewing = it },
                                    onMemories = onMemories,
                                )
                            }
                        }
                    }
                }
            }
        }

        // The bar: the page's name, search and memories, over a shade that comes as the diary scrolls under it.
        BarShade { scrolled }
        TopBar(stringResource(Res.string.meta_ai_title), actions = {
            if (days.isNotEmpty()) {
                RoundIcon(VisorIcons.Search, stringResource(Res.string.meta_ai_search), {
                    searching = true
                    calendar = true
                })
            }
            RoundIcon(VisorIcons.Memory, stringResource(Res.string.meta_ai_memories), onMemories)
        })

        UndoPill(
            deleted.takeIf { it.isNotEmpty() }?.let { gone ->
                val words = if (gone.all { it.note != null }) Res.plurals.meta_ai_notes_deleted else Res.plurals.meta_ai_deleted
                pluralStringResource(words, gone.size, gone.size)
            },
            { haptics.toggle(); model.undoDelete() },
            Modifier.align(Alignment.BottomCenter).navigationBarsPadding().imePadding().padding(bottom = 104.dp),
        )

        if (configured) {
            Composer(
                continuing = targetLabel,
                onLetGo = {
                    haptics.tick(0.4f)
                    continuing = null
                    fresh = true
                },
                onSend = { question ->
                    val conversation = continuing ?: if (fresh) Uuid.random().toString() else null
                    model.ask(question, conversation)
                    continuing = null
                    fresh = false
                    scope.launch { list.animateScrollToItem(0) }
                },
                onListening = { phoneListening = it },
                onLevel = { light.pulse(it * 0.14f) },
                modifier = Modifier.align(Alignment.BottomCenter).onSizeChanged { composerPx = it.height },
            )
        }
    }

    if (calendar) {
        CalendarSheet(
            turns, shownDay, searching,
            onDay = {
                calendar = false
                scrollTo(dayKey(it))
            },
            onTurn = {
                calendar = false
                scrollTo(keyOf(it))
            },
            onDismiss = { calendar = false },
        )
    }
    val voiceQuestion = stringResource(Res.string.meta_ai_voice_question)
    val noteWord = stringResource(Res.string.meta_ai_note)
    pressed?.let { what ->
        Actions(
            what, turns, asking, configured, canContinue = !oneChat,
            onDismiss = { pressed = null },
            onCopy = { turn -> phone.copy(if (turn.note != null) noteText(turn) else turn.answer, turn.question.ifBlank { voiceQuestion }) },
            onShare = { phone.share(if (it.note != null) noteText(it) else shareText(it, voiceQuestion), it.image.takeIf { p -> p.isNotEmpty() }) },
            onShareSound = { phone.shareSound(it.audio, soundName(it, noteWord)) },
            onAgain = { model.askAgain(it.interactionId) },
            onContinue = { c ->
                continuing = c.id
                fresh = false
            },
            onDelete = { ids ->
                haptics.toggle()
                model.delete(ids)
            },
        )
    }
    viewing?.let { PhotoView(it) { viewing = null } }
}

@Composable
private fun Actions(
    pressed: Pressed,
    turns: List<TurnRecord>,
    asking: Set<String>,
    configured: Boolean,
    canContinue: Boolean,
    onDismiss: () -> Unit,
    onCopy: (TurnRecord) -> Unit,
    onShare: (TurnRecord) -> Unit,
    onShareSound: (TurnRecord) -> Boolean,
    onAgain: (TurnRecord) -> Unit,
    onContinue: (DiaryConversation) -> Unit,
    onDelete: (Set<String>) -> Unit,
) {
    val colors = Visor.colors
    // A conversation's turns on every day, not only the one pressed.
    fun whole(c: DiaryConversation) = turns.filter { it.conversation.isNotEmpty() && it.conversation == c.id }.ifEmpty { c.turns }
    VisorSheet(onDismiss) {
        fun then(action: () -> Unit) {
            action()
            onDismiss()
        }
        SheetBody {
            when (pressed) {
                is Pressed.OnTurn -> {
                    val turn = pressed.turn
                    Text(
                        turn.questionWords(),
                        style = Visor.type.body,
                        color = colors.textSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = SIDE).padding(bottom = 10.dp),
                    )
                    val answered = turn.answer.isNotEmpty()
                    if (answered) ActionRow(VisorIcons.Copy, stringResource(Res.string.meta_ai_copy)) { then { onCopy(turn) } }
                    if (answered) ActionRow(VisorIcons.Share, stringResource(Res.string.meta_ai_share)) { then { onShare(turn) } }
                    if (turn.from.isEmpty() && turn.problem != ON_GLASSES && !turn.awaiting(asking)) ActionRow(VisorIcons.Replay, stringResource(Res.string.meta_ai_again)) { then { onAgain(turn) } }
                    if (canContinue) ActionRow(VisorIcons.Reply, stringResource(Res.string.meta_ai_continue)) { then { onContinue(pressed.conversation) } }
                    ActionRow(VisorIcons.Trash, stringResource(Res.string.meta_ai_delete)) { then { onDelete(setOf(turn.interactionId)) } }
                    val all = whole(pressed.conversation)
                    if (all.size > 1) {
                        ActionRow(VisorIcons.Trash, stringResource(Res.string.meta_ai_delete_conversation)) {
                            then { onDelete(all.map { it.interactionId }.toSet()) }
                        }
                    }
                }
                is Pressed.OnNote -> {
                    val turn = pressed.turn
                    SheetTitle(turn.questionWords())
                    if (noteText(turn).isNotEmpty()) {
                        ActionRow(VisorIcons.Copy, stringResource(Res.string.meta_ai_copy)) { then { onCopy(turn) } }
                        ActionRow(VisorIcons.Share, stringResource(Res.string.meta_ai_share_text)) { then { onShare(turn) } }
                    }
                    // As its player shows: a note without words has nothing but its sound.
                    if (turn.note?.let { it.state != NoteState.RECORDING && it.lengthMs > 0 } == true) {
                        var gone by remember { mutableStateOf(false) }
                        ActionRow(VisorIcons.Share, stringResource(Res.string.meta_ai_share_sound)) { if (onShareSound(turn)) onDismiss() else gone = true }
                        if (gone) {
                            Text(
                                stringResource(Res.string.meta_ai_share_sound_failed),
                                style = Visor.type.label,
                                color = colors.signal,
                                modifier = Modifier.padding(start = SIDE + 38.dp, end = SIDE, bottom = 10.dp),
                            )
                        }
                    }
                    // Without a model there is nothing more to make of a note that has its words.
                    if (turn.note?.state == NoteState.DONE && (turn.note?.words.isNullOrEmpty() || (configured && turn.question.isEmpty()))) {
                        ActionRow(VisorIcons.Replay, stringResource(Res.string.try_again)) { then { onAgain(turn) } }
                    }
                    ActionRow(VisorIcons.Trash, stringResource(Res.string.meta_ai_delete)) { then { onDelete(setOf(turn.interactionId)) } }
                }
                is Pressed.OnDay -> {
                    SheetTitle(dayTitle(pressed.day.date))
                    ActionRow(VisorIcons.Trash, stringResource(Res.string.meta_ai_delete_day)) {
                        then { onDelete(pressed.day.conversations.flatMap { it.turns }.map { it.interactionId }.toSet()) }
                    }
                }
                is Pressed.OnLive -> {
                    SheetTitle(stringResource(Res.string.meta_ai_live_ai))
                    ActionRow(VisorIcons.Trash, stringResource(Res.string.meta_ai_delete_conversation)) {
                        then { onDelete(whole(pressed.conversation).map { it.interactionId }.toSet()) }
                    }
                }
            }
        }
    }
}

@Composable
private fun ActionRow(icon: ImageVector, text: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = SIDE, vertical = 15.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(22.dp), tint = Visor.colors.textPrimary)
        Spacer(Modifier.width(16.dp))
        Text(text, style = Visor.type.body, color = Visor.colors.textPrimary)
    }
}

/** A voice note as text: its title, its summary and its words. */
private fun noteText(turn: TurnRecord): String =
    listOf(turn.question, turn.answer, turn.note?.words.orEmpty()).filter { it.isNotBlank() }.joinToString("\n\n")

/** What a note's recording is called where it is shared: its title, or [word] and its day. */
private fun soundName(turn: TurnRecord, word: String): String =
    turn.question.replace(NOT_IN_NAMES, " ").trim().take(60).trim().trimEnd('.').ifEmpty { "$word ${turn.date}" }

// What file systems and other apps refuse in a name.
private val NOT_IN_NAMES = Regex("[\\\\/:*?\"<>|\\x00-\\x1f]+")

/** The question and its answer as text. */
private fun shareText(turn: TurnRecord, voiceQuestion: String): String {
    val asked = turn.question.ifBlank { if (turn.audio.isNotEmpty()) voiceQuestion else "" }
    return if (asked.isNotEmpty()) "$asked\n\n${turn.answer}" else turn.answer
}

private val LIGHT_FADE = 420.dp
private const val SET_UP = "set-up"
private const val APPROVALS = "approvals"
private const val EMPTY = "empty"
private const val TINT_MS = 120_000L
private const val FOLLOW_MS = 15_000L
