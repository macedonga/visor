package com.macedonga.visor.desktop.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.sp
import com.macedonga.visor.core.design.Mood
import com.macedonga.visor.core.design.Visor
import com.macedonga.visor.core.link.LinkState
import com.macedonga.visor.desktop.App
import com.macedonga.visor.desktop.Platform
import com.macedonga.visor.desktop.T
import com.macedonga.visor.desktop.fill
import kotlinx.coroutines.launch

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
    val library by app.phone.library.collectAsState()
    val online = state is LinkState.Connected
    val pair = shown(app, serial)
    val light = LocalLight.current
    val notice = LocalNotice.current
    val scope = rememberCoroutineScope()
    var connecting by remember { mutableStateOf(false) }
    // The phone's gallery lists what is still on the glasses too: its newest picture is the last one taken.
    val lastCapture = if (pair.other) null else library?.maxOfOrNull { it.time }
    val facts = pair.freeMb != null || pair.volume != null || pair.temperature != null
    // Said only when there is something to do or to follow.
    val importing = !pair.other && (now != null || missed.isNotEmpty() || fresh.isNotEmpty())

    BoxWithConstraints(Modifier.fillMaxSize().background(Visor.colors.canvas)) {
        // One group, in the middle of the window however large it is: the pair over its light, the words under it,
        // its numbers and the card after them. The pair grows with the window, up to the size its picture holds.
        val readings = pair.battery != null || pair.case != null
        val under = WORDS_ROOM + (if (readings) READINGS_ROOM else 0.dp) + (if (facts) FACTS_ROOM else 0.dp) + CARD_ROOM
        val pairWidth = min(min(maxWidth * 0.64f, (maxHeight - under) * 1.5f), MAX_PAIR).coerceAtLeast(320.dp)
        val pairHeight = pairWidth / STILL_ASPECT
        val top = ((maxHeight - pairHeight - under) * 0.44f).coerceAtLeast(16.dp)
        // The phone's pool, in metres on its stage, at the scale of the still.
        val metre = STILL_METRE * (pairWidth / maxWidth)
        LightPool(
            light,
            center = Offset(0.5f + (STILL_POOL_X - 0.5f) * (pairWidth / maxWidth), (top + pairHeight * STILL_POOL_Y) / maxWidth),
            radius = Size(POOL_METRES.width * metre, POOL_METRES.height * metre),
            contact = Size(CONTACT_METRES.width * metre, CONTACT_METRES.height * metre),
            modifier = Modifier.fillMaxSize(),
        )
        Column(Modifier.align(Alignment.TopCenter).padding(top = top), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.size(pairWidth, pairHeight)) {
                Pair(pair.pair?.look, pair.closed, pair.mood, light, Modifier.fillMaxSize())
            }
            Column(Modifier.height(WORDS_ROOM + if (readings) READINGS_ROOM else 0.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(pair.name, style = Visor.type.title, color = Visor.colors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = PAIR_GAP).padding(horizontal = SIDE))
                val words = when {
                    pair.other -> pair.seen?.takeIf { it > 0 }?.let { T.seenAgo.fill(ago(it)) } ?: T.notConnected
                    !online -> T.notConnected
                    status == null && home == null -> ""
                    else -> moodWords(pair.mood)
                }
                Text(
                    words, style = Visor.type.body,
                    color = if (pair.mood == Mood.RECORDING && online) Visor.colors.signal else Visor.colors.textSecondary,
                    modifier = Modifier.padding(top = 6.dp),
                )
                if (readings) Row(Modifier.padding(top = GROUP_GAP), horizontalArrangement = Arrangement.spacedBy(56.dp)) {
                    pair.battery?.let { Reading("$it%", T.glasses, low = pair.live && it <= CRITICAL_PERCENT && !pair.charging, pair.live, pair.charging) }
                    pair.case?.let { Reading("$it%", T.caseBattery, low = false, pair.live, pair.caseCharging) }
                }
            }
            if (facts) Box(Modifier.height(FACTS_ROOM).padding(top = GROUP_GAP).padding(horizontal = SIDE).widthIn(max = WIDE), contentAlignment = Alignment.TopCenter) {
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).clip(RoundedCornerShape(CARD_RADIUS)).background(Visor.colors.raised)) {
                    val dash = "\u2014"
                    Fact(T.factFree, pair.freeMb?.let { sizeWords(it * 1_048_576L) } ?: dash, pair.live)
                    Rule()
                    Fact(T.factVolume, pair.volume?.let { "$it%" } ?: dash, pair.live)
                    Rule()
                    Fact(T.factLastCapture, lastCapture?.let { ago(it) } ?: dash, pair.live)
                    Rule()
                    Fact(T.factTemperature, pair.temperature?.let(::temperatureWords) ?: dash, pair.live)
                }
            }
            if (pair.other) {
                Pill(
                    T.connect,
                    {
                        val wanted = pair.pair?.serial ?: return@Pill
                        connecting = true
                        scope.launch {
                            if (!app.phone.use(wanted)) notice.show(T.noAnswer)
                            connecting = false
                        }
                    },
                    Modifier.padding(top = CARD_GAP), enabled = online, busy = connecting,
                )
            }
            AnimatedVisibility(importing, enter = fadeIn(tween(220)), exit = fadeOut(tween(160))) {
                Card(Modifier.padding(top = CARD_GAP).padding(horizontal = SIDE).widthIn(max = WIDE)) {
                    // An import is said here, where it was asked for.
                    if (now != null || missed.isNotEmpty()) {
                        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) { ImportWords(app, now, missed) }
                    } else {
                        RowFrame(T.newCount.fill(fresh.size), onClick = { onPage(Page.GALLERY) }) {
                            Pill(T.openFolder, { Platform.show(app.prefs.folder) }, quiet = true, small = true)
                            Pill(T.importAll, { app.importer.add(fresh) }, Modifier.padding(start = 8.dp), small = true, enabled = online)
                        }
                    }
                }
            }
        }
        LinkTrouble(app, Modifier.align(Alignment.TopCenter).padding(top = 20.dp).padding(horizontal = SIDE).widthIn(max = WIDE))
    }
}

// The phone's pool and the dip under the pair, in metres on its stage (0.21 x 0.058 and 0.17 x 0.02 of 0.256 m).
private val POOL_METRES = Size(0.0538f, 0.0148f)
private val CONTACT_METRES = Size(0.0435f, 0.0051f)
// Air between the pair and its name, between the groups under it, and before the card.
private val PAIR_GAP = 40.dp
private val GROUP_GAP = 36.dp
private val CARD_GAP = 20.dp
// The name and the state under the pair, the batteries, the four numbers, the card: each with the air above it.
private val WORDS_ROOM = 100.dp
private val READINGS_ROOM = 106.dp
private val FACTS_ROOM = 112.dp
private val CARD_ROOM = 92.dp
private val WIDE = 600.dp
// The still is drawn sharp up to here.
private val MAX_PAIR = 960.dp

@Composable
private fun Reading(value: String, label: String, low: Boolean, live: Boolean, charging: Boolean) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        // As last read, while the pair is away: there, and quieter.
        val ink = if (low) Visor.colors.signal else if (live) Visor.colors.textPrimary else Visor.colors.textSecondary
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(value, style = Visor.type.readout, color = ink)
            if (charging) Icon(Icons.Bolt, T.charging, Modifier.padding(start = 2.dp).size(22.dp), tint = ink)
        }
        Text(label, style = Visor.type.label, color = Visor.colors.textSecondary)
    }
}

/** One of the Home's numbers, as on the phone: what it is, and how much. */
@Composable
private fun RowScope.Fact(label: String, value: String, live: Boolean) {
    Column(Modifier.weight(1f).padding(horizontal = 16.dp, vertical = 14.dp)) {
        Text(label, style = Visor.type.label, color = Visor.colors.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(
            value, style = Visor.type.readoutSmall.copy(fontSize = 19.sp, lineHeight = 24.sp),
            // Away, only the number dims: old, and still readable.
            color = Visor.colors.textPrimary.copy(alpha = if (live) 1f else 0.6f),
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp),
        )
    }
}

@Composable
private fun Rule() {
    Box(Modifier.fillMaxHeight().padding(vertical = 14.dp).width(1.dp).background(Visor.colors.hairline))
}
