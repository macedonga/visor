package com.macedonga.visor.desktop.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.macedonga.visor.core.design.LightFrame
import com.macedonga.visor.core.design.Mood
import com.macedonga.visor.core.design.Visor
import com.macedonga.visor.core.design.lookOf
import com.macedonga.visor.core.link.LinkState
import com.macedonga.visor.core.link.Refusal
import com.macedonga.visor.desktop.App
import com.macedonga.visor.desktop.Chrome
import com.macedonga.visor.desktop.Importing
import com.macedonga.visor.desktop.Missed
import com.macedonga.visor.desktop.Os
import com.macedonga.visor.desktop.Platform
import com.macedonga.visor.desktop.T
import com.macedonga.visor.desktop.fill
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

enum class Page(val icon: ImageVector) { HOME(Icons.Home), GALLERY(Icons.Gallery), SETTINGS(Icons.Settings), GLASSES(Icons.Glasses), PREFERENCES(Icons.Phone) }

/** The one light of the window, and the line at its foot, for every screen under the shell. */
val LocalLight = staticCompositionLocalOf<LightFrame> { error("no shell") }
val LocalNotice = staticCompositionLocalOf<Notice> { error("no shell") }

/** The window's content: the code while no phone is linked, else the rail and the page beside it. */
@Composable
fun Shell(app: App) {
    val state by app.phone.state.collectAsState()
    val status by app.phone.status.collectAsState()
    val home by app.phone.home.collectAsState()
    val importing by app.importer.now.collectAsState()
    val light = remember { LightFrame() }
    val notice = remember { Notice() }
    // Files on their way to this computer light the stage as an import does, while the glasses are simply ready.
    val mood = moodOf(state, status, home).let { if (it == Mood.CONNECTED && importing != null) Mood.IMPORTING else it }
    AnimateLight(light, lookOf(mood, Visor.colors))

    androidx.compose.runtime.CompositionLocalProvider(LocalLight provides light, LocalNotice provides notice) {
        Crossfade(state is LinkState.Unlinked, Modifier.background(Visor.colors.canvas).padding(top = Chrome.inset), animationSpec = tween(320)) { unlinked ->
            if (unlinked) Pairing(app) else Linked(app)
        }
    }
}

@Composable
private fun Linked(app: App) {
    var page by remember { mutableStateOf(Page.HOME) }
    // The picture the viewer shows, and the one it showed last: the gallery stands there when it closes.
    var viewing by remember { mutableStateOf<String?>(null) }
    var viewed by remember { mutableStateOf<String?>(null) }
    val library by app.phone.library.collectAsState()
    val notice = LocalNotice.current
    val screen = LocalScreen.current
    val scope = rememberCoroutineScope()
    fun go(to: Page) {
        viewing = null
        page = to
    }
    // The window's own keys, wherever the focus is.
    KeyLayer { event ->
        if (event.type != KeyEventType.KeyDown) return@KeyLayer false
        when {
            event.key == Key.F11 || (Platform.os == Os.MAC && event.isMetaPressed && event.isCtrlPressed && event.key == Key.F) -> screen.toggle()
            event.key == Key.Escape && screen.full -> screen.toggle()
            !event.isCommand || event.isAltPressed -> return@KeyLayer false
            event.key == Key.One -> go(Page.HOME)
            event.key == Key.Two -> go(Page.GALLERY)
            event.key == Key.Three -> go(Page.SETTINGS)
            event.key == Key.Four -> go(Page.GLASSES)
            event.key == Key.Comma -> go(Page.PREFERENCES)
            event.key == Key.R -> {
                app.link.retry()
                scope.launch { app.phone.refresh() }
            }
            event.key == Key.W -> screen.close()
            event.key == Key.Q -> screen.quit()
            else -> return@KeyLayer false
        }
        true
    }
    Box(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxSize().background(Visor.colors.canvas)) {
            Rail(app, page, ::go)
            Box(Modifier.fillMaxHeight().width(1.dp).background(Visor.colors.hairline))
            Box(Modifier.weight(1f).fillMaxHeight()) {
                Crossfade(page, animationSpec = tween(180)) { shown ->
                    when (shown) {
                        Page.HOME -> Home(app, ::go)
                        Page.GALLERY -> Gallery(app, viewed, covered = viewing != null) {
                            viewed = it
                            viewing = it
                        }
                        Page.SETTINGS -> SettingsPage(app)
                        Page.GLASSES -> GlassesPage(app)
                        Page.PREFERENCES -> Preferences(app)
                    }
                }
                if (page != Page.HOME) ImportTray(app, Modifier.align(Alignment.BottomEnd).padding(20.dp))
                notice.Show(Modifier.align(Alignment.BottomCenter).padding(bottom = 24.dp))
            }
        }
        // Over the rail too: a picture gets the whole window.
        AnimatedVisibility(viewing != null, enter = fadeIn(tween(160)) + scaleIn(tween(200), initialScale = 0.985f), exit = fadeOut(tween(140))) {
            val key = viewing ?: viewed ?: return@AnimatedVisibility
            Viewer(
                app, library.orEmpty(), key,
                onKey = {
                    viewed = it
                    viewing = it
                },
                onClose = { viewing = null },
            )
        }
    }
}

@Composable
private fun Rail(app: App, page: Page, onPage: (Page) -> Unit) {
    val fresh by app.importer.fresh.collectAsState()
    Column(Modifier.width(212.dp).fillMaxHeight().padding(horizontal = 10.dp, vertical = 14.dp)) {
        RailItem(Icons.Home, T.home, page == Page.HOME) { onPage(Page.HOME) }
        RailItem(Icons.Gallery, T.gallery, page == Page.GALLERY, count = fresh.size) { onPage(Page.GALLERY) }
        RailItem(Icons.Settings, T.settings, page == Page.SETTINGS) { onPage(Page.SETTINGS) }
        RailItem(Icons.Glasses, T.glasses, page == Page.GLASSES) { onPage(Page.GLASSES) }
        Spacer(Modifier.weight(1f))
        PhoneLine(app, page == Page.PREFERENCES) { onPage(Page.PREFERENCES) }
    }
}

@Composable
private fun RailItem(icon: ImageVector, label: String, chosen: Boolean, count: Int = 0, onClick: () -> Unit) {
    val touch = remember { MutableInteractionSource() }
    val hovered by touch.collectIsHoveredAsState()
    Row(
        Modifier.fillMaxWidth().height(38.dp).clip(RoundedCornerShape(10.dp))
            .background(if (chosen) Visor.colors.raised else if (hovered) HOVER else Color.Transparent)
            .hoverable(touch).pointerHoverIcon(PointerIcon.Hand).clickable(touch, null, onClick = onClick)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(19.dp), tint = if (chosen) Visor.colors.textPrimary else Visor.colors.textSecondary)
        Text(
            label, style = Visor.type.body, color = if (chosen) Visor.colors.textPrimary else Visor.colors.textSecondary,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(start = 12.dp),
        )
        if (count > 0) Text("$count", style = Visor.type.label, color = Visor.colors.textSecondary)
    }
    Spacer(Modifier.height(2.dp))
}

/** The phone at the foot of the rail: its name, and a dot that says whether it answers. It opens the preferences. */
@Composable
private fun PhoneLine(app: App, chosen: Boolean, onClick: () -> Unit) {
    val state by app.phone.state.collectAsState()
    val touch = remember { MutableInteractionSource() }
    val hovered by touch.collectIsHoveredAsState()
    val name = when (val s = state) {
        is LinkState.Connected -> s.phone.name
        is LinkState.Searching -> s.phone.name
        is LinkState.Refused -> s.phone.name
        LinkState.Unlinked -> ""
    }
    Row(
        Modifier.fillMaxWidth().height(44.dp).clip(RoundedCornerShape(10.dp))
            .background(if (chosen) Visor.colors.raised else if (hovered) HOVER else Color.Transparent)
            .hoverable(touch).pointerHoverIcon(PointerIcon.Hand).clickable(touch, null, onClick = onClick)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Phone, null, Modifier.size(19.dp), tint = Visor.colors.textSecondary)
        Text(
            name, style = Visor.type.body, color = Visor.colors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(start = 12.dp),
        )
        when (state) {
            is LinkState.Connected -> Box(Modifier.size(7.dp).clip(CircleShape).background(Visor.colors.textPrimary))
            is LinkState.Refused -> Box(Modifier.size(7.dp).clip(CircleShape).background(Visor.colors.signal))
            else -> Spinner(13.dp, Visor.colors.textSecondary)
        }
    }
}

/**
 * Why the phone is not there, and what to do about it. Nothing while it answers, and nothing for the first seconds of
 * a search: most drops mend themselves before a line would help.
 */
@Composable
fun LinkTrouble(app: App, modifier: Modifier = Modifier) {
    val state by app.phone.state.collectAsState()
    val scope = rememberCoroutineScope()
    var late by remember { mutableStateOf(false) }
    LaunchedEffect(state) {
        late = false
        val searching = state as? LinkState.Searching ?: return@LaunchedEffect
        delay((searching.since + PATIENCE_MS - System.currentTimeMillis()).coerceAtLeast(0))
        late = true
    }
    val words: Triple<String, String?, Pair<String, () -> Unit>?>? = when (val s = state) {
        is LinkState.Searching -> if (!late) null else Triple(T.phoneNotFound.fill(s.phone.name), T.phoneNotFoundFix, T.tryAgain to { app.link.retry() })
        is LinkState.Refused -> when (s.refusal.code) {
            Refusal.NOT_LINKED -> Triple(T.unlinkedOnPhone, null, T.linkAgain to { scope.launch { app.link.unlink() } })
            Refusal.DESKTOP_TOO_OLD -> Triple(T.updateThis, null, T.updateThisFix to { Platform.browse(DOWNLOAD) })
            Refusal.PHONE_TOO_OLD -> Triple(T.updatePhone, T.updatePhoneFix, null)
            else -> Triple(T.refused, s.refusal.message, T.tryAgain to { app.link.retry() })
        }
        else -> null
    }
    // The card leaves with its last words on.
    val held = remember { Held(words) }
    if (words != null) held.value = words
    AnimatedVisibility(words != null, modifier, enter = fadeIn() + slideInVertically { -it / 3 }, exit = fadeOut() + slideOutVertically { -it / 3 }) {
        val (title, fix, action) = held.value ?: return@AnimatedVisibility
        Card {
            RowFrame(title, sub = fix) {
                if (action != null) Pill(action.first, action.second, quiet = true, small = true)
            }
        }
    }
}

/** An import under way, in the corner: it never stands in front of the page. The Home says it in its own card. */
@Composable
private fun ImportTray(app: App, modifier: Modifier) {
    val now by app.importer.now.collectAsState()
    val missed by app.importer.missed.collectAsState()
    val shown = now != null || missed.isNotEmpty()
    // The tray leaves with its last words on: while it goes there is no import and nothing missed to read them from.
    val held = remember { Held(now to missed) }
    if (shown) held.value = now to missed
    AnimatedVisibility(shown, modifier, enter = fadeIn() + slideInVertically { it / 2 }, exit = fadeOut() + slideOutVertically { it / 2 }) {
        Column(Modifier.width(300.dp).clip(RoundedCornerShape(CARD_RADIUS)).background(Visor.colors.control).padding(14.dp)) {
            ImportWords(app, held.value.first, held.value.second)
        }
    }
}

/** How an import goes, or what it could not bring. */
@Composable
fun ImportWords(app: App, run: Importing?, missed: List<Missed>) {
    if (run != null) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                when (run.step) {
                    Importing.Step.WAITING -> T.waitingForPhone
                    Importing.Step.FROM_GLASSES -> T.fromGlasses
                    Importing.Step.COPYING -> T.importing.fill((run.done + 1).coerceAtMost(run.total), run.total)
                },
                style = Visor.type.body, color = Visor.colors.textPrimary, modifier = Modifier.weight(1f),
            )
            Pill(T.stop, { app.importer.cancel() }, quiet = true, small = true)
        }
        Text(run.name, style = Visor.type.label, color = Visor.colors.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
        val part = if (run.size > 0) run.received.toFloat() / run.size else 0f
        Bar((run.done + part) / run.total.coerceAtLeast(1), Modifier.fillMaxWidth().padding(top = 12.dp))
    } else if (missed.isNotEmpty()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(T.notImported.fill(missed.size), style = Visor.type.body, color = Visor.colors.signal)
                Text(why(missed.first().why), style = Visor.type.label, color = Visor.colors.textSecondary, modifier = Modifier.padding(top = 2.dp))
            }
            Pill(T.tryAgain, { app.importer.add(missed.map { it.item }) }, quiet = true, small = true)
            RoundIcon(Icons.Close, T.dismiss, { app.importer.clearMissed() }, Modifier.padding(start = 4.dp), size = 28.dp, tint = Visor.colors.textSecondary)
        }
    }
}

/** What a leaving card last showed. Plain, not state: it is written while composing. */
private class Held<T>(var value: T)

private fun why(why: Missed.Why) = when (why) {
    Missed.Why.GONE -> T.whyGone
    Missed.Why.GLASSES -> T.whyGlasses
    Missed.Why.DISK -> T.whyDisk
    Missed.Why.LINK -> T.whyLink
}

private const val PATIENCE_MS = 8_000L
const val DOWNLOAD = "https://visor.macedonga.com/desktop/"
