package com.macedonga.visor.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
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
import com.macedonga.visor.core.design.Visor
import com.macedonga.visor.core.link.LinkState
import com.macedonga.visor.desktop.App
import com.macedonga.visor.desktop.Platform
import com.macedonga.visor.desktop.T
import com.macedonga.visor.desktop.fill
import com.macedonga.visor.kit.protocol.GlassesStatus
import com.macedonga.visor.kit.protocol.Link

/** The glasses under their light, what they say of themselves, and what is new to bring over. */
@Composable
fun Home(app: App, onPage: (Page) -> Unit) {
    val state by app.phone.state.collectAsState()
    val status by app.phone.status.collectAsState()
    val fresh by app.importer.fresh.collectAsState()
    val now by app.importer.now.collectAsState()
    val missed by app.importer.missed.collectAsState()
    val library by app.phone.library.collectAsState()
    val online = state is LinkState.Connected
    val there = online && status?.link == Link.CONNECTED

    val pairs by app.phone.pairs.collectAsState()
    val look = (pairs.firstOrNull { it.serial == status?.serial } ?: pairs.firstOrNull { it.active })?.look
    val light = LocalLight.current

    BoxWithConstraints(Modifier.fillMaxSize().background(Visor.colors.canvas)) {
        // The pair stands over its light a little above the middle of the room the words leave.
        val pairWidth = min(maxWidth * 0.64f, 680.dp)
        val pairHeight = pairWidth / STILL_ASPECT
        val top = ((maxHeight - WORDS_ROOM - pairHeight) * 0.45f).coerceAtLeast(16.dp)
        // The phone's pool, in metres on its stage, at the scale of the still.
        val metre = STILL_METRE * (pairWidth / maxWidth)
        LightPool(
            light,
            center = Offset(0.5f + (STILL_POOL_X - 0.5f) * (pairWidth / maxWidth), (top + pairHeight * STILL_POOL_Y) / maxWidth),
            radius = Size(POOL_METRES.width * metre, POOL_METRES.height * metre),
            contact = Size(CONTACT_METRES.width * metre, CONTACT_METRES.height * metre),
            modifier = Modifier.fillMaxSize(),
        )
        PairStill(look, closed = !(there && status?.folded != true), light, Modifier.align(Alignment.TopCenter).padding(top = top).size(pairWidth, pairHeight))
        Column(Modifier.fillMaxSize().padding(horizontal = SIDE), horizontalAlignment = Alignment.CenterHorizontally) {
            LinkTrouble(app, Modifier.padding(top = 20.dp).widthIn(max = 560.dp))
            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.BottomCenter) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(bottom = 26.dp)) {
                    Text(status?.name ?: status?.model ?: T.glasses, style = Visor.type.title, color = Visor.colors.textPrimary)
                    Text(
                        words(online, status), style = Visor.type.body,
                        color = if (status?.recording == true && there) Visor.colors.signal else Visor.colors.textSecondary,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                    if (there) Row(Modifier.padding(top = 18.dp), horizontalArrangement = Arrangement.spacedBy(44.dp)) {
                        status?.battery?.let { Reading("$it%", T.glasses, low = it <= CRITICAL_PERCENT) }
                        status?.caseBattery?.let { Reading("$it%", T.caseBattery, low = false) }
                    }
                }
            }
            Card(Modifier.widthIn(max = 560.dp).padding(bottom = 28.dp)) {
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
    }
}

// The phone's pool and the dip under the pair, in metres on its stage (0.21 x 0.058 and 0.17 x 0.02 of 0.256 m).
private val POOL_METRES = Size(0.0538f, 0.0148f)
private val CONTACT_METRES = Size(0.0435f, 0.0051f)
private val WORDS_ROOM = 250.dp

@Composable
private fun Reading(value: String, label: String, low: Boolean) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, style = Visor.type.readout, color = if (low) Visor.colors.signal else Visor.colors.textPrimary)
        Text(label, style = Visor.type.label, color = Visor.colors.textSecondary)
    }
}

private fun words(online: Boolean, status: GlassesStatus?): String = when {
    status == null -> if (online) "" else T.notConnected
    !status.paired -> T.noGlasses
    // The phone is away: what the glasses do now is not known.
    !online -> T.notConnected
    status.link == Link.CONNECTING -> T.connecting
    status.link != Link.CONNECTED -> T.outOfReach
    status.recording == true -> T.recording
    status.charging == true -> T.charging
    (status.battery ?: 100) <= CRITICAL_PERCENT -> T.batteryLow
    else -> T.connected
}
