package com.macedonga.visor.display

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.macedonga.visor.R
import com.macedonga.visor.band.BandLink
import com.macedonga.visor.core.connection.Captions
import com.macedonga.visor.core.connection.CaptionsPhase
import com.macedonga.visor.core.connection.GlassesConnection
import com.macedonga.visor.core.connection.PrompterPhase
import com.macedonga.visor.core.connection.Teleprompter
import com.macedonga.visor.core.media.Screencast
import com.macedonga.visor.core.media.ScreencastPhase
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

@HiltViewModel
class ShelfModel @Inject constructor(
    val script: PrompterScript,
    val prompter: Teleprompter,
    val band: BandLink,
    val connection: GlassesConnection,
    val captions: Captions,
    val captionsChoices: CaptionsChoices,
    val screencast: Screencast,
) : ViewModel()

/** The shared cards over what Android's teleprompter, captions, band and mirror hold now. */
@Composable
fun DisplayShelf(onOpen: (DisplayTool) -> Unit, modifier: Modifier = Modifier, display: Boolean = true, model: ShelfModel = hiltViewModel()) {
    val text by model.script.text.collectAsStateWithLifecycle()
    val prompter by model.prompter.state.collectAsStateWithLifecycle()
    val band by model.band.state.collectAsStateWithLifecycle()
    val glasses by model.connection.state.collectAsStateWithLifecycle()
    val captions by model.captions.state.collectAsStateWithLifecycle()
    val choice by model.captionsChoices.choice.collectAsStateWithLifecycle()
    val mirror by model.screencast.state.collectAsStateWithLifecycle()
    val bandBattery = glasses.device?.bandBattery ?: band.battery
    val words = remember(text) { wordCount(text) }
    ShelfCards(
        prompter = when {
            prompter.phase == PrompterPhase.SHOWING -> stringResource(R.string.prompter_on_glasses)
            words == 0 -> stringResource(R.string.prompter_card_empty)
            else -> pluralStringResource(R.plurals.prompter_words, words, words)
        },
        captions = if (captions.phase == CaptionsPhase.LIVE) stringResource(R.string.captions_live) else captionsSummary(choice),
        gestures = bandBattery?.let { stringResource(R.string.gestures_card_battery, it) } ?: stringResource(R.string.gestures_card),
        mirror = if (mirror.phase == ScreencastPhase.LIVE) stringResource(R.string.mirror_live) else stringResource(R.string.sum_off),
        onOpen = onOpen,
        modifier = modifier,
        display = display,
    )
}
