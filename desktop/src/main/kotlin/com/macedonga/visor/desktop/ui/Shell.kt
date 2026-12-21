package com.macedonga.visor.desktop.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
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
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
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
import com.macedonga.visor.desktop.LiveState
import com.macedonga.visor.desktop.Missed
import com.macedonga.visor.desktop.Os
import com.macedonga.visor.desktop.Platform
import com.macedonga.visor.desktop.T
import com.macedonga.visor.desktop.fill
import kotlin.reflect.KClass
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

enum class Page { HOME, GALLERY, LIVE, SETTINGS, GLASSES, AUTOMATIONS, API, PREFERENCES }

/** How wide the rail is, for a page that centres on the window rather than on its own room. */
val LocalRail = staticCompositionLocalOf { 264.dp }

/** The one light of the window, for every screen under the shell. */
val LocalLight = staticCompositionLocalOf<LightFrame> { error("no shell") }

/** When this window came up: a window opened after days starts its wait for the phone from now, not from then. */
val LocalOpened = staticCompositionLocalOf { 0L }

/** The window's content: the code while no phone is linked, else the rail and the page beside it. */
@Composable
fun Shell(app: App) {
    val state by app.phone.state.collectAsState()
    val pairs by app.phone.pairs.collectAsState()
    val importing by app.importer.now.collectAsState()
    val light = remember { LightFrame() }
    val opened = remember { System.currentTimeMillis() }
    val notice = remember { PageNotice() }
    // The pair on show: the one in use, until another is picked in the rail. Picked and then connected, or gone from
    // the phone, it is the pair in use again.
    var serial by remember { mutableStateOf<String?>(null) }
    if (serial != null && pairs.isNotEmpty() && pairs.none { it.serial == serial && !it.active }) serial = null
    // Files on their way to this computer light the stage as an import does, while the glasses are simply ready.
    val mood = shown(app, serial).mood.let { if (it == Mood.CONNECTED && importing != null) Mood.IMPORTING else it }
    AnimateLight(light, lookOf(mood, Visor.colors))

    CompositionLocalProvider(LocalLight provides light, LocalOpened provides opened, LocalNotice provides notice) {
        Crossfade(state is LinkState.Unlinked, Modifier.background(Visor.colors.canvas).padding(top = Chrome.inset), animationSpec = tween(320)) { unlinked ->
            if (unlinked) Pairing(app) else Linked(app, serial) { serial = it }
        }
    }
}

@Composable
private fun Linked(app: App, serial: String?, onSerial: (String?) -> Unit) {
    var page by remember { mutableStateOf(Page.HOME) }
    // The picture the viewer shows, and the one it showed last: the gallery stands there when it closes.
    var viewing by remember { mutableStateOf<String?>(null) }
    var viewed by remember { mutableStateOf<String?>(null) }
    val library by app.phone.library.collectAsState()
    val screen = LocalScreen.current
    val scope = rememberCoroutineScope()
    // Which place of Preferences is on show: the page itself, whenever it is come to from elsewhere.
    var corner by remember { mutableStateOf(Corner.MAIN) }
    fun go(to: Page, at: Corner = Corner.MAIN) {
        val move = {
            viewing = null
            if (to != page) app.log.area("ui").d { "page ${to.name.lowercase()}" }
            page = to
            corner = at
        }
        if (to == page || app.leave.ask?.invoke(move) != true) move()
    }
    // The window's own keys, wherever the focus is.
    KeyLayer { event ->
        if (event.type != KeyEventType.KeyDown) return@KeyLayer false
        when {
            event.key == Key.F11 || (Platform.os == Os.MAC && event.isMetaPressed && event.isCtrlPressed && event.key == Key.F) -> screen.toggle()
            event.key == Key.F1 -> go(Page.PREFERENCES, Corner.SHORTCUTS)
            event.key == Key.Escape && screen.full -> screen.toggle()
            !event.isCommand || event.isAltPressed -> return@KeyLayer false
            event.key == Key.One -> go(Page.HOME)
            event.key == Key.Two -> go(Page.GALLERY)
            event.key == Key.Three -> go(Page.LIVE)
            event.key == Key.Four -> go(Page.SETTINGS)
            event.key == Key.Five -> go(Page.GLASSES)
            event.key == Key.Six -> go(Page.AUTOMATIONS)
            event.key == Key.Seven -> go(Page.API)
            event.key == Key.Comma -> go(Page.PREFERENCES)
            event.key == Key.Slash -> go(Page.PREFERENCES, Corner.SHORTCUTS)
            event.key == Key.R -> {
                app.link.ask()
                scope.launch { app.phone.refresh() }
            }
            event.key == Key.W -> screen.close()
            event.key == Key.Q -> screen.quit()
            else -> return@KeyLayer false
        }
        true
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        // A narrow window gives the page the room: a slimmer rail, less air beside the page.
        val narrow = maxWidth < NARROW
        val rail = if (narrow) 240.dp else 264.dp
        // How much of the page's foot the corner's cards stand over, and whether one of them says the phone's trouble.
        var covered by remember { mutableStateOf(0.dp) }
        var stands by remember { mutableStateOf(false) }
        CompositionLocalProvider(LocalRail provides rail, LocalGutter provides if (narrow) 40.dp else 56.dp) {
            Row(Modifier.fillMaxSize().background(Visor.colors.canvas)) {
                Rail(app, page, serial, onSerial, ::go)
                Box(Modifier.fillMaxHeight().width(1.dp).background(Visor.colors.hairline))
                Box(Modifier.weight(1f).fillMaxHeight()) {
                    CompositionLocalProvider(LocalCorner provides covered) {
                        Crossfade(page, animationSpec = tween(180)) { shown ->
                            when (shown) {
                                Page.HOME -> Home(app, serial, ::go)
                                Page.GALLERY -> Gallery(app, viewed, covered = viewing != null) {
                                    viewed = it
                                    viewing = it
                                }
                                Page.LIVE -> LivePage(app)
                                Page.SETTINGS -> SettingsPage(app, serial)
                                Page.GLASSES -> GlassesPage(app, serial, onSerial)
                                Page.AUTOMATIONS -> AutomationsPage(app)
                                Page.API -> ApiPage(app)
                                Page.PREFERENCES -> Preferences(app, corner) { corner = it }
                            }
                        }
                    }
                    Corner(app, page, Modifier.align(Alignment.BottomEnd).padding(20.dp), { stands = it }) { covered = it }
                }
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
        // What a locked control answers a press with, as on the phone. Over a picture too.
        LocalNotice.current?.let { notice ->
            val wide = viewing != null
            val reason = stopWords(app)
            // It leaves with its page, and as soon as what it says is no longer so.
            LaunchedEffect(page, wide, reason) { notice.clear() }
            val room = if (wide) maxWidth else maxWidth - rail - 1.dp
            NoticePill(
                // Where the corner's card already says it, the card answers.
                notice, notice.shown && (wide || !stands), Modifier.fillMaxSize().padding(start = maxWidth - room),
            ) { width ->
                when {
                    // Clear of a picture's own notes and of a film's bar.
                    wide -> 88.dp
                    // Over the corner's cards, where it would reach them.
                    covered > 0.dp && (room + width) / 2 + Frame.GROUP > room - 380.dp -> 20.dp + covered + Frame.GROUP
                    else -> 20.dp
                }
            }
        }
    }
}

/** A few words under the page's column that come, stay a moment and go: the phone app's answer to a row that is locked. */
@Composable
private fun NoticePill(notice: PageNotice, shown: Boolean, modifier: Modifier, foot: (Dp) -> Dp) {
    // Said again, they stay their whole time again.
    LaunchedEffect(notice.at, notice.shown) {
        if (notice.shown) {
            delay(NOTICE_MS)
            notice.clear()
        }
    }
    val style = Visor.type.label
    val measure = rememberTextMeasurer()
    val density = LocalDensity.current
    // Where they stand is settled as they come: they never move while they show.
    val bottom = remember(notice.came) { foot(with(density) { measure.measure(notice.words, style, maxLines = 1).size.width.toDp() } + 36.dp) }
    Box(modifier.padding(bottom = bottom), contentAlignment = Alignment.BottomCenter) {
        Fades(shown) {
            Text(
                notice.words, style = style, color = Visor.colors.textPrimary, maxLines = 1,
                modifier = Modifier.clip(RoundedCornerShape(50)).background(Visor.colors.control).padding(horizontal = 18.dp, vertical = 11.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
    }
}

/** The rail: the pair on show at its head, the pages under it, this computer and the phone at its foot. */
@Composable
private fun Rail(app: App, page: Page, serial: String?, onSerial: (String?) -> Unit, onPage: (Page) -> Unit) {
    val fresh by app.importer.fresh.collectAsState()
    val camera by app.live.state.collectAsState()
    Column(Modifier.width(LocalRail.current).fillMaxHeight().background(RAIL_FILL).padding(horizontal = 12.dp).padding(top = 8.dp, bottom = 12.dp)) {
        PairHead(app, serial, onSerial, onPage)
        Gap(12.dp)
        RailItem(Icons.Home, T.home, page == Page.HOME, keys = chord("1")) { onPage(Page.HOME) }
        RailItem(Icons.Gallery, T.gallery, page == Page.GALLERY, count = fresh.size, keys = chord("2")) { onPage(Page.GALLERY) }
        // A camera that is on says so from every page.
        RailItem(Icons.Live, T.live, page == Page.LIVE, keys = chord("3"), mark = {
            if (camera is LiveState.Starting) Spinner(12.dp, Visor.colors.textSecondary)
            if (camera is LiveState.On) Box(Modifier.size(6.dp).clip(CircleShape).background(Visor.colors.signal))
        }) { onPage(Page.LIVE) }
        RailLabel(T.glasses)
        RailItem(Icons.Settings, T.settings, page == Page.SETTINGS, keys = chord("4")) { onPage(Page.SETTINGS) }
        RailItem(Icons.Info, T.about, page == Page.GLASSES, keys = chord("5")) { onPage(Page.GLASSES) }
        RailLabel(T.thisComputer)
        RailItem(Icons.Bolt, T.automations, page == Page.AUTOMATIONS, keys = chord("6")) { onPage(Page.AUTOMATIONS) }
        RailItem(Icons.Code, T.api, page == Page.API, keys = chord("7")) { onPage(Page.API) }
        Spacer(Modifier.weight(1f))
        RailItem(Icons.Computer, T.preferences, page == Page.PREFERENCES, keys = chord(",")) { onPage(Page.PREFERENCES) }
        Hairline(Modifier.padding(top = 8.dp, bottom = 6.dp))
        PhoneFoot(app) { onPage(Page.PREFERENCES) }
    }
}

/**
 * The pair on show, at the head of the rail: its name and how it is. With more than one pair it opens the
 * list of them, and picking one puts it on show.
 */
@Composable
private fun PairHead(app: App, serial: String?, onSerial: (String?) -> Unit, onPage: (Page) -> Unit) {
    val pairs by app.phone.pairs.collectAsState()
    val state by app.phone.state.collectAsState()
    val pair = shown(app, serial)
    val several = pairs.size > 1
    val camera by app.live.state.collectAsState()
    // The pair in use while its camera is live: that comes before how it otherwise is.
    val filming = camera is LiveState.On && !pair.other
    var open by remember { mutableStateOf(false) }
    val touch = remember { MutableInteractionSource() }
    val hovered by touch.collectIsHoveredAsState()
    Box {
        // The name of what the window is about, not a button: only with several pairs is there something to open.
        Row(
            Modifier.fillMaxWidth().height(56.dp).clip(RoundedCornerShape(10.dp))
                .background(if (open) CHOSEN else if (hovered && several) HOVER else Color.Transparent)
                .then(if (several) Modifier.hoverable(touch).pointerHoverIcon(PointerIcon.Hand).clickable(touch, null) { open = true } else Modifier)
                .padding(start = 12.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(pair.name, style = Visor.type.heading, color = Visor.colors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    if (filming) listOfNotNull(T.liveNow, pair.battery?.let { "$it%" }).joinToString(" · ") else pairWords(pair, state is LinkState.Connected),
                    style = Visor.type.label, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = if (filming || (pair.mood == Mood.RECORDING && !pair.other)) Visor.colors.signal else Visor.colors.textSecondary, modifier = Modifier.padding(top = 1.dp),
                )
            }
            if (several) Icon(Icons.UpDown, null, Modifier.padding(start = 6.dp).size(18.dp), tint = Visor.colors.textSecondary)
        }
        DropdownMenu(
            open, { open = false }, offset = DpOffset(0.dp, 6.dp), containerColor = Visor.colors.raised, shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, Visor.colors.hairline),
        ) {
            val wide = Modifier.width(LocalRail.current - 24.dp)
            for (other in pairs) {
                val one = shown(app, other.serial)
                DropdownMenuItem(
                    text = {
                        Column {
                            Text(one.name, style = Visor.type.body, color = Visor.colors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(pairWords(one, state is LinkState.Connected), style = Visor.type.label, color = Visor.colors.textSecondary, maxLines = 1)
                        }
                    },
                    onClick = {
                        open = false
                        onSerial(other.serial.takeIf { !other.active })
                        onPage(Page.HOME)
                    },
                    trailingIcon = { if (other.serial == pair.pair?.serial) Icon(Icons.Check, null, Modifier.size(16.dp), tint = Visor.colors.textPrimary) },
                    modifier = wide.height(52.dp),
                )
            }
            Hairline(Modifier.padding(vertical = 4.dp))
            DropdownMenuItem(
                text = { Text(T.managePairs, style = Visor.type.body, color = Visor.colors.textSecondary) },
                onClick = {
                    open = false
                    onPage(Page.GLASSES)
                },
                modifier = wide.height(40.dp),
            )
        }
    }
}

/** How a pair is, in a few words: its state and its battery, or when it was last seen. */
@Composable
fun pairWords(pair: Shown, online: Boolean): String = when {
    pair.other -> pair.seen?.takeIf { it > 0 }?.let { T.seenAgo.fill(ago(it)) } ?: T.notConnected
    !online -> T.notConnected
    else -> listOfNotNull(moodWords(pair.mood), pair.battery?.takeIf { pair.live }?.let { "$it%" }).joinToString(" · ")
}

@Composable
private fun RailLabel(text: String) {
    Text(text, style = Visor.type.label, color = Visor.colors.textTertiary, modifier = Modifier.padding(start = 14.dp, top = 20.dp, bottom = 6.dp))
}

@Composable
private fun RailItem(
    icon: ImageVector, label: String, chosen: Boolean, count: Int = 0, keys: String? = null, mark: @Composable () -> Unit = {}, onClick: () -> Unit,
) {
    val touch = remember { MutableInteractionSource() }
    val hovered by touch.collectIsHoveredAsState()
    // The keys that go there are said to a pointer that rests, never in the row itself.
    Hint(null, keys, beside = true) {
        Row(
            Modifier.fillMaxWidth().height(36.dp).clip(RoundedCornerShape(9.dp))
                .background(if (chosen) CHOSEN else if (hovered) HOVER else Color.Transparent)
                .hoverable(touch).pointerHoverIcon(PointerIcon.Hand).clickable(touch, null, onClick = onClick)
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(icon, null, Modifier.size(18.dp), tint = if (chosen) Visor.colors.textPrimary else Visor.colors.textSecondary)
            Text(
                label, style = Visor.type.body, color = if (chosen) Visor.colors.textPrimary else Visor.colors.textSecondary,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(start = 12.dp),
            )
            // What is new to bring over, on the page that brings it: a number, not a badge asking to be cleared.
            if (count > 0) Text("$count", style = Visor.type.label, color = Visor.colors.textTertiary)
            mark()
        }
    }
    Spacer(Modifier.height(2.dp))
}

/**
 * Whether the phone has been looked for long enough to say it is not there. The first seconds of a search say
 * nothing: most drops mend themselves before a line would help.
 */
@Composable
fun away(state: LinkState): Boolean {
    val opened = LocalOpened.current
    fun left() = (state as? LinkState.Searching)?.let { maxOf(it.since, opened) + PATIENCE_MS - System.currentTimeMillis() }
    // Known from the first frame: a page that opens on a phone long away says so at once, with nothing moving in.
    var late by remember(state) { mutableStateOf(left()?.let { it <= 0 } == true) }
    LaunchedEffect(state) {
        val wait = left() ?: return@LaunchedEffect
        if (wait > 0) {
            delay(wait)
            late = true
        }
    }
    return late
}

/**
 * The phone at the foot of the rail, the one place that always says how the link is: its name, and connected, being
 * looked for, or not reachable. Away is grey, a state and not an error; only a phone that turned this computer away
 * is in the signal colour. A click asks again, and on a phone that answers goes to where it is unlinked.
 */
@Composable
private fun PhoneFoot(app: App, onOpen: () -> Unit) {
    val state by app.phone.state.collectAsState()
    val asking = held(app.link.asking.collectAsState().value)
    val name = when (val s = state) {
        is LinkState.Connected -> s.phone.name
        is LinkState.Searching -> s.phone.name
        is LinkState.Refused -> s.phone.name
        LinkState.Unlinked -> ""
    }
    val connected = state is LinkState.Connected
    val refused = state is LinkState.Refused && !asking
    // Looking: the first seconds, and a dial a person asked for. The dials the app makes by itself afterwards are not
    // shown, so the line does not flicker every few seconds.
    val looking = !connected && (asking || (state is LinkState.Searching && !away(state)))
    val touch = remember { MutableInteractionSource() }
    val hovered by touch.collectIsHoveredAsState()
    Hint(T.tryAgain.takeIf { !connected && !looking }, keys = null) {
        Row(
            Modifier.fillMaxWidth().height(48.dp).clip(RoundedCornerShape(9.dp)).background(if (hovered && !looking) HOVER else Color.Transparent)
                .hoverable(touch).pointerHoverIcon(if (looking) PointerIcon.Default else PointerIcon.Hand)
                .clickable(touch, null, enabled = !looking) { if (connected) onOpen() else app.link.ask() }
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Phone, null, Modifier.size(18.dp), tint = Visor.colors.textSecondary)
            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                Text(name, style = Visor.type.label, color = Visor.colors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    when {
                        connected -> T.phoneLinked
                        looking -> T.looking
                        refused -> T.refusedShort
                        else -> T.unreachable
                    },
                    style = Visor.type.label, color = if (refused) Visor.colors.signal else Visor.colors.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            when {
                looking -> Spinner(14.dp, Visor.colors.textSecondary)
                refused -> Box(Modifier.size(7.dp).clip(CircleShape).background(Visor.colors.signal))
            }
        }
    }
}

/** Why the pair in use answers nothing; null while it is here, or busy with the phone. */
fun glassesWords(mood: Mood): String? = when (mood) {
    Mood.IN_CASE -> T.glassesInCase
    Mood.ASLEEP -> T.glassesAsleep
    Mood.FAR -> T.glassesFar
    Mood.SEARCHING -> T.connecting
    else -> null
}

/** Why a control that needs the phone, and with [glasses] the pair too, answers nothing now: what it says when it is pressed. */
@Composable
fun stopWords(app: App, glasses: Boolean = true): String? = when (val s = app.phone.state.collectAsState().value) {
    is LinkState.Searching -> T.phoneGone
    is LinkState.Refused -> when (s.refusal.code) {
        Refusal.DESKTOP_TOO_OLD -> T.updateThis
        Refusal.PHONE_TOO_OLD -> T.updatePhone
        else -> T.refusedByPhone
    }
    is LinkState.Connected -> if (!glasses) null else shown(app, null).mood.let { glassesWords(it) ?: T.importingNow.takeIf { _ -> it == Mood.IMPORTING } }
    LinkState.Unlinked -> null
}

/**
 * The corner: a phone that stops this page, and over it an import under way. It stands on no page that says the
 * same in its own place or works without the phone, and never in front of a page's middle. Glasses that are away
 * are no trouble and get no card: the rail's head says where they are.
 */
@Composable
private fun Corner(app: App, page: Page, modifier: Modifier, onStands: (Boolean) -> Unit, onHeight: (Dp) -> Unit) {
    val density = LocalDensity.current
    // How tall the notice is: the tray stands on it.
    var under by remember { mutableStateOf(0) }
    // The tray never travels. When the notice under it comes or goes, it fades out where it was and in where it belongs.
    var lift by remember { mutableStateOf(0) }
    LaunchedEffect(under) {
        if (lift != under) {
            delay(LEAVE_MS)
            lift = under
        }
    }
    Box(modifier.width(360.dp).onSizeChanged { onHeight(with(density) { it.height.toDp() }) }, contentAlignment = Alignment.BottomEnd) {
        if (page != Page.HOME) ImportTray(app, lift == under, Modifier.padding(bottom = with(density) { lift.toDp() } + if (lift > 0) Frame.GROUP else 0.dp))
        // Measured from outside: a card that has gone leaves nothing to say that it is no longer there.
        Box(Modifier.onSizeChanged { under = it.height }) { LinkNotice(app, page, onStands) }
    }
}

/** The corner's one line: what is away, how grave that is, and the one thing to do about it. */
private data class Notice(val words: String, val icon: ImageVector, val tone: Tone, val act: Act? = null)
private enum class Tone { PLAIN, SIGNAL }
private enum class Act { ASK, UPDATE }

/**
 * A phone that is away or refuses, on the pages it stops: the gallery, the Live, the settings and the pair's own.
 * One that refuses, or a Visor to update, is in the signal colour. [onStands] hears whether the card says it now.
 */
@Composable
private fun LinkNotice(app: App, page: Page, onStands: (Boolean) -> Unit) {
    val state by app.phone.state.collectAsState()
    val dialing by app.link.asking.collectAsState()
    val asking = held(dialing)
    val pressing = rememberPending()
    val late = away(state)
    // A person's try, from here or from the rail: once it has ended, a phone still away is said to be, and one it
    // reached is said for a moment. Counted from the press, since a dial can fail before a frame shows it.
    var asked by remember { mutableStateOf(0L) }
    var tried by remember { mutableStateOf<KClass<*>?>(null) }
    var reached by remember { mutableStateOf(false) }
    val kind = state::class
    LaunchedEffect(dialing) { if (dialing && asked == 0L) asked = System.nanoTime() }
    LaunchedEffect(asked, dialing, kind) {
        if (asked == 0L) {
            if (tried != kind) tried = null
            return@LaunchedEffect
        }
        if (dialing) return@LaunchedEffect
        // No sooner than the button is itself again, and with a moment for the state to follow the dial.
        delay(maxOf(SETTLE_MS, PENDING_MS - (System.nanoTime() - asked) / 1_000_000))
        asked = 0L
        if (kind == LinkState.Connected::class) {
            tried = null
            reached = true
        } else tried = kind
    }
    LaunchedEffect(reached) {
        if (reached) {
            delay(REACHED_MS)
            reached = false
        }
    }
    val now: Notice? = if (page != Page.GALLERY && page != Page.LIVE && page != Page.SETTINGS && page != Page.GLASSES) null else when (val s = state) {
        is LinkState.Searching -> if (!late) null else Notice(if (tried == s::class) T.phoneStillGone else T.phoneGone, Icons.Phone, Tone.PLAIN, Act.ASK)
        is LinkState.Refused -> when (s.refusal.code) {
            Refusal.DESKTOP_TOO_OLD -> Notice(T.updateThis, Icons.Phone, Tone.SIGNAL, Act.UPDATE)
            Refusal.PHONE_TOO_OLD -> Notice(T.updatePhone, Icons.Phone, Tone.SIGNAL)
            else -> Notice(if (tried == s::class) T.stillRefused else T.refusedByPhone, Icons.Phone, Tone.SIGNAL, Act.ASK)
        }
        is LinkState.Connected -> if (reached) Notice(T.phoneBack, Icons.Check, Tone.PLAIN) else null
        LinkState.Unlinked -> null
    }
    // A locked control that is pressed while the card says why is answered by the card: it lights for a moment,
    // and the words are not said a second time.
    val trouble = now != null && state !is LinkState.Connected
    LaunchedEffect(trouble) { onStands(trouble) }
    val pressed = LocalNotice.current
    val holds = rememberUpdatedState(trouble)
    val lit = remember { Animatable(0f) }
    LaunchedEffect(pressed) {
        if (pressed != null) snapshotFlow { pressed.at }.drop(1).collectLatest {
            if (holds.value) {
                lit.animateTo(1f, tween(120))
                lit.animateTo(0f, tween(480))
            }
        }
    }
    // The card leaves with its last words on.
    val kept = remember { Held(now) }
    if (now != null) kept.value = now
    Fades(now != null) {
        Box(Modifier.floating(lerp(Visor.colors.raised, Visor.colors.control, lit.value))) {
            // Other words take their place where they stand: the card does not leave and come back.
            Crossfade(kept.value, animationSpec = tween(150)) { said ->
                if (said != null) Row(
                    Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(start = 16.dp, end = if (said.act != null) 11.dp else 16.dp, top = 11.dp, bottom = 11.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(said.icon, null, Modifier.size(16.dp), tint = if (said.tone == Tone.SIGNAL) Visor.colors.signal else Visor.colors.textSecondary)
                    Text(
                        said.words, style = Visor.type.body, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        color = if (said.tone == Tone.SIGNAL) Visor.colors.signal else Visor.colors.textPrimary,
                        // Read out when it comes and when it changes, without taking the focus.
                        modifier = Modifier.weight(1f).padding(start = 10.dp).semantics { liveRegion = LiveRegionMode.Polite },
                    )
                    when (said.act) {
                        Act.ASK -> Hint(null, chord("R"), Modifier.padding(start = 12.dp)) {
                            Pill(T.tryAgain, {
                                asked = System.nanoTime()
                                pressing.run { app.link.ask() }
                            }, quiet = true, small = true, busy = asking || pressing.busy)
                        }
                        Act.UPDATE -> Pill(T.updateThisFix, { Platform.browse(DOWNLOAD) }, Modifier.padding(start = 12.dp), quiet = true, small = true)
                        null -> {}
                    }
                }
            }
        }
    }
}

// A card of the corner. On the canvas its line tells it from the ground, over a page's own cards its shadow does.
@Composable
private fun Modifier.floating(fill: Color = Visor.colors.raised): Modifier {
    val shape = RoundedCornerShape(CARD_RADIUS)
    return fillMaxWidth().shadow(12.dp, shape).background(fill, shape).border(1.dp, Visor.colors.hairline, shape)
}

/** An import under way, over the notice: it never stands in front of the page. The Home says it in its own place. */
@Composable
private fun ImportTray(app: App, steady: Boolean, modifier: Modifier) {
    val now by app.importer.now.collectAsState()
    val missed by app.importer.missed.collectAsState()
    val brought by app.importer.brought.collectAsState()
    // How it ended is said for a moment, then the tray goes.
    LaunchedEffect(brought) {
        if (brought != null) {
            delay(BROUGHT_MS)
            app.importer.seen()
        }
    }
    val shown = now != null || missed.isNotEmpty() || brought != null
    // The tray leaves with its last words on: while it goes there is no import and nothing missed to read them from.
    val kept = remember { Held(Triple(now, missed, brought)) }
    if (shown) kept.value = Triple(now, missed, brought)
    Fades(shown && steady, modifier) {
        Column(Modifier.floating().padding(14.dp)) {
            ImportWords(app, kept.value.first, kept.value.second, kept.value.third)
        }
    }
}

/** How an import goes, what it could not bring, or what it brought. */
@Composable
fun ImportWords(app: App, run: Importing?, missed: List<Missed>, brought: Int? = null) {
    if (run != null) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            // A phone that is away is waited for, and said to be.
            if (run.step == Importing.Step.WAITING) Box(Modifier.padding(end = 10.dp)) { Spinner(14.dp, Visor.colors.textSecondary) }
            Text(
                when (run.step) {
                    Importing.Step.WAITING -> T.waitingForPhone
                    Importing.Step.FROM_GLASSES -> T.fromGlasses
                    Importing.Step.COPYING -> T.importing.fill((run.done + 1).coerceAtMost(run.total), run.total)
                },
                style = Visor.type.body, color = if (run.step == Importing.Step.WAITING) Visor.colors.textSecondary else Visor.colors.textPrimary,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
            )
            Pill(T.stop, { app.importer.cancel() }, Modifier.padding(start = 12.dp), quiet = true, small = true)
        }
        val part = if (run.size > 0) run.received.toFloat() / run.size else 0f
        Bar((run.done + part) / run.total.coerceAtLeast(1), Modifier.fillMaxWidth().padding(top = 12.dp))
    } else if (missed.isNotEmpty()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(T.notImported.fill(missed.size), style = Visor.type.body, color = Visor.colors.signal, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(why(missed.first().why), style = Visor.type.label, color = Visor.colors.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
            }
            Pill(T.tryAgain, { app.importer.add(missed.map { it.item }) }, Modifier.padding(start = 12.dp), quiet = true, small = true)
            RoundIcon(Icons.Close, T.dismiss, { app.importer.clearMissed() }, Modifier.padding(start = 4.dp), size = 28.dp, tint = Visor.colors.textSecondary)
        }
    } else if (brought != null) {
        Row(Modifier.height(30.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Check, null, Modifier.size(16.dp), tint = Visor.colors.textSecondary)
            Text(T.importedCount.fill(brought), style = Visor.type.body, color = Visor.colors.textPrimary, modifier = Modifier.padding(start = 8.dp))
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
// As long as the phone app keeps the same words up.
private const val NOTICE_MS = 2_400L
private const val REACHED_MS = 1_500L
private const val SETTLE_MS = 250L
// As long as a card takes to fade out.
private const val LEAVE_MS = 120L
private const val BROUGHT_MS = 3_000L
private val NARROW = 1280.dp
// A step up from the canvas, so the rail reads as the window's own and the page beside it as the stage.
private val RAIL_FILL = Color(0xFF0A0A0B)
const val DOWNLOAD = "https://visor.macedonga.com/desktop/"
