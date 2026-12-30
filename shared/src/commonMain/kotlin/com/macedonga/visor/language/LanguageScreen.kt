package com.macedonga.visor.language

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.macedonga.visor.core.connection.GlassesState
import com.macedonga.visor.core.design.Visor
import com.macedonga.visor.core.session.LinkState
import com.macedonga.visor.res.*
import com.macedonga.visor.res.Res
import com.macedonga.visor.settings.Card
import com.macedonga.visor.settings.ChoiceSheet
import com.macedonga.visor.settings.ValueRow
import com.macedonga.visor.settings.Spinner
import com.macedonga.visor.settings.ChoiceMark
import com.macedonga.visor.settings.ConfirmSheet
import com.macedonga.visor.settings.RowFrame
import com.macedonga.visor.settings.ActionPill
import com.macedonga.visor.settings.Footnote
import com.macedonga.visor.settings.GlassesRow
import com.macedonga.visor.settings.Hairline
import com.macedonga.visor.settings.LocalSettingsDeck
import com.macedonga.visor.settings.ProgressBar
import com.macedonga.visor.settings.Rows
import com.macedonga.visor.settings.SectionLabel
import com.macedonga.visor.settings.SettingsPage
import com.macedonga.visor.ui.byteWords
import com.macedonga.visor.ui.stringResource
import kotlinx.coroutines.flow.StateFlow

/** What the language page asks of the phone: the packs Meta has and the work of putting one on the glasses. */
interface LanguageModel {
    val glasses: StateFlow<GlassesState>
    val work: StateFlow<LanguageWork>

    /** The languages on the glasses, as far as this phone knows. */
    val installed: StateFlow<Set<String>>

    val offers: StateFlow<PackOffers>

    /** Photos by voice are on, so a phone language does not ask for them. */
    val voicePhotos: Boolean
    fun allowVoicePhotos()
    fun refreshOffers()
    fun install(language: GlassesLanguage)
    fun use(voice: GlassesVoice)
    fun cancel()
    fun dismiss()
}

/** The glasses' language: the one in use and its voices, the others to switch to or fetch from Meta. */
@Composable
fun LanguageScreen(model: LanguageModel) {
    val settings = LocalSettingsDeck.current.settings
    val glasses by model.glasses.collectAsStateWithLifecycle()
    val state by settings.state.collectAsStateWithLifecycle()
    val work by model.work.collectAsStateWithLifecycle()
    val installed by model.installed.collectAsStateWithLifecycle()
    val offers by model.offers.collectAsStateWithLifecycle()
    val packs = (offers as? PackOffers.Found)?.packs.orEmpty()
    val ready = glasses.link == LinkState.READY
    // A failure is asked again when the page opens, not by itself.
    LaunchedEffect(glasses.info != null, offers is PackOffers.Unknown) {
        if (glasses.info != null && (offers is PackOffers.Unknown || offers is PackOffers.Failed)) model.refreshOffers()
    }

    val voiceId = state.stored[VOICE_KEY] ?: settings.value(VOICE_KEY)
    val current = languageOfVoice(voiceId)
    // A switch sent and not yet seen back on the glasses, and one they refused.
    val switching = state.pending[VOICE_KEY]
    val refused = VOICE_KEY in state.kept
    val busy = work is LanguageWork.Working || switching != null
    var asking by remember { mutableStateOf<GlassesLanguage?>(null) }
    var askingPhotos by remember { mutableStateOf(false) }
    var pickingPhone by remember { mutableStateOf(false) }

    SettingsPage(stringResource(Res.string.topic_language)) {
        item(key = "current") {
            Column {
                SectionLabel(stringResource(Res.string.language_in_use))
                Rows({
                    RowFrame(
                        current?.nativeName() ?: voiceId?.let(::voiceLanguageName) ?: stringResource(Res.string.settings_not_read), onClick = null,
                        value = if (current?.partner == true) stringResource(Res.string.ai_voice_phone) else current?.voices?.firstOrNull { it.id == voiceId }?.label(),
                        sub = current?.localName()?.takeIf { it != current.nativeName() },
                        busy = switching != null,
                        problem = if (refused) stringResource(Res.string.language_kept) else null,
                    )
                })
            }
        }
        item(key = "work") { WorkCard(work, model::cancel, model::dismiss) }
        if (!ready) item(key = "away") { Footnote(stringResource(Res.string.language_need_glasses)) }
        if (current != null && !current.partner) item(key = "voices") {
            Column {
                SectionLabel(stringResource(Res.string.language_voice))
                Card {
                    current.voices.forEachIndexed { i, voice ->
                        if (i > 0) Hairline()
                        VoiceRow(voice, voice.id == voiceId, waiting = switching == voice.id, enabled = ready && !busy) { model.use(voice) }
                    }
                }
            }
        }
        if ("tts_speak_speed" in settings.specs) {
            item(key = "speed") {
                Column {
                    SectionLabel(stringResource(Res.string.language_speech))
                    Rows({ GlassesRow("tts_speak_speed") })
                }
            }
        }
        val others = GLASSES_LANGUAGES.filter { it != current && (it.locale in installed || it.pack in packs) }
            .sortedWith(compareBy({ it.locale !in installed }, { it.nativeName() }))
        val asked = offers
        if (others.isNotEmpty() || asked is PackOffers.Asking || asked is PackOffers.Failed) item(key = "languages") {
            Column {
                SectionLabel(stringResource(Res.string.language_languages))
                if (others.isNotEmpty() || asked is PackOffers.Asking) Card {
                    others.forEachIndexed { i, language ->
                        if (i > 0) Hairline()
                        val on = language.locale in installed
                        val size = language.pack?.let { packs[it] }?.size
                        val waiting = (switching != null && language.voices.any { it.id == switching }) ||
                            (work as? LanguageWork.Working)?.language == language
                        LanguageRow(
                            language,
                            detail = when {
                                language.pack == null -> stringResource(Res.string.language_built_in)
                                on -> stringResource(Res.string.language_on_glasses)
                                size != null -> byteWords(size)
                                else -> ""
                            },
                            action = if (on) stringResource(Res.string.language_use) else stringResource(Res.string.language_download),
                            enabled = ready && !busy,
                            waiting = waiting,
                        ) {
                            if (on) model.use(language.voices.first { it.id == language.defaultVoice }) else asking = language
                        }
                    }
                    if (asked is PackOffers.Asking) {
                        if (others.isNotEmpty()) Hairline()
                        RowFrame(stringResource(Res.string.language_asking), onClick = null, busy = true)
                    }
                }
                if (asked is PackOffers.Failed) {
                    Footnote(if (asked.unreachable) stringResource(Res.string.language_err_network) else stringResource(Res.string.language_offers_problem, asked.why))
                    ActionPill(stringResource(Res.string.try_again), { model.refreshOffers() }, Modifier.padding(start = 32.dp, top = 10.dp), quiet = true)
                }
            }
        }
        item(key = "partner_languages") {
            Column(Modifier.padding(top = 28.dp)) {
                Rows({
                    ValueRow(
                        stringResource(Res.string.language_partner), null,
                        onClick = if (ready && !busy) ({ pickingPhone = true }) else null,
                        busy = (work as? LanguageWork.Working)?.language?.partner == true || isPhoneVoice(switching),
                        dim = !ready,
                    )
                })
            }
        }
    }

    if (pickingPhone) {
        ChoiceSheet(
            stringResource(Res.string.language_partner),
            PARTNER_LANGUAGES.sortedBy { it.nativeName() }.map { Triple(it, it.nativeName(), it.localName().takeIf { n -> n != it.nativeName() }) },
            current?.takeIf { it.partner },
            onPick = { language ->
                if (language != current) {
                    model.use(language.voices.first())
                    // Asked on the way into phone languages, not again on each one.
                    if (!model.voicePhotos && current?.partner != true) askingPhotos = true
                }
            },
            onDismiss = { pickingPhone = false },
        )
    }

    if (askingPhotos) {
        ConfirmSheet(
            stringResource(Res.string.language_photos_title), null, stringResource(Res.string.features_turn_on),
            onConfirm = { model.allowVoicePhotos() },
            onDismiss = { askingPhotos = false },
            dismiss = stringResource(Res.string.gallery_not_now),
        )
    }

    asking?.let { language ->
        val size = language.pack?.let { packs[it] }?.size
        ConfirmSheet(
            stringResource(Res.string.language_confirm_title, language.nativeName()), size?.let { byteWords(it) },
            stringResource(Res.string.language_download),
            onConfirm = { model.install(language) },
            onDismiss = { asking = null },
        )
    }
}

@Composable
private fun WorkCard(work: LanguageWork, onCancel: () -> Unit, onDismiss: () -> Unit) {
    // The last work stays in the card while it animates out.
    var last by remember { mutableStateOf(work) }
    if (work !is LanguageWork.Idle) last = work
    AnimatedVisibility(work !is LanguageWork.Idle) {
        Card(Modifier.padding(vertical = 8.dp)) {
            Column(Modifier.padding(20.dp).animateContentSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                when (val shown = last) {
                    is LanguageWork.Working -> {
                        Text(shown.language.nativeName(), style = Visor.type.heading, color = Visor.colors.textPrimary)
                        val step = when (shown.step) {
                            LanguageWork.Step.CHECKING_PHONE -> stringResource(Res.string.language_checking_phone)
                            LanguageWork.Step.ASKING -> stringResource(Res.string.language_asking)
                            LanguageWork.Step.DOWNLOADING -> stringResource(Res.string.language_downloading)
                            LanguageWork.Step.SENDING -> stringResource(Res.string.language_sending)
                            LanguageWork.Step.SWITCHING -> stringResource(Res.string.language_switching)
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(step, style = Visor.type.body, color = Visor.colors.textSecondary, modifier = Modifier.weight(1f))
                            if (shown.total > 0) {
                                Text(
                                    "${byteWords(shown.done)} / ${byteWords(shown.total)}",
                                    style = Visor.type.readoutSmall, color = Visor.colors.textSecondary,
                                )
                            }
                        }
                        StepBar(shown)
                        if (shown.step != LanguageWork.Step.SWITCHING) ActionPill(stringResource(Res.string.cancel), onCancel, quiet = true)
                    }
                    is LanguageWork.Finished -> {
                        Done(stringResource(if (shown.language.partner) Res.string.language_partner_done else Res.string.language_done, shown.language.nativeName()), Visor.colors.textPrimary, onDismiss)
                        if (!shown.recognitionChecked) Text(stringResource(Res.string.language_recognition_unknown), style = Visor.type.body, color = Visor.colors.textSecondary)
                    }
                    is LanguageWork.Failed -> {
                        Done(stringResource(if (shown.language.partner) Res.string.language_partner_failed else Res.string.language_failed, shown.language.nativeName()), Visor.colors.signal, onDismiss)
                        val args = shown.args.map { if (it is ByteCount) byteWords(it.bytes) else it }
                        val why = shown.words?.let { stringResource(it, *args.toTypedArray()) } ?: shown.why.replaceFirstChar { it.uppercase() }
                        if (why.isNotEmpty()) Text(why, style = Visor.type.body, color = Visor.colors.textSecondary)
                    }
                    LanguageWork.Idle -> Unit
                }
            }
        }
    }
}

/** One bar: the download and the transfer fill it by bytes, the other steps are short. */
@Composable
private fun StepBar(work: LanguageWork.Working) {
    val within = if (work.total > 0) (work.done.toFloat() / work.total).coerceIn(0f, 1f) else 0f
    val target = when (work.step) {
        LanguageWork.Step.CHECKING_PHONE, LanguageWork.Step.ASKING -> 0.02f
        LanguageWork.Step.DOWNLOADING -> 0.02f + 0.48f * within
        LanguageWork.Step.SENDING -> 0.5f + 0.48f * within
        LanguageWork.Step.SWITCHING -> 0.99f
    }
    val shown by animateFloatAsState(target, tween(400), label = "language progress")
    ProgressBar(shown)
}

@Composable
private fun Done(text: String, color: Color, onDismiss: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(text, style = Visor.type.body, color = color, modifier = Modifier.weight(1f))
        ActionPill(stringResource(Res.string.language_ok), onDismiss)
    }
}

@Composable
private fun VoiceRow(voice: GlassesVoice, selected: Boolean, waiting: Boolean, enabled: Boolean, onPick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().semantics { this.selected = selected }.clickable(enabled = enabled && !selected, onClick = onPick).padding(horizontal = 16.dp, vertical = 13.dp)
            .alpha(if (enabled || selected || waiting) 1f else 0.4f),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(voice.label(), style = Visor.type.body, color = Visor.colors.textPrimary)
            if (voice.name != null) Text(voice.tone(), style = Visor.type.label, color = Visor.colors.textSecondary)
        }
        if (waiting) Spinner(Modifier.padding(start = 12.dp)) else ChoiceMark(selected, Modifier.padding(start = 12.dp))
    }
}

@Composable
private fun LanguageRow(language: GlassesLanguage, detail: String, action: String, enabled: Boolean, waiting: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = onClick).padding(horizontal = 16.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // The pill dims itself.
        Column(Modifier.weight(1f).alpha(if (enabled || waiting) 1f else 0.4f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(language.nativeName(), style = Visor.type.body, color = Visor.colors.textPrimary)
            val sub = listOf(language.localName().takeIf { it != language.nativeName() }, detail.ifEmpty { null }).filterNotNull().joinToString(" · ")
            if (sub.isNotEmpty()) Text(sub, style = Visor.type.label, color = Visor.colors.textSecondary)
        }
        if (waiting) {
            Spinner()
        } else {
            ActionPill(action, onClick, quiet = true, enabled = enabled)
        }
    }
}
