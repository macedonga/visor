package com.macedonga.visor.settings

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import com.macedonga.visor.ui.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.macedonga.visor.res.*
import com.macedonga.visor.res.Res
import com.macedonga.visor.core.assistant.AssistantPhase
import com.macedonga.visor.core.design.LightLook
import com.macedonga.visor.core.design.Mood
import com.macedonga.visor.core.design.Visor
import com.macedonga.visor.core.design.lookOf
import com.macedonga.visor.core.settings.asBool
import com.macedonga.visor.language.VOICE_KEY
import com.macedonga.visor.metaai.LocalAssistantPhone
import com.macedonga.visor.stage.LocalStage
import com.macedonga.visor.stage.StageCue
import com.macedonga.visor.stage.StoryPage
import com.macedonga.visor.stage.nod
import com.macedonga.visor.stage.shake
import com.macedonga.visor.ui.VisorIcons
import kotlinx.coroutines.delay

/** The enrolment on the stage: the phrase, three takes, the glasses' answer. */
@Composable
fun WakeWordPage(model: WakeWordModel) = SettingsHost(seeThrough = true) {
    val step by model.step.collectAsStateWithLifecycle()
    val phrase by model.phrase.collectAsStateWithLifecycle()
    val level by model.level.collectAsStateWithLifecycle()
    val stage = LocalStage.current
    val host = LocalHost.current
    val colors = Visor.colors
    var editing by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    DisposableEffect(model) {
        model.enter()
        onDispose { model.leave() }
    }

    val cue = remember { StageCue() }
    val take = step as? WakeStep.Take
    val recording = take?.recording == true
    cue.yaw = if (take != null) FRONT_YAW else 0f
    cue.orbit = step == WakeStep.Enrolling || step == WakeStep.Deleting
    cue.source = if (recording) "front" else null
    cue.inward = true
    cue.level = if (recording) 0.25f + 0.75f * level else 0f
    val look = when {
        recording -> LightLook(colors.lightNeutral, colors.lightWarm, level = 0.85f, spread = 1f, breathSeconds = 2.4f, breathDepth = 0.15f)
        step == WakeStep.Enrolling || step == WakeStep.Deleting -> lookOf(Mood.SEARCHING, colors).copy(breathSeconds = 2.2f)
        step is WakeStep.Failed || step is WakeStep.NotDeleted -> lookOf(Mood.FAR, colors)
        else -> lookOf(Mood.CONNECTED, colors)
    }
    // A take that came back with nothing, a take that counted, the end either way.
    val beat = when (val s = step) {
        is WakeStep.Take -> if (s.missed) "missed-${s.index}" else "take-${s.index}"
        else -> s::class.simpleName.orEmpty()
    }
    LaunchedEffect(beat) {
        when (val s = step) {
            is WakeStep.Take -> when {
                s.missed -> {
                    host.haptics.error()
                    stage.light.flicker()
                    stage.pose.shake()
                }
                s.index > 0 && !s.recording -> {
                    host.haptics.tick(0.7f)
                    stage.pose.nod()
                }
            }
            is WakeStep.Enrolled -> {
                host.haptics.connected()
                stage.light.flash()
                delay(400)
                stage.pose.nod()
            }
            WakeStep.Deleted -> host.haptics.done()
            is WakeStep.Failed, is WakeStep.NotDeleted -> {
                host.haptics.error()
                stage.light.flicker()
                stage.pose.shake()
            }
            else -> Unit
        }
    }

    StoryPage(
        stringResource(Res.string.ww_title), cue, look, if (take != null) 1f else 0.85f, step,
        key = { it::class to (it as? WakeStep.Take)?.index },
    ) { shown ->
        WakeStepContent(shown, phrase, model, edit = { editing = true }, delete = { deleting = true })
    }
    if (editing) {
        TextSheet(
            stringResource(Res.string.ww_phrase), phrase, onSave = model::setPhrase, onDismiss = { editing = false },
            hint = "Hey Jarvis", valid = { WakeWordModel.validPhrase(it) },
        )
    }
    if (deleting) {
        val enrolled by model.enrolled.collectAsStateWithLifecycle()
        ConfirmSheet(
            enrolled?.let { stringResource(Res.string.ww_delete_title, it) } ?: stringResource(Res.string.ww_delete_unknown), null,
            stringResource(Res.string.gallery_delete), onConfirm = model::delete, onDismiss = { deleting = false },
        )
    }
}

@Composable
private fun WakeStepContent(step: WakeStep, phrase: String, model: WakeWordModel, edit: () -> Unit, delete: () -> Unit) {
    val back = LocalBack.current
    // The step that is shown, not the newest: a take keeps its own words while the next one comes in.
    val current by model.step.collectAsStateWithLifecycle()
    when (step) {
        WakeStep.Phrase -> {
            val settings = LocalSettingsDeck.current.settings
            val phase by model.phase.collectAsStateWithLifecycle()
            val state by settings.state.collectAsStateWithLifecycle()
            val linked = phase == AssistantPhase.LISTENING || phase == AssistantPhase.THINKING || phase == AssistantPhase.SPEAKING
            val enrolled by model.enrolled.collectAsStateWithLifecycle()
            val on = (state.stored[CWW_KEY] ?: settings.value(CWW_KEY))?.let { asBool(it) } == true
            // Not beside another phrase just typed, which it would seem to delete.
            val deletable = (on || enrolled != null) && (phrase.isEmpty() || phrase == enrolled)
            StoryWords(stringResource(Res.string.ww_phrase_title), null)
            Box(Modifier.padding(top = 20.dp)) {
                ChoicePill(phrase.ifEmpty { stringResource(Res.string.ww_phrase) }, edit)
            }
            // The glasses use a custom phrase only in en_US.
            if (settings.value(VOICE_KEY)?.startsWith("en_US") != true) {
                Text(stringResource(Res.string.ww_english), style = Visor.type.label, color = Visor.colors.textSecondary, modifier = Modifier.padding(top = 12.dp))
            }
            val host = LocalHost.current
            // The headset fallback records with the phone's microphone permission: ask before the first take (#175).
            val begin = LocalAssistantPhone.current.askMicThen(model::begin)
            Row(Modifier.padding(top = 28.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                if (deletable) {
                    WidePill(stringResource(Res.string.gallery_delete), delete, quiet = true, enabled = host.ready && linked)
                    Spacer(Modifier.width(12.dp))
                }
                WidePill(stringResource(Res.string.ww_continue), begin, Modifier.weight(1f), enabled = linked && WakeWordModel.validPhrase(phrase))
            }
            when (phase) {
                AssistantPhase.OFF -> Res.string.ww_no_link
                AssistantPhase.WAITING -> Res.string.settings_locked
                else -> null
            }?.let { Text(stringResource(it), style = Visor.type.label, color = Visor.colors.textSecondary, modifier = Modifier.padding(top = 12.dp)) }
        }
        is WakeStep.Take -> {
            val live = (current as? WakeStep.Take)?.takeIf { it.index == step.index } ?: step
            val count = stringResource(Res.string.ww_take_count, live.index + 1, WakeWordModel.TAKES)
            TakeDots(live.index, Modifier.padding(bottom = 14.dp).clearAndSetSemantics { contentDescription = count })
            StoryWords(
                stringResource(Res.string.ww_take_title, phrase),
                when {
                    live.recording -> stringResource(Res.string.ww_listening)
                    live.missed -> stringResource(Res.string.ww_missed)
                    else -> null
                },
            ) {
                WidePill(stringResource(Res.string.ww_record), model::record, Modifier.fillMaxWidth(), enabled = !live.recording)
            }
        }
        WakeStep.Enrolling -> StoryWords(stringResource(Res.string.ww_enrolling), null)
        is WakeStep.Enrolled -> StoryWords(stringResource(Res.string.ww_done_title), stringResource(Res.string.ww_done_body, step.phrase)) {
            WidePill(stringResource(Res.string.done), back, Modifier.fillMaxWidth())
        }
        is WakeStep.Failed -> StoryWords(stringResource(Res.string.ww_failed_title), step.why ?: stringResource(step.fallback)) {
            WidePill(stringResource(Res.string.try_again), model::retry, Modifier.fillMaxWidth())
        }
        WakeStep.Deleting -> StoryWords(stringResource(Res.string.ww_deleting), null)
        WakeStep.Deleted -> StoryWords(stringResource(Res.string.ww_deleted), null) {
            WidePill(stringResource(Res.string.done), back, Modifier.fillMaxWidth())
        }
        is WakeStep.NotDeleted -> StoryWords(stringResource(Res.string.ww_delete_failed), step.why ?: stringResource(step.fallback)) {
            WidePill(stringResource(Res.string.try_again), model::delete, Modifier.fillMaxWidth())
        }
    }
}

/** Three takes: done ones white, the rest grey. */
@Composable
private fun TakeDots(done: Int, modifier: Modifier) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (k in 0 until WakeWordModel.TAKES) {
            val fill by animateColorAsState(if (k < done) Color.White else Visor.colors.control, tween(300), label = "dot")
            Box(Modifier.size(width = 22.dp, height = 4.dp).clip(RoundedCornerShape(2.dp)).background(fill))
        }
    }
}

/** The pair faces the viewer square on while it listens: rest is -24 degrees. */
private const val FRONT_YAW = 24f

/**
 * The custom wake word's row on the Meta AI page. The glasses' own switch says whether there is one (they set it when
 * an enrolment takes); the phrase is what Visor kept from that enrolment, if it saw the answer.
 */
@Composable
fun WakeWordRow(model: WakeWordModel, onClick: () -> Unit) {
    val settings = LocalSettingsDeck.current.settings
    val enrolled by model.enrolled.collectAsStateWithLifecycle()
    val state by settings.state.collectAsStateWithLifecycle()
    val on = (state.stored[CWW_KEY] ?: settings.value(CWW_KEY))?.let { asBool(it) }
    val value = when (on) {
        true -> enrolled ?: stringResource(Res.string.ww_on)
        false -> stringResource(Res.string.settings_not_set)
        null -> enrolled ?: stringResource(Res.string.settings_not_set)
    }
    NavRow(VisorIcons.Mic, stringResource(Res.string.ww_title), value, onClick = onClick, onCard = true)
}
