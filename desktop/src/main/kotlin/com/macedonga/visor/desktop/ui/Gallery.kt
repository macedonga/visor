package com.macedonga.visor.desktop.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.ScrollbarStyle
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusTarget
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import com.macedonga.visor.core.design.Visor
import com.macedonga.visor.core.link.LibraryItem
import com.macedonga.visor.core.link.LinkState
import com.macedonga.visor.desktop.App
import com.macedonga.visor.desktop.T
import com.macedonga.visor.desktop.Thumbs
import com.macedonga.visor.desktop.fill
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** The phone's photos and videos by day. A click picks, a second click on the picture opens it large. */
@Composable
fun Gallery(app: App) {
    val library by app.phone.library.collectAsState()
    val marks by app.ledger.marks.collectAsState()
    val fresh by app.importer.fresh.collectAsState()
    val now by app.importer.now.collectAsState()
    val state by app.phone.state.collectAsState()
    val online = state is LinkState.Connected
    var picked by remember { mutableStateOf(setOf<String>()) }
    var open by remember { mutableStateOf<LibraryItem?>(null) }
    val items = library.orEmpty()
    val days = remember(items) { items.groupBy { dayOf(it.time) }.toList() }
    val grid = rememberLazyGridState()

    Box(Modifier.fillMaxSize().background(Visor.colors.canvas)) {
        Column(Modifier.fillMaxSize()) {
            PageTitle(if (picked.isEmpty()) T.gallery else T.selected.fill(picked.size), Modifier.padding(horizontal = SIDE)) {
                if (picked.isNotEmpty()) {
                    Pill(T.clear, { picked = emptySet() }, quiet = true, small = true)
                    val chosen = items.filter { it.key in picked && !app.ledger.has(it, marks) }
                    Pill(T.importCount.fill(chosen.size), {
                        app.importer.add(chosen)
                        picked = emptySet()
                    }, small = true, enabled = online && chosen.isNotEmpty())
                } else if (fresh.isNotEmpty() && now == null) {
                    Pill(T.importCount.fill(fresh.size), { app.importer.add(fresh) }, small = true, enabled = online)
                }
            }
            LinkTrouble(app, Modifier.padding(horizontal = SIDE).padding(bottom = 14.dp))
            when {
                library == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { if (online) Spinner() }
                items.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(T.galleryEmpty, style = Visor.type.body, color = Visor.colors.textSecondary)
                }
                else -> Box(Modifier.fillMaxSize()) {
                    LazyVerticalGrid(
                        GridCells.Adaptive(150.dp), Modifier.fillMaxSize(), grid,
                        contentPadding = PaddingValues(start = SIDE, end = SIDE, bottom = 96.dp),
                        horizontalArrangement = Arrangement.spacedBy(2.dp), verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        for ((day, ofDay) in days) {
                            item(key = "day-$day", span = { GridItemSpan(maxLineSpan) }) {
                                Text(dayWords(day), style = Visor.type.heading, color = Visor.colors.textPrimary, modifier = Modifier.padding(top = 20.dp, bottom = 10.dp))
                            }
                            items(ofDay, key = { it.key }) { item ->
                                Tile(
                                    app.thumbs, item, imported = app.ledger.has(item, marks), picked = item.key in picked, picking = picked.isNotEmpty(),
                                    onPick = { picked = if (item.key in picked) picked - item.key else picked + item.key },
                                    onOpen = { open = item },
                                )
                            }
                        }
                    }
                    VerticalScrollbar(
                        rememberScrollbarAdapter(grid), Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(vertical = 6.dp, horizontal = 4.dp),
                        style = BAR,
                    )
                }
            }
        }
        AnimatedVisibility(open != null, enter = fadeIn(), exit = fadeOut()) {
            open?.let { item -> Large(app.thumbs, item) { open = null } }
        }
    }
}

val BAR = ScrollbarStyle(
    minimalHeight = 32.dp, thickness = 6.dp, shape = RoundedCornerShape(50), hoverDurationMillis = 200,
    unhoverColor = Color.White.copy(alpha = 0.12f), hoverColor = Color.White.copy(alpha = 0.3f),
)

@Composable
private fun Tile(thumbs: Thumbs, item: LibraryItem, imported: Boolean, picked: Boolean, picking: Boolean, onPick: () -> Unit, onOpen: () -> Unit) {
    val touch = remember { MutableInteractionSource() }
    val hovered by touch.collectIsHoveredAsState()
    var picture by remember(item.key) { mutableStateOf(thumbs.held(item.key)) }
    LaunchedEffect(item.key) { if (picture == null) picture = thumbs.get(item.key) }
    Box(
        Modifier.aspectRatio(1f).background(Visor.colors.raised).hoverable(touch).pointerHoverIcon(PointerIcon.Hand)
            .clickable(touch, null) { if (picking) onPick() else onOpen() },
    ) {
        picture?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
        if (picked) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.35f)).border(2.dp, Visor.colors.textPrimary))
        // The mark that picks: there on the way over a picture, and on every picture once one is picked.
        if (hovered || picking) {
            Box(
                Modifier.padding(8.dp).size(22.dp).clip(CircleShape)
                    .background(if (picked) Visor.colors.textPrimary else Color.Black.copy(alpha = 0.35f))
                    .border(1.5.dp, Color.White, CircleShape)
                    .clickable(remember { MutableInteractionSource() }, null, onClick = onPick),
                contentAlignment = Alignment.Center,
            ) {
                if (picked) Icon(Icons.Check, null, Modifier.size(14.dp), tint = Visor.colors.canvas)
            }
        }
        Row(Modifier.align(Alignment.BottomStart).padding(8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (item.type == LibraryItem.VIDEO) Badge(if (item.durationMs > 0) clock(item.durationMs) else null, Icons.Play, null)
            if (!item.onPhone) Badge(null, Icons.Glasses, T.onGlasses)
        }
        if (imported) Box(Modifier.align(Alignment.BottomEnd).padding(8.dp)) { Badge(null, Icons.Check, T.imported) }
    }
}

@Composable
private fun Badge(text: String?, icon: ImageVector, description: String?) {
    Row(
        Modifier.clip(RoundedCornerShape(50)).background(Color.Black.copy(alpha = 0.55f)).padding(horizontal = 6.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, description, Modifier.size(12.dp), tint = Color.White)
        if (text != null) Text(text, style = Visor.type.label, color = Color.White, modifier = Modifier.padding(start = 3.dp))
    }
}

/** One picture over the whole page. Escape or a click closes it. */
@Composable
private fun Large(thumbs: Thumbs, item: LibraryItem, onClose: () -> Unit) {
    var picture by remember(item.key) { mutableStateOf<ImageBitmap?>(thumbs.held(item.key)) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(item.key) {
        focus.requestFocus()
        thumbs.get(item.key, Thumbs.LARGE)?.let { picture = it }
    }
    Box(
        Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.94f))
            .focusRequester(focus).focusTarget()
            .onKeyEvent { if (it.type == KeyEventType.KeyDown && it.key == Key.Escape) { onClose(); true } else false }
            .clickable(remember { MutableInteractionSource() }, null, onClick = onClose),
        contentAlignment = Alignment.Center,
    ) {
        picture?.let { Image(it, null, Modifier.fillMaxSize().padding(36.dp), contentScale = ContentScale.Fit) } ?: Spinner()
        RoundIcon(Icons.Close, T.close, onClose, Modifier.align(Alignment.TopEnd).padding(14.dp), fill = Color.White.copy(alpha = 0.08f))
        Text(item.name, style = Visor.type.label, color = Visor.colors.textSecondary, modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp))
    }
}

private fun dayOf(time: Long): LocalDate = Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()).toLocalDate()

private fun dayWords(day: LocalDate): String {
    val today = LocalDate.now()
    return when (day) {
        today -> T.today
        today.minusDays(1) -> T.yesterday
        else -> day.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG))
    }
}

private fun clock(ms: Long): String {
    val s = ms / 1000
    return "%d:%02d".format(s / 60, s % 60)
}
