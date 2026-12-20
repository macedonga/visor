package com.macedonga.visor.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import com.macedonga.visor.core.design.Mood
import com.macedonga.visor.core.design.Visor
import com.macedonga.visor.core.link.LinkState
import com.macedonga.visor.desktop.App
import com.macedonga.visor.desktop.Platform
import com.macedonga.visor.desktop.T
import com.macedonga.visor.desktop.fill
import com.macedonga.visor.kit.protocol.Link

/** The glasses under their light, what the phone says of them, and what is new to bring over. */
@Composable
fun Home(app: App, onPage: (Page) -> Unit) {
    val state by app.phone.state.collectAsState()
    val status by app.phone.status.collectAsState()
    val home by app.phone.home.collectAsState()
    val fresh by app.importer.fresh.collectAsState()
    val now by app.importer.now.collectAsState()
    val missed by app.importer.missed.collectAsState()
    val library by app.phone.library.collectAsState()
    val pairs by app.phone.pairs.collectAsState()
    val online = state is LinkState.Connected
    val mood = moodOf(state, status, home)
    val there = online && status?.link == Link.CONNECTED
    // The phone's Home says how the pair shows and which batteries it reads; an older phone leaves that to the glasses.
    val closed = !online || (home?.closed ?: !(there && status?.folded != true))
    val live = online && (home?.live ?: there)
    val battery = if (!online) null else if (home != null) home?.battery else status?.battery?.takeIf { there }
    val case = if (!online) null else if (home != null) home?.case else status?.caseBattery?.takeIf { there }
    val pair = pairs.firstOrNull { it.serial == status?.serial } ?: pairs.firstOrNull { it.active }
    val look = pair?.look
    val light = LocalLight.current

    BoxWithConstraints(Modifier.fillMaxSize().background(Visor.colors.canvas)) {
        // One group, in the middle of the window however large it is: the pair over its light, the words under it,
        // and the card after them. The pair grows with the window, up to the size its picture holds.
        val pairWidth = min(min(maxWidth * 0.64f, (maxHeight - WORDS_ROOM - CARD_ROOM) * 1.5f), MAX_PAIR).coerceAtLeast(320.dp)
        val pairHeight = pairWidth / STILL_ASPECT
        val group = pairHeight + WORDS_ROOM + CARD_ROOM
        val top = ((maxHeight - group) * 0.44f).coerceAtLeast(16.dp)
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
                Pair(look, closed, mood, light, Modifier.fillMaxSize())
            }
            Column(Modifier.height(WORDS_ROOM), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(pairName(pair?.name ?: status?.name, look), style = Visor.type.title, color = Visor.colors.textPrimary, modifier = Modifier.padding(top = 4.dp))
                Text(
                    if (status == null && home == null) (if (online) "" else T.notConnected) else if (!online) T.notConnected else moodWords(mood),
                    style = Visor.type.body,
                    color = if (mood == Mood.RECORDING && online) Visor.colors.signal else Visor.colors.textSecondary,
                    modifier = Modifier.padding(top = 4.dp),
                )
                if (battery != null || case != null) Row(Modifier.padding(top = 18.dp), horizontalArrangement = Arrangement.spacedBy(44.dp)) {
                    battery?.let { Reading("$it%", T.glasses, low = live && it <= CRITICAL_PERCENT, live) }
                    case?.let { Reading("$it%", T.caseBattery, low = false, live) }
                }
            }
            Card(Modifier.padding(horizontal = SIDE).padding(top = 22.dp).widthIn(max = 560.dp)) {
                // An import is said here, where it was asked for.
                if (now != null || missed.isNotEmpty()) {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) { ImportWords(app, now, missed) }
                } else {
                    RowFrame(
                        when {
                            fresh.isNotEmpty() -> T.newCount.fill(fresh.size)
                            library == null -> T.gallery
                            else -> T.allImported
                        },
                        onClick = { onPage(Page.GALLERY) },
                    ) {
                        Pill(T.openFolder, { Platform.show(app.prefs.folder) }, quiet = true, small = true)
                        if (fresh.isNotEmpty()) Pill(T.importAll, { app.importer.add(fresh) }, Modifier.padding(start = 8.dp), small = true, enabled = online)
                    }
                }
            }
        }
        LinkTrouble(app, Modifier.align(Alignment.TopCenter).padding(top = 20.dp).padding(horizontal = SIDE).widthIn(max = 560.dp))
    }
}

// The phone's pool and the dip under the pair, in metres on its stage (0.21 x 0.058 and 0.17 x 0.02 of 0.256 m).
private val POOL_METRES = Size(0.0538f, 0.0148f)
private val CONTACT_METRES = Size(0.0435f, 0.0051f)
// The name, the state and the readings under the pair; the card after them with its margin.
private val WORDS_ROOM = 150.dp
private val CARD_ROOM = 96.dp
// The still is drawn sharp up to here.
private val MAX_PAIR = 960.dp

@Composable
private fun Reading(value: String, label: String, low: Boolean, live: Boolean) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        // As last read, while the pair is away: there, and quieter.
        Text(value, style = Visor.type.readout, color = if (low) Visor.colors.signal else if (live) Visor.colors.textPrimary else Visor.colors.textSecondary)
        Text(label, style = Visor.type.label, color = Visor.colors.textSecondary)
    }
}
