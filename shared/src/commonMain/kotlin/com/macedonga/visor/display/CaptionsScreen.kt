package com.macedonga.visor.display

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.macedonga.visor.core.connection.CaptionLine
import com.macedonga.visor.core.connection.CaptionsMode
import com.macedonga.visor.core.connection.CaptionsPhase
import com.macedonga.visor.core.connection.CaptionsState
import com.macedonga.visor.core.connection.GlassesState
import com.macedonga.visor.core.design.Visor
import com.macedonga.visor.core.identity.language.PackOffer
import com.macedonga.visor.core.session.LinkState
import com.macedonga.visor.res.*
import com.macedonga.visor.res.Res
import com.macedonga.visor.settings.ChoiceSheet
import com.macedonga.visor.settings.PillsRow
import com.macedonga.visor.settings.RoundIcon
import com.macedonga.visor.settings.Rows
import com.macedonga.visor.settings.SectionLabel
import com.macedonga.visor.settings.SettingsPage
import com.macedonga.visor.settings.ToggleRow
import com.macedonga.visor.settings.ValueRow
import com.macedonga.visor.settings.WidePill
import com.macedonga.visor.settings.row
import com.macedonga.visor.ui.VisorIcons
import com.macedonga.visor.ui.byteWords
import com.macedonga.visor.ui.nowMillis
import com.macedonga.visor.ui.rememberHaptics
import com.macedonga.visor.ui.stringResource
import kotlinx.coroutines.flow.StateFlow
import org.jetbrains.compose.resources.StringResource

/** Captions or translation, and the languages, as last chosen. */
data class CaptionsChoice(
    val mode: CaptionsMode = CaptionsMode.CAPTIONS,
    val self: String = "en",
    val other: String = "es",
    /** Say each finished translation aloud; only heard on glasses with no display to read it on. */
    val speakAloud: Boolean = true,
) {
    /** What the others speak; in captions, the wearer's own language. */
    val heard: String get() = if (mode == CaptionsMode.CAPTIONS) self else other
}

/** The choice, kept across launches. */
interface CaptionsChoiceStore {
    val choice: StateFlow<CaptionsChoice>
    fun choose(choice: CaptionsChoice)
}

/** The feature a choice needs: one language for captions; for translation, theirs into the wearer's. */
fun captionsFeature(mode: CaptionsMode, self: String, other: String): String =
    if (mode == CaptionsMode.CAPTIONS) "live_captions_$self" else "translation_${other}_$self"

/** What the captions page asks of the phone. */
interface CaptionsModel {
    val choice: StateFlow<CaptionsChoice>
    val state: StateFlow<CaptionsState>
    val glasses: StateFlow<GlassesState>

    /** The features whose pack this phone put on the pair. */
    val installed: StateFlow<Set<String>>

    /** Meta's pack for each feature looked at. */
    val offers: StateFlow<Map<String, PackOffer>>
    val work: StateFlow<PackWork>

    /** The last sessions' turns, kept across launches. */
    val saved: StateFlow<List<SavedCaptions>>

    /** This phone can say a finished translation aloud on glasses with no display. */
    val speakAloudSupported: Boolean get() = false

    /** Keep [choice]; while the glasses caption, they stop and start again with the latest one. */
    fun choose(choice: CaptionsChoice)
    fun start(mode: CaptionsMode, self: String, other: String)
    fun stop()

    /** Ask Meta about [feature]'s pack, for its size. */
    fun look(feature: String)
    fun install(feature: String)
    fun cancel()
}

/** Captions and translation: what and in which languages, then what the glasses hear, turn by turn. [share] hands a transcript on. */
@Composable
fun CaptionsScreen(model: CaptionsModel, share: (String) -> Unit) {
    val choice by model.choice.collectAsStateWithLifecycle()
    val state by model.state.collectAsStateWithLifecycle()
    val glasses by model.glasses.collectAsStateWithLifecycle()
    val ready = glasses.link == LinkState.READY
    val feature = captionsFeature(choice.mode, choice.self, choice.heard)
    val installed by model.installed.collectAsStateWithLifecycle()
    val offers by model.offers.collectAsStateWithLifecycle()
    val work by model.work.collectAsStateWithLifecycle()
    LaunchedEffect(feature, ready) { if (ready) model.look(feature) }
    var picking by remember { mutableStateOf<Side?>(null) }
    val haptics = rememberHaptics()
    val list = rememberLazyListState()
    val saved by model.saved.collectAsStateWithLifecycle()
    // The session before, which after a restart comes from the phone's files.
    val before = saved.lastOrNull { it.session != state.session }?.lines ?: state.earlier
    val last = state.lines.lastOrNull()
    // Follow the newest turn, unless the transcript was scrolled back to read.
    LaunchedEffect(state.lines.size, last?.text) {
        val info = list.layoutInfo
        val end = info.visibleItemsInfo.lastOrNull()?.index ?: return@LaunchedEffect
        if (end >= info.totalItemsCount - 3) list.animateScrollToItem(info.totalItemsCount - 1)
    }
    SettingsPage(
        stringResource(Res.string.captions_title),
        list = list,
        actions = {
            if (before.isNotEmpty() || state.lines.isNotEmpty()) RoundIcon(VisorIcons.Share, stringResource(Res.string.captions_share), { share(transcript(before, state.lines)) })
        },
        sheet = {
            CaptionsBar(
                ready = ready,
                phase = state.phase,
                refusal = state.refusal,
                pack = PackView(feature in installed, offers[feature]?.size, work.takeIf { it is PackWork.Working || (it is PackWork.Failed && it.feature == feature) }),
                onGet = { haptics.done(); model.install(feature) },
                onCancel = { model.cancel() },
                onStart = { haptics.done(); model.start(choice.mode, choice.self, choice.heard) },
                onStop = { haptics.toggle(); model.stop() },
            )
            picking?.let { side ->
                // A translation is between two languages: the other side's is not offered.
                val taken = if (side == Side.SELF) choice.other else choice.self
                ChoiceSheet(
                    stringResource(side.title(choice.mode)),
                    languageOptions().filter { choice.mode == CaptionsMode.CAPTIONS || it.first != taken },
                    if (side == Side.SELF) choice.self else choice.other,
                    { model.choose(if (side == Side.SELF) choice.copy(self = it) else choice.copy(other = it)) },
                    { picking = null },
                )
            }
        },
    ) {
        item(key = "choice") {
            Rows(
                row {
                    PillsRow(
                        stringResource(Res.string.captions_mode),
                        listOf(CaptionsMode.CAPTIONS to stringResource(Res.string.captions_mode_captions), CaptionsMode.TRANSLATION to stringResource(Res.string.captions_mode_translation)),
                        choice.mode,
                        { m ->
                            val other = if (m == CaptionsMode.TRANSLATION && choice.other == choice.self) LANGUAGES.first { it != choice.self } else choice.other
                            model.choose(choice.copy(mode = m, other = other))
                        },
                    )
                },
                row { ValueRow(stringResource(Side.SELF.title(choice.mode)), languageName(choice.self), { picking = Side.SELF }) },
                if (choice.mode == CaptionsMode.TRANSLATION) row {
                    ValueRow(stringResource(Res.string.captions_other), languageName(choice.other), { picking = Side.OTHER })
                } else null,
                if (choice.mode == CaptionsMode.TRANSLATION && model.speakAloudSupported) row {
                    ToggleRow(
                        stringResource(Res.string.captions_speak_aloud), choice.speakAloud,
                        { model.choose(choice.copy(speakAloud = it)) },
                        sub = stringResource(Res.string.captions_speak_aloud_sub),
                    )
                } else null,
            )
        }
        if (before.isNotEmpty()) {
            item(key = "earlier-label") {
                SectionLabel(sameDayTimeWords(before.first().time, nowMillis()))
            }
            items(before, key = { "earlier-" + it.id }) { line -> Turn(line.text, line.source, current = false) }
        }
        if (state.lines.isNotEmpty() || state.phase == CaptionsPhase.LIVE) {
            item(key = "heard") { SectionLabel(stringResource(Res.string.captions_heard)) }
        }
        if (state.lines.isEmpty() && state.phase == CaptionsPhase.LIVE) {
            item(key = "listening") { Turn(stringResource(Res.string.captions_listening), null, current = false) }
        }
        items(state.lines, key = { "line-" + it.id }) { line -> Turn(line.text, line.source, current = line === last && state.phase == CaptionsPhase.LIVE) }
        item(key = "foot") { Spacer(Modifier.height(BAR_ROOM)) }
    }
}

private enum class Side { SELF, OTHER }

private fun Side.title(mode: CaptionsMode): StringResource = when {
    this == Side.OTHER -> Res.string.captions_other
    mode == CaptionsMode.CAPTIONS -> Res.string.captions_language
    else -> Res.string.captions_self
}

/** Plain text, one turn per line as `HH:mm  said`, a translation on the line under it; a blank line between the sessions. */
private fun transcript(before: List<CaptionLine>, now: List<CaptionLine>): String =
    listOf(before, now).filter { it.isNotEmpty() }.joinToString("\n\n") { lines ->
        lines.joinToString("\n") { line ->
            val time = clockWords(line.time)
            if (line.source == null) "$time  ${line.text}" else "$time  ${line.source}\n${line.text}"
        }
    }

/** One turn: the newest one bright while the glasses listen, what was said under a translation. */
@Composable
private fun Turn(text: String, source: String?, current: Boolean) {
    val colors = Visor.colors
    Column(Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 8.dp)) {
        Text(text, style = Visor.type.body, color = if (current) colors.textPrimary else colors.textSecondary)
        if (source != null) Text(source, style = Visor.type.label, color = colors.textTertiary, modifier = Modifier.padding(top = 2.dp))
    }
}

/** At the foot of the page, over a fade: whether the glasses are captioning, and Start or Stop. */
@Composable
private fun CaptionsBar(
    ready: Boolean,
    phase: CaptionsPhase,
    refusal: Long?,
    pack: PackView,
    onGet: () -> Unit,
    onCancel: () -> Unit,
    onStart: () -> Unit,
    onStop: () -> Unit,
) {
    val work = pack.work
    val (line, bad) = when {
        work is PackWork.Working -> stringResource(
            when (work.step) {
                PackStep.DOWNLOADING -> Res.string.language_downloading
                PackStep.SENDING -> Res.string.language_sending
                PackStep.INSTALLING -> Res.string.captions_installing
            },
        ) + (if (work.total > 0) " · ${byteWords(work.done)} / ${byteWords(work.total)}" else "") to false
        !ready -> stringResource(Res.string.connect_first) to false
        phase == CaptionsPhase.LIVE -> stringResource(Res.string.captions_live) to false
        work is PackWork.Failed -> when (work.trouble) {
            PackTrouble.NO_PACK -> stringResource(Res.string.captions_no_pack)
            PackTrouble.NO_SPACE -> stringResource(Res.string.captions_no_space, byteWords(work.bytes))
            PackTrouble.DOWNLOAD -> stringResource(Res.string.captions_download_stopped)
            PackTrouble.GLASSES -> stringResource(Res.string.captions_not_installed)
        } to true
        refusal != null && phase == CaptionsPhase.IDLE -> refusalWords(refusal) to true
        else -> null to false
    }
    val busy = ready && work !is PackWork.Working && (phase == CaptionsPhase.STARTING || phase == CaptionsPhase.STOPPING)
    ToolBar(line, bad, busy) {
        when {
            work is PackWork.Working -> WidePill(stringResource(Res.string.cancel), onCancel, Modifier.fillMaxWidth(), quiet = true)
            !ready -> Unit
            phase == CaptionsPhase.IDLE && !pack.installed -> Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                WidePill(stringResource(Res.string.captions_start_anyway), onStart, Modifier.weight(1f), quiet = true)
                WidePill(
                    pack.size?.let { stringResource(Res.string.captions_get_size, byteWords(it)) } ?: stringResource(Res.string.language_download),
                    onGet, Modifier.weight(1f),
                )
            }
            phase == CaptionsPhase.LIVE -> WidePill(stringResource(Res.string.captions_stop), onStop, Modifier.fillMaxWidth(), quiet = true)
            else -> WidePill(stringResource(Res.string.captions_start), onStart, Modifier.fillMaxWidth())
        }
    }
}

/** Whether this phone sent the choice's pack, how big Meta's is, and a download or send under way. */
private data class PackView(val installed: Boolean, val size: Long?, val work: PackWork?)

/** The card's line: the language, or the two of a translation. */
@Composable
fun captionsSummary(choice: CaptionsChoice): String =
    if (choice.mode == CaptionsMode.CAPTIONS) languageName(choice.self)
    else stringResource(Res.string.captions_pair, languageName(choice.other), languageName(choice.self))

private fun languageOptions(): List<Triple<String, String, String?>> =
    LANGUAGES.map { Triple(it, languageName(it), null) }.sortedBy { it.second }

// The languages the glasses' captions and translation list.
private val LANGUAGES = listOf(
    "en", "es", "it", "fr", "de", "pt", "zh", "ja", "ko", "hi", "te", "bn", "nl", "tl", "gu", "pa", "kn", "ml", "da",
    "fi", "sv", "ru", "vi", "tr", "he", "pl", "hu", "cs", "hr", "el", "ms", "ta", "mr", "ar", "id", "th", "ur",
)
