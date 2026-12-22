package com.macedonga.visor.features

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.macedonga.visor.core.assistant.FocusStyle
import com.macedonga.visor.core.assistant.Hearing
import com.macedonga.visor.core.assistant.HearingCause
import com.macedonga.visor.core.assistant.HearingRefusal
import com.macedonga.visor.core.assistant.HearingRun
import com.macedonga.visor.core.assistant.HearingState
import com.macedonga.visor.res.*
import com.macedonga.visor.res.Res
import com.macedonga.visor.settings.LocalHost
import com.macedonga.visor.settings.PillsRow
import com.macedonga.visor.settings.Rows
import com.macedonga.visor.settings.SectionLabel
import com.macedonga.visor.settings.SettingsPage
import com.macedonga.visor.settings.SliderRow
import com.macedonga.visor.settings.ToggleRow
import com.macedonga.visor.settings.row
import com.macedonga.visor.settings.specOf
import com.macedonga.visor.settings.words
import com.macedonga.visor.ui.VisorIcons
import com.macedonga.visor.ui.stringResource
import kotlin.math.roundToInt
import org.jetbrains.compose.resources.StringResource

/** Conversation focus: start and stop, sound, Meta's lock and the touchpad shortcut. */
@Composable
fun ConversationFocusScreen(model: HearingModel) {
    val state by model.allow.collectAsStateWithLifecycle()
    val hearing by model.hearing.collectAsStateWithLifecycle()
    val tuning by model.focus.collectAsStateWithLifecycle()
    val feature = HearingPage.FOCUS
    val standing = state.focus
    val allowed = standing == Standing.ON
    val (style, volume) = tuning

    SettingsPage(stringResource(Res.string.feature_cf)) {
        item(key = "now") {
            val host = LocalHost.current
            // The minimum build focus needs is one of Meta's switches: read them once the glasses are there.
            LaunchedEffect(host.ready) {
                if (host.ready && !state.configRead && !state.busy) model.check()
            }
            FocusNow(hearing, standing, busy = state.busy, model)
        }
        if (allowed) item(key = "sound") {
            val host = LocalHost.current
            val locked = !host.ready
            Column {
                SectionLabel(stringResource(Res.string.cf_sound))
                Rows(
                    row {
                        PillsRow(
                            stringResource(Res.string.cf_style),
                            listOf(FocusStyle.STANDARD to stringResource(Res.string.cf_style_standard), FocusStyle.BOOSTED to stringResource(Res.string.cf_style_boosted)),
                            selected = hearing.style ?: style,
                            onPick = { model.tuneFocus(it, hearing.volume ?: volume) },
                            locked = locked,
                        )
                    },
                    row {
                        SliderRow(
                            stringResource(Res.string.cf_volume),
                            value = (hearing.volume ?: volume).toFloat(),
                            range = Hearing.MIN_VOLUME.toFloat()..Hearing.MAX_VOLUME.toFloat(),
                            steps = Hearing.MAX_VOLUME - Hearing.MIN_VOLUME - 1,
                            words = { v -> signed(v.roundToInt()) },
                            onDone = { model.tuneFocus(hearing.style ?: style, it.roundToInt()); true },
                            locked = locked,
                        )
                    },
                )
            }
        }
        if (allowed) item(key = "start") {
            val host = LocalHost.current
            val holds = model.holdStartsFocus(host.state)
            val onWear by model.focusOnWear.collectAsStateWithLifecycle()
            val before = host.settings.value(HOLD_KEY)?.let { specOf(host.settings, HOLD_KEY).words(it) }
            Column {
                SectionLabel(stringResource(Res.string.cf_start))
                Rows(
                    row {
                        ToggleRow(
                            stringResource(Res.string.cf_hold), holds,
                            onChange = { model.setHoldStartsFocus(it) },
                            sub = if (holds) null else before?.let { stringResource(Res.string.sum_controls_hold, it) },
                            locked = !host.ready, busy = HOLD_KEY in host.state.pending,
                        )
                    },
                    row { ToggleRow(stringResource(Res.string.cf_on_wear), onWear, onChange = model::setFocusOnWear) },
                )
            }
        }
        // Allowed, the switch at the foot is how to take it back; until then the card offers Allow.
        if (allowed && feature in state.held) item(key = "allow") {
            val host = LocalHost.current
            Column {
                SectionLabel(stringResource(Res.string.cf_allow_section))
                Rows(
                    row {
                        ToggleRow(
                            stringResource(Res.string.cf_allow), allowed,
                            onChange = { model.setAllowed(feature, it) },
                            locked = !host.ready, busy = standing == Standing.SENDING || state.busy,
                        )
                    },
                )
            }
        }
    }
}

/** Where conversation focus stands now, in a word and a line, with the one button that changes it. */
@Composable
private fun FocusNow(hearing: HearingState, standing: Standing, busy: Boolean, model: HearingModel) {
    val feature = HearingPage.FOCUS
    val allowed = standing == Standing.ON
    val run = hearing.runFor(feature)
    val paused = run.paused
    val title = when {
        standing == Standing.UNKNOWN -> Res.string.settings_not_read
        standing == Standing.UNAVAILABLE -> Res.string.features_unavailable
        !allowed -> Res.string.cf_now_locked
        run == HearingRun.ON -> Res.string.cf_now_on
        paused -> Res.string.cf_now_paused
        else -> Res.string.cf_now_off
    }
    val refusal = hearing.refusal?.takeIf { run != HearingRun.ON }
    val (sub, warn) = when {
        standing == Standing.REFUSED -> stringResource(Res.string.features_refused) to true
        !allowed -> null to false
        refusal != null -> stringResource(refusalWords(refusal)) to true
        run == HearingRun.ON -> listOfNotNull(
            hearing.style?.let { stringResource(if (it == FocusStyle.BOOSTED) Res.string.cf_style_boosted else Res.string.cf_style_standard) },
            hearing.volume?.let { stringResource(Res.string.cf_now_volume, signed(it)) },
        ).joinToString(" · ").ifEmpty { null } to false
        paused -> stringResource(causeWords(hearing.cause)) to false
        else -> null to false
    }
    val (label, act) = when {
        standing == Standing.UNKNOWN || standing == Standing.UNAVAILABLE -> Res.string.try_again to model::check
        !allowed -> Res.string.cf_allow_now to { model.setAllowed(feature, true) }
        run == HearingRun.ON -> Res.string.cf_stop to model::stop
        paused -> Res.string.cf_resume to model::resume
        else -> Res.string.cf_start_now to model::startFocus
    }
    NowCard(
        VisorIcons.Ear, lit = run == HearingRun.ON, title = stringResource(title), sub = sub, warn = warn,
        action = label, quiet = run == HearingRun.ON || standing == Standing.UNKNOWN || standing == Standing.UNAVAILABLE,
        busy = standing == Standing.SENDING || standing == Standing.CHECKING || (busy && !allowed),
        onAction = { act() },
    )
}

internal fun causeWords(cause: HearingCause): StringResource = when (cause) {
    HearingCause.PHONE_CALL -> Res.string.cf_paused_call
    HearingCause.MUSIC, HearingCause.STREAMING_AUDIO -> Res.string.cf_paused_audio
    HearingCause.LIVE_STREAMING -> Res.string.cf_paused_live
    HearingCause.CAPTURING_VIDEO -> Res.string.cf_paused_video
    HearingCause.THERMAL -> Res.string.cf_paused_warm
    HearingCause.TIMEOUT -> Res.string.cf_paused_timeout
    else -> Res.string.cf_paused
}

private fun refusalWords(refusal: HearingRefusal): StringResource = when (refusal) {
    HearingRefusal.NUX_REQUIRED -> Res.string.cf_refused_setup
    HearingRefusal.NO_ACCESS -> Res.string.cf_refused_access
    HearingRefusal.GEOGATED -> Res.string.cf_refused_region
    HearingRefusal.INVALID_DEVICE -> Res.string.cf_refused_device
    HearingRefusal.BT_REQUIRED -> Res.string.cf_refused_bluetooth
    else -> Res.string.cf_refused
}
