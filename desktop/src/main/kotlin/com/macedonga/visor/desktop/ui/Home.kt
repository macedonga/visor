package com.macedonga.visor.desktop.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.sp
import com.macedonga.visor.core.design.Mood
import com.macedonga.visor.core.design.Visor
import com.macedonga.visor.core.link.LibraryItem
import com.macedonga.visor.core.link.LinkState
import com.macedonga.visor.desktop.App
import com.macedonga.visor.desktop.LiveState
import com.macedonga.visor.desktop.Platform
import com.macedonga.visor.desktop.T
import com.macedonga.visor.desktop.Thumbs
import com.macedonga.visor.desktop.fill

/**
 * The pair on show under its light, what the phone says of it, and what is new to bring over. [serial] is the pair
 * picked in the rail; null is the pair in use.
 */
@Composable
fun Home(app: App, serial: String?, onPage: (Page) -> Unit) {
    val state by app.phone.state.collectAsState()
    val home by app.phone.home.collectAsState()
    val status by app.phone.status.collectAsState()
    val fresh by app.importer.fresh.collectAsState()
    val now by app.importer.now.collectAsState()
    val missed by app.importer.missed.collectAsState()
    val online = state is LinkState.Connected
    val pair = shown(app, serial)
    val light = LocalLight.current
    val switching = rememberSwitch(app)
    val asking = held(app.link.asking.collectAsState().value)
    // The phone not answering is the pair's state here, with the one thing to do about it.
    val late = away(state)
    val lost = !online && !asking && (late || state is LinkState.Refused)
    // Said only when there is something to do or to follow.
    val importing = !pair.other && (now != null || missed.isNotEmpty() || fresh.isNotEmpty())

    BoxWithConstraints(Modifier.fillMaxSize().background(Visor.colors.canvas)) {
        // One group on one axis, the page's middle, where every page's column is: the pair over its light, its name,
        // its state and its batteries.
        val axis = maxWidth / 2
        // What is new comes on a shelf at the foot, with its pictures where there is the height for them. Its room is
        // taken from the stage only while it is there.
        val pictured = maxHeight >= TALL && now == null && missed.isEmpty()
        val shelfRoom by animateDpAsState(if (!importing) 0.dp else if (pictured) SHELF_PICTURED else SHELF_LINE, tween(260))
        val readings = pair.battery != null || pair.case != null
        val under = WORDS_ROOM + (if (readings) READINGS_ROOM else 0.dp) + (if (pair.other || !online) CONNECT_ROOM else 0.dp)
        val stage = maxHeight - shelfRoom
        val pairWidth = min(maxWidth * 0.52f, (stage - 346.dp) * 1.5f).coerceIn(MIN_PAIR, MAX_PAIR)
        val pairHeight = pairWidth / STILL_ASPECT
        val top = ((stage - pairHeight - under) * 0.45f).coerceAtLeast(16.dp)
        // The phone's pool, in metres on its stage, at the scale of the pair.
        val metre = STILL_METRE * (pairWidth / maxWidth)
        LightPool(
            light,
            center = Offset(axis / maxWidth, (top + pairHeight * STILL_POOL_Y) / maxWidth),
            radius = Size(POOL_METRES.width * metre, POOL_METRES.height * metre),
            contact = Size(CONTACT_METRES.width * metre, CONTACT_METRES.height * metre),
            modifier = Modifier.fillMaxSize(),
        )
        Column(Modifier.align(Alignment.TopCenter).padding(top = top), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.size(pairWidth, pairHeight)) {
                // The pair in use stands as it does on the phone's Home, for as long as it is on show here.
                val inUse = !pair.other && online
                DisposableEffect(inUse) {
                    if (inUse) app.phone.watch(true)
                    onDispose { if (inUse) app.phone.watch(false) }
                }
                LivePair(pair.pair?.look, pair.closed, pair.mood, light, app.phone.poses.takeIf { inUse }, Modifier.fillMaxSize())
            }
            Text(
                pair.name, style = Visor.type.display, color = Visor.colors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = PAIR_GAP).padding(horizontal = SIDE),
            )
            // The camera live for this computer is the pair's state too, as the rail's head says it.
            val filming = app.live.state.collectAsState().value is LiveState.On && online && !pair.other
            val phone = (state as? LinkState.Searching)?.phone?.name ?: (state as? LinkState.Refused)?.phone?.name
            val words = when {
                state is LinkState.Refused && !asking -> T.refused
                !online -> if (lost && phone != null) T.phoneAway.fill(phone) else T.looking
                pair.other -> pair.seen?.takeIf { it > 0 }?.let { T.seenAgo.fill(ago(it)) } ?: T.notConnected
                filming -> T.liveNow
                status == null && home == null -> ""
                else -> moodWords(pair.mood)
            }
            Text(
                words, style = Visor.type.body,
                color = if (filming || (pair.mood == Mood.RECORDING && online && !pair.other) || (state is LinkState.Refused && !asking)) Visor.colors.signal else Visor.colors.textSecondary,
                modifier = Modifier.padding(top = 8.dp),
            )
            if (readings) Row(Modifier.padding(top = GROUP_GAP), horizontalArrangement = Arrangement.spacedBy(72.dp)) {
                pair.battery?.let { Reading("$it%", T.glasses, low = pair.live && it <= CRITICAL_PERCENT && !pair.charging, pair.live, pair.charging) }
                pair.case?.let { Reading("$it%", T.caseBattery, low = false, pair.live, pair.caseCharging) }
            }
            // One button under the pair, the one thing to do: ask the phone again, or make this pair the one in use.
            if (!online) {
                Pill(T.tryAgain, { app.link.ask() }, Modifier.padding(top = 28.dp), quiet = true, busy = asking, enabled = lost || asking)
            } else if (pair.other) {
                pair.pair?.serial?.let { wanted -> SwitchPill(switching, wanted, online, small = false, Modifier.padding(top = 28.dp)) }
            }
        }
        AnimatedVisibility(
            importing, Modifier.align(Alignment.BottomCenter).padding(bottom = SHELF_FOOT).padding(horizontal = SIDE),
            enter = fadeIn(tween(260)) + slideInVertically(tween(260)) { it / 3 }, exit = fadeOut(tween(160)),
        ) {
            // An import is said here, where it was asked for.
            if (now != null || missed.isNotEmpty()) {
                Column(Modifier.widthIn(max = Frame.COLUMN)) { ImportWords(app, now, missed) }
            } else {
                Shelf(app, fresh, pictured, pairWidth * 0.6f, online) { onPage(Page.GALLERY) }
            }
        }
    }
}

/**
 * What is new on the phone and the glasses: a few of the pictures, how many there are, and the one thing to do. It
 * stays lighter than the pair above it: small pictures, and no more of them than fit in [room].
 */
@Composable
private fun Shelf(app: App, fresh: List<LibraryItem>, pictured: Boolean, room: Dp, online: Boolean, onOpen: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        val fit = if (pictured) (((room - SHELF_WORDS + PREVIEW_GAP) / (PREVIEW_WIDTH + PREVIEW_GAP)).toInt()).coerceIn(0, SHELF_PICTURES) else 0
        val shown = fresh.take(fit)
        if (shown.isNotEmpty()) {
            Row(horizontalArrangement = Arrangement.spacedBy(PREVIEW_GAP)) {
                for (item in shown) key(item.key) { Preview(app.thumbs, item, onOpen) }
            }
            Spacer(Modifier.width(20.dp))
        }
        Text(T.newItems.fill(fresh.size), style = Visor.type.body, color = Visor.colors.textSecondary)
        Pill(T.importAll, { app.importer.add(fresh) }, Modifier.padding(start = 12.dp), enabled = online)
    }
}

@Composable
private fun Preview(thumbs: Thumbs, item: LibraryItem, onOpen: () -> Unit) {
    var picture by remember(item.key) { mutableStateOf(thumbs.held(item)) }
    LaunchedEffect(item.key) { if (picture == null) picture = thumbs.get(item) }
    val shown by animateFloatAsState(if (picture != null) 1f else 0f, tween(220))
    Box(
        Modifier.size(PREVIEW_WIDTH, 64.dp).clip(RoundedCornerShape(6.dp)).background(Visor.colors.surface)
            .pointerHoverIcon(PointerIcon.Hand).clickable(remember { MutableInteractionSource() }, null, onClick = onOpen),
    ) {
        picture?.let { Image(it, null, Modifier.fillMaxSize().graphicsLayer { alpha = shown }, contentScale = ContentScale.Crop) }
    }
}

// The phone's pool and the dip under the pair, in metres on its stage (0.21 x 0.058 and 0.17 x 0.02 of 0.256 m).
private val POOL_METRES = Size(0.0538f, 0.0148f)
private val CONTACT_METRES = Size(0.0435f, 0.0051f)
// Air between the pair and its name, and between the groups under it.
private val PAIR_GAP = 40.dp
private val GROUP_GAP = 44.dp
// The name and the state under the pair, the batteries, the button for another pair: each with the air above it.
private val WORDS_ROOM = 112.dp
private val READINGS_ROOM = 112.dp
private val CONNECT_ROOM = 66.dp
// The shelf of what is new: its foot, and the room it takes with its pictures and as one line.
private val SHELF_FOOT = 40.dp
private val SHELF_PICTURED = 136.dp
private val SHELF_LINE = 94.dp
private const val SHELF_PICTURES = 5
private val PREVIEW_WIDTH = 48.dp
private val PREVIEW_GAP = 6.dp
// What the count and the button take of the shelf's width, as near as words can be known ahead.
private val SHELF_WORDS = 190.dp
private val TALL = 800.dp
private val MIN_PAIR = 360.dp
private val MAX_PAIR = 1120.dp

@Composable
private fun Reading(value: String, label: String, low: Boolean, live: Boolean, charging: Boolean) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        // As last read, while the pair is away: there, and quieter.
        val ink = if (low) Visor.colors.signal else if (live) Visor.colors.textPrimary else Visor.colors.textSecondary
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(value, style = Visor.type.readout, color = ink)
            if (charging) Icon(Icons.Bolt, T.charging, Modifier.padding(start = 2.dp).size(22.dp), tint = ink)
        }
        Text(label, style = Visor.type.label, color = Visor.colors.textTertiary, modifier = Modifier.padding(top = 4.dp))
    }
}
