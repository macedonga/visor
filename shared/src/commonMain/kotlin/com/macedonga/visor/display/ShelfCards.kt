package com.macedonga.visor.display

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.macedonga.visor.core.design.Visor
import com.macedonga.visor.res.*
import com.macedonga.visor.res.Res
import com.macedonga.visor.settings.CARD_RADIUS
import com.macedonga.visor.ui.VisorIcons
import com.macedonga.visor.ui.stringResource

/** What the home's tool cards open; captions and translation are for every pair, the rest for a Display. */
enum class DisplayTool { TELEPROMPTER, CAPTIONS, GESTURES, MIRROR }

/** The tools on the home: a card each, with what it holds now; [mirror] is null on a phone without the mirror, and only the captions card shows without a [display]. */
@Composable
fun ShelfCards(prompter: String, captions: String, gestures: String, mirror: String?, onOpen: (DisplayTool) -> Unit, modifier: Modifier = Modifier, display: Boolean = true) {
    LazyRow(modifier, contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (display) item(key = "prompter") { ToolCard(VisorIcons.Lines, stringResource(Res.string.prompter_title), prompter, onClick = { onOpen(DisplayTool.TELEPROMPTER) }) }
        item(key = "captions") { ToolCard(VisorIcons.Captions, stringResource(Res.string.captions_title), captions, onClick = { onOpen(DisplayTool.CAPTIONS) }) }
        if (display) item(key = "gestures") { ToolCard(VisorIcons.Band, stringResource(Res.string.gestures_title), gestures, onClick = { onOpen(DisplayTool.GESTURES) }) }
        if (display && mirror != null) item(key = "mirror") { ToolCard(VisorIcons.Mirror, stringResource(Res.string.mirror_title), mirror, onClick = { onOpen(DisplayTool.MIRROR) }) }
    }
}

@Composable
private fun ToolCard(icon: ImageVector, title: String, status: String, onClick: () -> Unit) {
    Column(
        Modifier
            .width(CARD_WIDTH)
            .clip(RoundedCornerShape(CARD_RADIUS))
            .background(Visor.colors.raised)
            .clickable(onClick = onClick)
            .padding(18.dp),
    ) {
        Icon(icon, null, Modifier.size(22.dp), tint = Visor.colors.textPrimary)
        Spacer(Modifier.height(28.dp))
        BasicText(
            title,
            style = Visor.type.heading.copy(color = Visor.colors.textPrimary),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            autoSize = TextAutoSize.StepBased(minFontSize = 15.sp, maxFontSize = Visor.type.heading.fontSize, stepSize = 1.sp),
        )
        Spacer(Modifier.height(2.dp))
        Text(status, style = Visor.type.label, color = Visor.colors.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

private val CARD_WIDTH = 160.dp
