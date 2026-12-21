package com.macedonga.visor.desktop.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.RepeatMode
import androidx.compose.foundation.Image
import androidx.compose.foundation.ScrollbarStyle
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isMetaPressed
import androidx.compose.ui.input.pointer.isShiftPressed
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.macedonga.visor.core.design.Visor
import com.macedonga.visor.core.link.LibraryItem
import com.macedonga.visor.core.link.LinkState
import com.macedonga.visor.desktop.App
import com.macedonga.visor.desktop.Os
import com.macedonga.visor.desktop.Platform
import com.macedonga.visor.desktop.T
import com.macedonga.visor.desktop.Thumbs
import com.macedonga.visor.desktop.WRITTEN
import com.macedonga.visor.desktop.fill
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlin.math.abs

/**
 * The phone's photos and videos by day. A click opens one, the mark on it picks it; the arrows walk the pictures and
 * Enter opens the one they stand on. [shown] is the one the viewer last showed: the walk goes on from there.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun Gallery(app: App, shown: String?, covered: Boolean, onOpen: (String) -> Unit) {
    val library by app.phone.library.collectAsState()
    val marks by app.ledger.marks.collectAsState()
    val fresh by app.importer.fresh.collectAsState()
    val now by app.importer.now.collectAsState()
    val state by app.phone.state.collectAsState()
    val choices by app.prefs.value.collectAsState()
    val online = state is LinkState.Connected
    val items = library.orEmpty()
    val days = remember(items) { items.groupBy { dayOf(it.time) }.toList() }
    var picked by remember { mutableStateOf(setOf<String>()) }
    // Where the arrows stand, and where a Shift click reaches from. Shown only once a key has moved it.
    var cursor by remember { mutableStateOf<String?>(null) }
    var walking by remember { mutableStateOf(false) }
    var anchor by remember { mutableStateOf<String?>(null) }
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val modifiers = LocalWindowInfo.current.keyboardModifiers
    fun size(by: Int) = app.prefs.change { it.copy(tile = (it.tile + by).coerceIn(MIN_TILE, MAX_TILE)) }

    BoxWithConstraints(Modifier.fillMaxSize().background(Visor.colors.canvas)) {
        // A wide window gets more pictures in a row, and somewhat larger ones.
        val room = maxWidth - SIDE * 2
        val wanted = choices.tile.dp * (1f + ((maxWidth - 1000.dp) / 2400.dp).coerceIn(0f, 1f) * 0.35f)
        val columns = ((room + GAP) / (wanted + GAP)).toInt().coerceAtLeast(2)
        val bands = remember(days, columns, room) { bands(days, columns, room) }
        val spots = remember(bands) { spots(bands) }
        LaunchedEffect(shown, spots) {
            if (shown != null) {
                cursor = shown
                // On the next frame: a list scrolled while the change that asked for it is still being applied
                // composes its new rows inside that, which Compose does not stand.
                withFrameNanos { }
                spots[shown]?.let { list.reveal(it.band, bands) }
            }
        }

        fun step(event: KeyEvent): Boolean {
            if (covered || event.type != KeyEventType.KeyDown || event.isAltPressed) return false
            if (event.isCommand) {
                when (event.key) {
                    Key.A -> picked = items.mapTo(HashSet()) { it.key }
                    Key.Equals, Key.Plus, Key.NumPadAdd -> size(TILE_STEP)
                    Key.Minus, Key.NumPadSubtract -> size(-TILE_STEP)
                    Key.Zero, Key.NumPad0 -> app.prefs.change { it.copy(tile = DEFAULT_TILE) }
                    else -> return false
                }
                return true
            }
            val at = cursor?.takeIf { it in spots }
            val next: String? = when (event.key) {
                Key.Escape -> {
                    if (picked.isEmpty()) return false
                    picked = emptySet()
                    return true
                }
                Key.Enter, Key.NumPadEnter -> {
                    if (at == null || !walking) return false
                    onOpen(at)
                    return true
                }
                Key.Spacebar -> {
                    if (at == null || !walking) return false
                    picked = if (at in picked) picked - at else picked + at
                    return true
                }
                Key.DirectionRight -> at?.let { key -> items.getOrNull(items.indexOfFirst { it.key == key } + 1)?.key ?: key } ?: items.firstOrNull()?.key
                Key.DirectionLeft -> at?.let { key -> items.getOrNull(items.indexOfFirst { it.key == key } - 1)?.key ?: key } ?: items.firstOrNull()?.key
                Key.DirectionDown -> at?.let { under(spots, bands, it, 1) } ?: items.firstOrNull()?.key
                Key.DirectionUp -> at?.let { under(spots, bands, it, -1) } ?: items.firstOrNull()?.key
                Key.MoveHome -> items.firstOrNull()?.key
                Key.MoveEnd -> items.lastOrNull()?.key
                else -> return false
            }
            if (next != null) {
                // Shift carries the selection along, from where the walk began.
                if (event.isShiftPressed) {
                    val from = anchor ?: at ?: next
                    anchor = from
                    picked = picked + between(items, from, next)
                } else {
                    anchor = next
                }
                cursor = next
                walking = true
                spots[next]?.let { spot -> scope.launch { list.reveal(spot.band, bands) } }
            }
            return true
        }
        KeyLayer(::step)
        // One slow breath for every tile whose picture is being made, so the grid waits together and does not shimmer.
        val breath by rememberInfiniteTransition().animateFloat(0f, 1f, infiniteRepeatable(tween(700, delayMillis = 0), RepeatMode.Reverse))

        Column(Modifier.fillMaxSize()) {
            // The gallery fills the window, and its title stands where every page's does, on its own gutter.
            Row(
                Modifier.fillMaxWidth().padding(horizontal = SIDE).padding(top = Frame.TOP, bottom = Frame.TITLE_GAP).height(38.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    if (picked.isEmpty()) T.gallery else T.selected.fill(picked.size), style = Visor.type.display, color = Visor.colors.textPrimary,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                )
                if (picked.isNotEmpty()) {
                    Pill(T.clear, { picked = emptySet() }, quiet = true)
                    val chosen = items.filter { it.key in picked && !app.ledger.has(it, marks) }
                    Pill(T.importCount.fill(chosen.size), {
                        app.importer.add(chosen)
                        picked = emptySet()
                    }, enabled = online && chosen.isNotEmpty())
                } else if (fresh.isNotEmpty() && now == null) {
                    Pill(T.importCount.fill(fresh.size), { app.importer.add(fresh) }, enabled = online)
                }
            }
            when {
                // Nothing known and nothing here yet: the list is on its way, or the phone is away and can be asked.
                library == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    val asking = held(app.link.asking.collectAsState().value)
                    val phone = (state as? LinkState.Searching)?.phone?.name ?: (state as? LinkState.Refused)?.phone?.name
                    if (online) Spinner(18.dp, Visor.colors.textSecondary)
                    else if (phone != null) Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(T.phoneAway.fill(phone), style = Visor.type.body, color = Visor.colors.textSecondary)
                        Pill(T.tryAgain, { app.link.ask() }, Modifier.padding(top = 16.dp), quiet = true, busy = asking)
                    }
                }
                items.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(T.galleryEmpty, style = Visor.type.body, color = Visor.colors.textSecondary)
                }
                else -> Box(
                    Modifier.fillMaxSize().onPointerEvent(PointerEventType.Scroll) { event ->
                        // With the command key, the wheel sizes the pictures, as in a file manager.
                        val mods = event.keyboardModifiers
                        val dy = event.changes.firstOrNull()?.scrollDelta?.y ?: 0f
                        if (dy != 0f && (if (Platform.os == Os.MAC) mods.isMetaPressed else mods.isCtrlPressed)) {
                            size(if (dy < 0) TILE_STEP else -TILE_STEP)
                            event.changes.forEach { it.consume() }
                        }
                    },
                ) {
                    LazyColumn(Modifier.fillMaxSize(), list, contentPadding = PaddingValues(start = SIDE, end = SIDE, bottom = 96.dp)) {
                        items(bands, key = { it.key }) { band ->
                            Row(Modifier.padding(top = if (band.head) 22.dp else 0.dp, bottom = if (band.head) 10.dp else GAP)) {
                                band.runs.forEachIndexed { n, run ->
                                    if (n > 0) Spacer(Modifier.width(run.start - band.runs[n - 1].let { it.start + it.width }))
                                    if (band.head) {
                                        // A day that runs on from the row before is named again, quietly: no picture is without its day.
                                        Text(
                                            dayWords(run.day, short = run.width < NAME_ROOM), maxLines = 1,
                                            style = if (run.named) Visor.type.heading else Visor.type.label,
                                            color = if (run.named) Visor.colors.textPrimary else Visor.colors.textTertiary,
                                            overflow = TextOverflow.Ellipsis, modifier = Modifier.width(run.width).alignByBaseline(),
                                        )
                                    } else Row(Modifier.width(run.width), horizontalArrangement = Arrangement.spacedBy(GAP)) {
                                        for (item in run.items) key(item.key) {
                                            Tile(
                                                app.thumbs, item, Modifier.size(band.tile), imported = app.ledger.has(item, marks), online = online, breath = breath, picked = item.key in picked,
                                                picking = picked.isNotEmpty(), here = walking && cursor == item.key,
                                                onPick = {
                                                    picked = if (item.key in picked) picked - item.key else picked + item.key
                                                    anchor = item.key
                                                    cursor = item.key
                                                    walking = false
                                                },
                                                onClick = {
                                                    walking = false
                                                    cursor = item.key
                                                    when {
                                                        modifiers.isShiftPressed -> picked = picked + between(items, anchor ?: item.key, item.key)
                                                        (if (Platform.os == Os.MAC) modifiers.isMetaPressed else modifiers.isCtrlPressed) || picked.isNotEmpty() -> {
                                                            picked = if (item.key in picked) picked - item.key else picked + item.key
                                                            anchor = item.key
                                                        }
                                                        else -> onOpen(item.key)
                                                    }
                                                },
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                    VerticalScrollbar(
                        rememberScrollbarAdapter(list), Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(vertical = 6.dp, horizontal = 4.dp),
                        style = BAR,
                    )
                }
            }
        }
    }
}

/**
 * One row of the gallery: the names of the days in it, or their pictures under them. The pictures run on like words
 * on a page, one day after the other with a gap between them, so every row is full to the window's edge however few
 * pictures a day has. [tile] is the side of a picture in this row: a row gives the room of its gaps out of its pictures.
 */
private class Band(val head: Boolean, val runs: List<Run>, val tile: Dp) {
    val key = (if (head) "day-" else "row-") + runs.first().items.first().key
}

/** One day's pictures in one row, from [start] across it. [named] where the day begins; it runs on from the row before otherwise. */
private class Run(val day: LocalDate, val items: List<LibraryItem>, val named: Boolean, val start: Dp, val width: Dp)

private fun bands(days: List<Pair<LocalDate, List<LibraryItem>>>, columns: Int, room: Dp): List<Band> {
    val out = ArrayList<Band>()
    var row = ArrayList<Triple<LocalDate, List<LibraryItem>, Boolean>>()
    var held = 0
    fun end() {
        if (row.isEmpty()) return
        val gaps = row.size - 1
        val tile = (room - DAY_GAP * gaps - GAP * (columns - 1 - gaps)) / columns
        var left = 0.dp
        val runs = row.map { (day, items, named) ->
            val width = tile * items.size + GAP * (items.size - 1)
            Run(day, items, named, left, width).also { left += width + DAY_GAP }
        }
        if (row.any { it.third }) out += Band(true, runs, tile)
        out += Band(false, runs, tile)
        row = ArrayList()
        held = 0
    }
    for ((day, items) in days) {
        var left = items
        var named = true
        while (left.isNotEmpty()) {
            if (held == columns) end()
            val here = left.take(columns - held)
            row += Triple(day, here, named)
            held += here.size
            left = left.drop(here.size)
            named = false
        }
    }
    end()
    return out
}

/** Where a picture is: its row, and the middle of it across the row, for the arrows up and down. */
private class Spot(val band: Int, val x: Dp)

private fun spots(bands: List<Band>): Map<String, Spot> {
    val out = HashMap<String, Spot>()
    bands.forEachIndexed { n, band ->
        if (band.head) return@forEachIndexed
        for (run in band.runs) run.items.forEachIndexed { i, item -> out[item.key] = Spot(n, run.start + (band.tile + GAP) * i + band.tile / 2) }
    }
    return out
}

/** The picture a row up or down from [from]: the one nearest to straight above or below it. */
private fun under(spots: Map<String, Spot>, bands: List<Band>, from: String, by: Int): String {
    val here = spots[from] ?: return from
    var n = here.band + by
    while (n in bands.indices && bands[n].head) n += by
    val row = bands.getOrNull(n) ?: return from
    return row.runs.flatMap { it.items }.minByOrNull { item -> spots[item.key]?.let { abs((it.x - here.x).value) } ?: Float.MAX_VALUE }?.key ?: from
}

/** Scrolls so the row at [band] is in view, with its day's name when that is right over it, and no further. */
private suspend fun LazyListState.reveal(band: Int, bands: List<Band>) {
    val named = if (bands.getOrNull(band - 1)?.head == true) band - 1 else band
    val seen = layoutInfo.visibleItemsInfo
    val row = seen.firstOrNull { it.index == band }
    val first = seen.firstOrNull { it.index == named }
    val top = layoutInfo.viewportStartOffset
    val bottom = layoutInfo.viewportEndOffset - layoutInfo.afterContentPadding
    when {
        row == null -> scrollToItem(named)
        (first ?: row).offset < top -> animateScrollBy(((first ?: row).offset - top - REVEAL_PX).toFloat())
        first == null -> animateScrollToItem(named)
        row.offset + row.size > bottom -> animateScrollBy((row.offset + row.size - bottom + REVEAL_PX).toFloat())
    }
}

private fun between(items: List<LibraryItem>, a: String, b: String): Set<String> {
    val i = items.indexOfFirst { it.key == a }
    val j = items.indexOfFirst { it.key == b }
    if (i < 0 || j < 0) return setOf(b)
    return items.subList(minOf(i, j), maxOf(i, j) + 1).mapTo(HashSet()) { it.key }
}

val BAR = ScrollbarStyle(
    minimalHeight = 32.dp, thickness = 6.dp, shape = RoundedCornerShape(50), hoverDurationMillis = 200,
    unhoverColor = Color.White.copy(alpha = 0.12f), hoverColor = Color.White.copy(alpha = 0.3f),
)

@Composable
private fun Tile(
    thumbs: Thumbs, item: LibraryItem, modifier: Modifier, imported: Boolean, online: Boolean, breath: Float, picked: Boolean, picking: Boolean, here: Boolean,
    onPick: () -> Unit, onClick: () -> Unit,
) {
    val touch = remember { MutableInteractionSource() }
    val hovered by touch.collectIsHoveredAsState()
    var picture by remember(item.key) { mutableStateOf(thumbs.held(item)) }
    // There from the first frame, or come later: only one that comes later fades in.
    val had = remember(item.key) { picture != null }
    var making by remember(item.key) { mutableStateOf(picture == null) }
    // Asked again once it is imported, and once the phone is back: from then on there is somewhere to make it from.
    LaunchedEffect(item.key, imported, online) {
        if (picture == null) {
            making = true
            picture = thumbs.get(item)
            making = false
        }
    }
    val shown by animateFloatAsState(if (picture != null) 1f else 0f, tween(if (had) 0 else 120))
    Box(
        modifier.background(Visor.colors.raised).hoverable(touch).pointerHoverIcon(PointerIcon.Hand)
            .clickable(touch, null, onClick = onClick),
    ) {
        if (picture == null) {
            // Being made: the whole grid breathes on one clock once the wait is long. With nowhere to make it from,
            // a still tile that says where the picture is.
            val reachable = imported || online
            if (making && reachable) Box(Modifier.fillMaxSize().background(Color.White.copy(alpha = 0.03f * breath)))
            else Icon(
                if (!imported && !item.onPhone) Icons.Glasses else if (!imported && !online) Icons.Phone else if (item.type == LibraryItem.VIDEO) Icons.Play else Icons.Gallery,
                null, Modifier.align(Alignment.Center).size(18.dp), tint = Visor.colors.textTertiary,
            )
        }
        picture?.let { Image(it, null, Modifier.fillMaxSize().graphicsLayer { alpha = shown }, contentScale = ContentScale.Crop) }
        if (hovered && !picked) Box(Modifier.fillMaxSize().background(Color.White.copy(alpha = 0.06f)))
        if (picked) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.35f)).border(2.dp, Visor.colors.textPrimary))
        // Where the arrows stand.
        if (here) Box(Modifier.fillMaxSize().border(2.dp, Color.White).padding(2.dp).border(1.dp, Color.Black.copy(alpha = 0.6f)))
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
            if (item.type == LibraryItem.VIDEO) Badge(if (item.durationMs > 0) clock(item.durationMs) else null, Icons.Play, T.video)
            if (item.type == LibraryItem.LIVE) Badge(null, Icons.Live, T.livePhoto)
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

private fun dayOf(time: Long): LocalDate = Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()).toLocalDate()

private fun dayWords(day: LocalDate, short: Boolean = false): String {
    val today = LocalDate.now()
    return when (day) {
        today -> T.today
        today.minusDays(1) -> T.yesterday
        else -> day.format(DateTimeFormatter.ofLocalizedDate(if (short) FormatStyle.MEDIUM else FormatStyle.LONG).withLocale(WRITTEN))
    }
}

private val GAP: Dp = 3.dp
// Between two days in one row, and the least room a day's name wants written out in full.
private val DAY_GAP: Dp = 28.dp
private val NAME_ROOM: Dp = 150.dp
private const val DEFAULT_TILE = 176
private const val MIN_TILE = 112
private const val MAX_TILE = 336
private const val TILE_STEP = 32
private const val REVEAL_PX = 24
