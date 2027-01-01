package com.macedonga.visor.shared

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.macedonga.visor.core.connection.CaptionsPhase
import com.macedonga.visor.core.connection.PrompterPhase
import com.macedonga.visor.display.DisplayTool
import com.macedonga.visor.display.ShelfCards
import com.macedonga.visor.display.captionsSummary
import com.macedonga.visor.display.wordCount
import com.macedonga.visor.res.*
import com.macedonga.visor.res.Res
import com.macedonga.visor.ui.pluralStringResource
import com.macedonga.visor.ui.stringResource

/** The tool cards on the home over a phone's [tools], as Android's shelf reads its own; only captions without a [display]. */
@Composable
fun PhoneShelf(tools: PhoneTools, onOpen: (DisplayTool) -> Unit, modifier: Modifier = Modifier, display: Boolean = true) {
    val text by tools.prompter.text.collectAsStateWithLifecycle()
    val prompter by tools.prompter.state.collectAsStateWithLifecycle()
    val glasses by tools.prompter.glasses.collectAsStateWithLifecycle()
    val captions by tools.captions.state.collectAsStateWithLifecycle()
    val choice by tools.captions.choice.collectAsStateWithLifecycle()
    val words = remember(text) { wordCount(text) }
    ShelfCards(
        prompter = when {
            prompter.phase == PrompterPhase.SHOWING -> stringResource(Res.string.prompter_on_glasses)
            words == 0 -> stringResource(Res.string.prompter_card_empty)
            else -> pluralStringResource(Res.plurals.prompter_words, words, words)
        },
        captions = if (captions.phase == CaptionsPhase.LIVE) stringResource(Res.string.captions_live) else captionsSummary(choice),
        gestures = glasses.device?.bandBattery?.let { stringResource(Res.string.gestures_card_battery, it) } ?: stringResource(Res.string.gestures_card),
        mirror = null,
        onOpen = onOpen,
        modifier = modifier,
        display = display,
    )
}
