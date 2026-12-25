package com.macedonga.visor.log

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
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
import com.macedonga.visor.core.assistant.parseDay
import com.macedonga.visor.core.design.Visor
import com.macedonga.visor.gallery.dayTitle
import com.macedonga.visor.metaai.epochDays
import com.macedonga.visor.res.*
import com.macedonga.visor.res.Res
import com.macedonga.visor.settings.ConfirmSheet
import com.macedonga.visor.settings.Footnote
import com.macedonga.visor.settings.MONO
import com.macedonga.visor.settings.RoundIcon
import com.macedonga.visor.settings.SettingsPage
import com.macedonga.visor.settings.cardItems
import com.macedonga.visor.ui.VisorIcons
import com.macedonga.visor.ui.asHeading
import com.macedonga.visor.ui.stringResource

/**
 * The log as one card of lines, opened at the end: what matters is what just happened. [onSave] writes it to a file
 * the person picks, where the phone has such a window; [onShare] hands it to mail or chat.
 */
@Composable
fun EventLogPage(log: LogBook, onSave: (() -> Unit)?, onShare: () -> Unit) {
    val lines by log.lines.collectAsStateWithLifecycle()
    val list = rememberLazyListState()
    var clearing by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { if (lines.isNotEmpty()) list.scrollToItem(lines.size + 1) }

    SettingsPage(
        stringResource(Res.string.settings_event_log),
        light = 0.3f,
        list = list,
        actions = {
            if (onSave != null) RoundIcon(VisorIcons.Download, stringResource(Res.string.event_log_save), onSave)
            RoundIcon(VisorIcons.Share, stringResource(Res.string.event_log_share), onShare)
            RoundIcon(VisorIcons.Trash, stringResource(Res.string.event_log_clear), { clearing = true })
        },
        sheet = {
            if (clearing) {
                ConfirmSheet(
                    stringResource(Res.string.event_log_clear_title), null, stringResource(Res.string.event_log_clear),
                    onConfirm = { log.clear() },
                    onDismiss = { clearing = false },
                )
            }
        },
    ) {
        if (lines.isEmpty()) item(key = "empty") { Footnote(stringResource(Res.string.event_log_empty)) }
        // Keyed by place: the same line can come twice.
        cardItems(lines.withIndex().toList(), { it.index }) { LogRow(it.value) }
    }
}

/** `HH:mm:ss.SSS  what happened`: the time in the margin, a failure in the signal colour. A day is a heading. */
@Composable
private fun LogRow(line: String) {
    val colors = Visor.colors
    if (isLogDay(line)) {
        Text(
            dayTitle(epochDays(parseDay(line))), style = Visor.type.label, color = colors.textSecondary,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp).asHeading(),
        )
        return
    }
    val time = line.substringBefore("  ", "")
    val text = line.substringAfter("  ", line)
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
        Text(time.dropLast(4), style = MONO, color = colors.textTertiary, maxLines = 1, softWrap = false, modifier = Modifier.widthIn(min = 56.dp).padding(top = 3.dp))
        Spacer(Modifier.width(8.dp))
        Text(text, style = Visor.type.label, color = if (isTrouble(text)) colors.signal else colors.textPrimary)
    }
}
