package com.macedonga.visor.desktop.ui

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ContextMenuArea
import androidx.compose.foundation.ContextMenuItem
import androidx.compose.foundation.DefaultContextMenuRepresentation
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.LocalContextMenuRepresentation
import androidx.compose.foundation.TooltipArea
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.macedonga.visor.core.design.Visor
import com.macedonga.visor.core.link.LinkState
import com.macedonga.visor.core.link.SettingNote
import com.macedonga.visor.core.link.SettingsSection
import com.macedonga.visor.core.link.SettingsTopic
import com.macedonga.visor.desktop.App
import com.macedonga.visor.desktop.T
import com.macedonga.visor.desktop.fill
import com.macedonga.visor.kit.protocol.GlassesSetting
import com.macedonga.visor.kit.protocol.Link
import com.macedonga.visor.kit.protocol.SettingKind
import java.math.BigDecimal
import java.text.Normalizer
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlinx.coroutines.launch

/**
 * The glasses' settings, laid out as the phone lays them out: its topics in a list, the chosen one's rows beside it,
 * and a search over every one. Advanced opens inside the list and holds every setting by the firmware's groups. Where
 * the window has the room the list hangs left of the page's column and the rows are the column; in a smaller window
 * the list takes the column's first part. While the glasses are away the last values stay on show, locked.
 */
@Composable
fun SettingsPage(app: App, serial: String?) {
    val state by app.phone.state.collectAsState()
    val status by app.phone.status.collectAsState()
    val settings by app.phone.settings.collectAsState()
    val layout by app.phone.layout.collectAsState()
    val wanted by app.phone.wanted.collectAsState()
    val online = state is LinkState.Connected
    val ready = online && status?.link == Link.CONNECTED
    val display = status?.display == true
    var query by remember { mutableStateOf("") }
    var chosen by remember { mutableStateOf(kept) }

    // A phone that does not send its layout still has the settings: they fall into the groups the catalogue gives them.
    val topics = remember(layout, settings) {
        layout?.topics?.takeIf { it.isNotEmpty() }
            ?: settings.values.groupBy { it.group ?: "" }.toSortedMap().map { (group, list) ->
                SettingsTopic(group, groupTitle(group.ifEmpty { null }), listOf(SettingsSection(keys = list.map { it.key })))
            }
    }
    val notes = layout?.notes.orEmpty()
    val pins = layout?.pins.orEmpty().mapNotNull(settings::get)
    // With the phone's topics there is more than they show: every setting, by the firmware's own groups.
    val curated = layout?.topics?.isNotEmpty() == true
    val byGroup = remember(settings, notes) {
        settings.values.groupBy { it.group ?: OTHER }.mapValues { (_, list) -> list.sortedBy { labelOf(it, notes[it.key]) } }
    }
    // The phone's order, then whatever a newer catalogue adds. Another model's groups come last.
    val (own, others) = (GROUPS.filter { it in byGroup } + (byGroup.keys - GROUPS.toSet()).sorted()).partition { display || it !in DISPLAY_GROUPS }
    // Every place of the list, in its order.
    val stops = buildList {
        if (pins.isNotEmpty()) add(PINNED)
        topics.forEach { add(it.id) }
        if (curated) {
            add(CHANGED)
            (own + others).forEach { add(GROUP + it) }
        }
    }
    val place = chosen?.takeIf { it in stops } ?: stops.firstOrNull()

    // Where a setting lives among the topics, for what the search finds.
    val homes = remember(topics) { topics.flatMap { t -> t.sections.flatMap { s -> s.keys.map { it to t.id } } }.toMap() }
    val words = fold(query.trim())
    val hits = remember(words, settings, notes, homes) {
        if (words.isEmpty()) emptySet() else settings.values.filter {
            // One that only Advanced holds is found by its group's name too.
            words in fold(labelOf(it, notes[it.key]) + " " + it.key + if (it.key in homes) "" else " " + groupTitle(it.group))
        }.mapTo(HashSet()) { it.key }
    }
    fun named(rows: List<GlassesSetting>) = rows.sortedBy { labelOf(it, notes[it.key]) }
    fun parts(at: String?): List<Part> = when {
        at == null -> emptyList()
        // Under the place each lives in, so a row needs no line to say where it is.
        at == SEARCH -> topics.map { t -> Part(t.title, named(t.sections.flatMap { it.keys }.distinct().filter { it in hits }.mapNotNull(settings::get))) } +
            (own + others).map { g -> Part(T.advanced + " › " + groupTitle(g), byGroup[g].orEmpty().filter { it.key in hits && it.key !in homes }, raw = true, dim = g in others) }
        at == PINNED -> listOf(Part(null, pins))
        at == CHANGED -> (own + others).map { g -> Part(groupTitle(g), byGroup[g].orEmpty().filter(::changed), raw = true, dim = g in others) }
        at.startsWith(GROUP) -> at.removePrefix(GROUP).let { g -> listOf(Part(null, byGroup[g].orEmpty(), raw = true, dim = g in others)) }
        else -> topics.firstOrNull { it.id == at }?.sections.orEmpty().map { Part(it.title, it.keys.distinct().mapNotNull(settings::get)) }
    }.filter { it.rows.isNotEmpty() }
    // While something is searched for, the places that hold none of it step back.
    fun lit(id: String): Boolean = words.isEmpty() || when {
        id == ADVANCED -> hits.isNotEmpty()
        id == PINNED -> pins.any { it.key in hits }
        id == CHANGED -> settings.values.any { it.key in hits && changed(it) }
        id.startsWith(GROUP) -> byGroup[id.removePrefix(GROUP)].orEmpty().any { it.key in hits }
        else -> topics.firstOrNull { it.id == id }?.sections.orEmpty().any { s -> s.keys.any { it in hits } }
    }
    fun title(id: String): String = when {
        id == PINNED -> T.pinned
        id == CHANGED -> T.changedSettings
        id.startsWith(GROUP) -> groupTitle(id.removePrefix(GROUP))
        else -> topics.firstOrNull { it.id == id }?.title.orEmpty()
    }

    val pair = shown(app, serial)
    val focus = LocalFocusManager.current
    val list = remember { FocusRequester() }
    var seek by remember { mutableStateOf(0) }
    var inList by remember { mutableStateOf(false) }
    // The arrows moved the choice: it wears a ring until the pointer chooses again.
    var keyed by remember { mutableStateOf(false) }
    fun choose(id: String, keys: Boolean) {
        chosen = id
        kept = id
        query = ""
        keyed = keys
    }
    val listed = stops.isNotEmpty() && !pair.other
    if (listed) {
        KeyLayer { event ->
            if (event.type == KeyEventType.KeyDown && event.isCommand && !event.isAltPressed && event.key == Key.F) {
                seek++
                true
            } else false
        }
        // The arrows work on arrival, before anything is clicked.
        LaunchedEffect(Unit) { runCatching { list.requestFocus() } }
    }
    Page(T.settings, phone = app, scrolls = false) {
        // Settings are the connected pair's. Another pair says so, with the one thing that gets to its own.
        if (pair.other) {
            val switching = rememberSwitch(app)
            val wants = pair.pair?.serial
            Card {
                RowFrame(T.glassesAway, problem = T.notConnected.takeIf { wants != null && switching.missed == wants }) {
                    if (wants != null) SwitchPill(switching, wants, online, small = true)
                }
            }
            return@Page
        }
        if (stops.isEmpty()) {
            // Read once the phone answers: until then there is nothing to lay out, and a short wait shows nothing.
            if (late(online)) Box(Modifier.weight(1f).fillMaxWidth().padding(bottom = Frame.BOTTOM), contentAlignment = Alignment.Center) { Spinner(18.dp, Visor.colors.textSecondary) }
            return@Page
        }
        // The list hangs in the margin where that leaves air between it and the rail.
        val hangs = LocalMargin.current >= LIST + NAV_GAP + AIR
        Box(Modifier.weight(1f).fillMaxWidth()) {
            Column(Modifier.offset(x = if (hangs) -(LIST + NAV_GAP) else 0.dp).width(LIST).fillMaxHeight()) {
                SearchField(query, { query = it }, T.search, Modifier.fillMaxWidth().onPreviewKeyEvent { event ->
                    if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    when (event.key) {
                        // First the words go, then the typing: back to the list.
                        Key.Escape -> {
                            if (query.isNotEmpty()) query = "" else list.requestFocus()
                        }
                        Key.DirectionDown -> {
                            keyed = true
                            list.requestFocus()
                        }
                        else -> return@onPreviewKeyEvent false
                    }
                    true
                }, seek = seek)
                Gap(12.dp)
                TopicList(
                    stops, ::title, others.map { GROUP + it }, place, searching = words.isNotEmpty(), ::lit, settings.values.count(::changed),
                    ring = keyed && inList, focus = list, onFocus = { inList = it }, onChoose = ::choose,
                    onEnter = { focus.moveFocus(FocusDirection.Next) }, modifier = Modifier.weight(1f),
                )
            }
            // A context menu in the app's own colours.
            val menu = DefaultContextMenuRepresentation(Visor.colors.control, Visor.colors.textPrimary, Color(0xFF47474B))
            // What the search last found, for the rows it leaves behind while they fade.
            val found = remember { arrayOf(emptyList<Part>()) }
            if (words.isNotEmpty()) found[0] = parts(SEARCH)
            BoxWithConstraints(Modifier.fillMaxSize().padding(start = if (hangs) 0.dp else LIST + NAV_GAP)) {
                CompositionLocalProvider(LocalContextMenuRepresentation provides menu, LocalTight provides (maxWidth < 480.dp)) {
                    // A place takes the other's place with a fade and nothing else, and starts at its top.
                    Crossfade(if (words.isEmpty()) place else SEARCH, animationSpec = tween(150)) { at ->
                        val shown = if (at == SEARCH) found[0] else parts(at)
                        val rows = rememberLazyListState()
                        if (at == SEARCH) LaunchedEffect(words) { rows.scrollToItem(0) }
                        val lines = lines(
                            shown,
                            // Why nothing answers a click, where the eye starts. A phone that is away says so itself, above.
                            away = T.glassesAway.takeIf { online && !ready },
                            none = when {
                                shown.isNotEmpty() -> null
                                at == SEARCH -> T.noResults
                                at == CHANGED -> T.noneChanged
                                else -> null
                            },
                        )
                        LazyColumn(Modifier.fillMaxSize(), rows, contentPadding = PaddingValues(bottom = Frame.BOTTOM)) {
                            items(lines, key = { it.id }, contentType = { it::class }) { line ->
                                when (line) {
                                    is Head -> Box(Modifier.graphicsLayer { alpha = if (line.dim) OTHER_MODEL else 1f }) {
                                        if (line.text != null) SectionLabel(line.text, top = if (line.first) 0.dp else Frame.SECTION) else Gap(Frame.BLOCK)
                                    }
                                    is Words -> Column {
                                        Card { RowFrame(line.text, ink = if (line.quiet) Visor.colors.textSecondary else Visor.colors.textPrimary) }
                                        if (!line.quiet) Gap(Frame.BLOCK)
                                    }
                                    is One -> {
                                        val up = if (line.top) CARD_RADIUS else 0.dp
                                        val down = if (line.bottom) CARD_RADIUS else 0.dp
                                        Column(
                                            Modifier.fillMaxWidth().graphicsLayer { alpha = if (line.dim) OTHER_MODEL else 1f }
                                                .clip(RoundedCornerShape(up, up, down, down)).background(Visor.colors.raised),
                                        ) {
                                            if (!line.top) Hairline()
                                            SettingRow(app, line.setting, notes[line.setting.key], wanted[line.setting.key], ready, line.raw)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private const val PINNED = "\u0000pinned"
private const val ADVANCED = "\u0000advanced"
private const val CHANGED = "\u0000changed"
private const val GROUP = "\u0000group:"
private const val SEARCH = "\u0000search"

// The search and the list of places, and what parts them from the rows.
private val LIST = 184.dp
private val NAV_GAP = 24.dp

// The least between the rail and a list that hangs: with less it reads as a second rail.
private val AIR = 40.dp

// Rows too narrow for a control at its full width.
private val LocalTight = compositionLocalOf { false }

// The place last on show, to come back to in the same run.
private var kept: String? = null

/** [text] as the search compares it: no capitals and no accents. */
private fun fold(text: String): String = MARKS.replace(Normalizer.normalize(text, Normalizer.Form.NFD), "").lowercase()

private val MARKS = Regex("\\p{M}+")

/** Rows on one card, under their [title] when they have one. [raw] is Advanced's look; [dim] is another model's. */
private class Part(val title: String?, val rows: List<GlassesSetting>, val raw: Boolean = false, val dim: Boolean = false)

// The parts as the lines of a list that draws only what is on show: a search may find hundreds.
private sealed class Line(val id: String)
private class Head(id: String, val text: String?, val first: Boolean, val dim: Boolean) : Line(id)
private class One(id: String, val setting: GlassesSetting, val raw: Boolean, val dim: Boolean, val top: Boolean, val bottom: Boolean) : Line(id)
private class Words(id: String, val text: String, val quiet: Boolean) : Line(id)

private fun lines(parts: List<Part>, away: String?, none: String?): List<Line> = buildList {
    if (away != null) add(Words("away", away, quiet = false))
    if (none != null) add(Words("none", none, quiet = true))
    parts.forEachIndexed { i, part ->
        if (part.title != null || i > 0) add(Head("head $i", part.title, i == 0, part.dim))
        part.rows.forEachIndexed { j, setting -> add(One("$i ${setting.key}", setting, part.raw, part.dim, j == 0, j == part.rows.lastIndex)) }
    }
}

/**
 * The places: what is pinned, the phone's topics, and Advanced, which opens under its own name while one of its own
 * is chosen. One stop for the Tab key; the arrows move the choice, and the rows follow at once.
 */
@Composable
private fun TopicList(
    stops: List<String>, title: (String) -> String, others: List<String>, place: String?, searching: Boolean, lit: (String) -> Boolean, changed: Int,
    ring: Boolean, focus: FocusRequester, onFocus: (Boolean) -> Unit, onChoose: (String, Boolean) -> Unit, onEnter: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scroll = rememberScrollState()
    // Where each stands in the list, to keep the one the arrows chose on show.
    val spans = remember { HashMap<String, IntRange>() }
    val open = place == CHANGED || place?.startsWith(GROUP) == true
    val turn by animateFloatAsState(if (open) 90f else 0f, tween(150))
    LaunchedEffect(place, ring) {
        if (!ring) return@LaunchedEffect
        withFrameNanos { }
        val span = spans[place] ?: return@LaunchedEffect
        if (span.first < scroll.value) scroll.scrollTo(span.first)
        else if (span.last > scroll.value + scroll.viewportSize) scroll.scrollTo(span.last - scroll.viewportSize)
    }
    Column(
        modifier.fillMaxWidth().focusRequester(focus).onFocusChanged { onFocus(it.isFocused) }.focusable()
            .onKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown || event.isAltPressed) return@onKeyEvent false
                val now = stops.indexOf(place)
                val to = when (event.key) {
                    Key.DirectionUp -> now - 1
                    Key.DirectionDown -> now + 1
                    Key.MoveHome -> 0
                    Key.MoveEnd -> stops.lastIndex
                    Key.Enter, Key.NumPadEnter -> {
                        onEnter()
                        return@onKeyEvent true
                    }
                    else -> return@onKeyEvent false
                }
                onChoose(stops[to.coerceIn(0, stops.lastIndex)], true)
                true
            }
            .verticalScroll(scroll).padding(bottom = 24.dp),
    ) {
        fun faint(id: String) = (if (lit(id)) 1f else 0.4f) * (if (id in others) OTHER_MODEL else 1f)
        for (id in stops) {
            val inside = id == CHANGED || id.startsWith(GROUP)
            if (id == CHANGED) {
                Hairline(Modifier.padding(12.dp))
                TopicItem(T.advanced, chosen = false, faint = faint(ADVANCED), turn = turn) {
                    focus.requestFocus()
                    onChoose(CHANGED, false)
                }
            }
            if (inside && !open) break
            if (id == others.firstOrNull()) {
                Text(T.otherModels, style = Visor.type.label, color = Visor.colors.textTertiary, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 24.dp, top = 16.dp, bottom = 6.dp))
            }
            TopicItem(
                // What is searched for is on show, not a place: none is the chosen one.
                title(id), chosen = id == place && !searching, inset = if (inside) 12.dp else 0.dp, ring = ring && id == place && !searching, faint = faint(id),
                count = if (id == CHANGED) changed else 0,
                modifier = Modifier.onPlaced { spans[id] = it.positionInParent().y.roundToInt().let { top -> top..top + it.size.height } },
            ) {
                focus.requestFocus()
                onChoose(id, false)
            }
        }
    }
}

/** One place in the list. A name too long for its line is whole on a pointer that rests on it. */
@Composable
private fun TopicItem(
    title: String, chosen: Boolean, modifier: Modifier = Modifier, inset: Dp = 0.dp, ring: Boolean = false, faint: Float = 1f, count: Int = 0,
    turn: Float? = null, onClick: () -> Unit,
) {
    val touch = remember { MutableInteractionSource() }
    val hovered by touch.collectIsHoveredAsState()
    var cut by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(8.dp)
    Hint(title.takeIf { cut }, modifier = modifier) {
        Row(
            Modifier.fillMaxWidth().height(32.dp).graphicsLayer { alpha = faint }.clip(shape)
                .background(if (chosen) CHOSEN else if (hovered) HOVER else Color.Transparent)
                .then(if (ring) Modifier.border(1.dp, Color.White.copy(alpha = 0.4f), shape) else Modifier)
                .hoverable(touch).pointerHoverIcon(PointerIcon.Hand)
                // The list is the stop for the Tab key, not each of its items.
                .focusProperties { canFocus = false }.clickable(touch, null, onClick = onClick)
                .padding(start = 12.dp + inset, end = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                title, style = Visor.type.body, color = if (chosen || hovered) Visor.colors.textPrimary else Visor.colors.textSecondary,
                maxLines = 1, overflow = TextOverflow.Ellipsis, onTextLayout = { cut = it.hasVisualOverflow }, modifier = Modifier.weight(1f),
            )
            if (count > 0) Text(count.toString(), style = Visor.type.label, color = Visor.colors.textTertiary, modifier = Modifier.padding(start = 8.dp))
            if (turn != null) Icon(Icons.Chevron, null, Modifier.size(14.dp).graphicsLayer { rotationZ = turn }, tint = Visor.colors.textTertiary)
        }
    }
}

/** Set to something other than what the firmware starts with. Numbers are compared as numbers: 1 is 1.0. */
private fun changed(setting: GlassesSetting): Boolean {
    val value = setting.value ?: return false
    val default = setting.default ?: return false
    val a = value.toDoubleOrNull()
    val b = default.toDoubleOrNull()
    return if (a != null && b != null) a != b else value != default
}

/** A firmware group's name in this computer's language; the catalogue's English names are the ids. */
private fun groupTitle(group: String?): String = when (group) {
    "Glasses" -> T.groupGlasses
    "Sound" -> T.groupSound
    "Touch and gestures" -> T.groupTouch
    "Camera" -> T.groupCamera
    "Video and live" -> T.groupVideo
    "Meta AI" -> T.groupMetaAi
    "Live AI and translation" -> T.groupLiveAi
    "Calls and messages" -> T.groupCalls
    "Notifications" -> T.groupNotifications
    "Music and media" -> T.groupMedia
    "Connectivity" -> T.groupConnectivity
    "Health and fitness" -> T.groupHealth
    "Accessibility" -> T.groupAccessibility
    "Privacy and data" -> T.groupPrivacy
    "Updates and system" -> T.groupUpdates
    "Display" -> T.groupDisplay
    "Neural band gestures" -> T.groupBand
    "Developer and tests" -> T.groupDeveloper
    null, OTHER -> T.groupOther
    else -> group
}

// The phone's order of the firmware's groups.
private val GROUPS = listOf(
    "Glasses", "Sound", "Touch and gestures", "Camera", "Video and live", "Meta AI", "Live AI and translation",
    "Calls and messages", "Notifications", "Music and media", "Connectivity", "Health and fitness",
    "Accessibility", "Privacy and data", "Updates and system", "Display", "Neural band gestures",
    "Developer and tests", "Other",
)
private const val OTHER = "Other"

// The Display's own.
private val DISPLAY_GROUPS = setOf("Display", "Neural band gestures")
private const val OTHER_MODEL = 0.55f

/**
 * One setting: a switch, a choice, a slider, or its value when it is only for reading. [raw] is how Advanced shows
 * it: with a mark when it is not at its default and the way back to it, its key on a pointer that rests, and a
 * read-only one as plain words with a lock.
 */
@Composable
private fun SettingRow(app: App, setting: GlassesSetting, note: SettingNote?, wanted: String?, ready: Boolean, raw: Boolean = false) {
    val scope = rememberCoroutineScope()
    val value = wanted ?: setting.value ?: setting.default
    val open = ready && setting.writable
    // A change the glasses did not take: the control is back where it was, and the row says so until the next change.
    var missed by remember(setting.key) { mutableStateOf(false) }
    fun write(next: String) {
        missed = false
        scope.launch { if (!app.phone.set(setting.key, next)) missed = true }
    }
    val typing = remember(setting.key) { Typing() }
    val trouble = typing.problem ?: T.notSaved.takeIf { typing.failed || missed }
    if (!raw) {
        RowFrame(labelOf(setting, note), problem = trouble, locked = !open) { Control(app, setting, note, value, wanted, open, typing, ::write) }
        return
    }
    val clipboard = LocalClipboardManager.current
    val touch = remember { MutableInteractionSource() }
    val hovered by touch.collectIsHoveredAsState()
    val moved = changed(setting)
    ContextMenuArea(items = { listOf(ContextMenuItem(T.copyKey) { clipboard.setText(AnnotatedString(setting.key)) }) }) {
        // The key a program would use, for whoever looks for it.
        Hint(setting.key) {
            Box(Modifier.hoverable(touch)) {
                if (!setting.writable) {
                    // Only for reading: said in words, since a switch that never answers looks broken.
                    RowFrame(labelOf(setting, note)) {
                        Text(valueWords(setting, value), style = Visor.type.label, color = Visor.colors.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 240.dp))
                        Icon(Icons.Lock, T.readOnly, Modifier.padding(start = 8.dp).size(16.dp), tint = Visor.colors.textTertiary)
                    }
                } else {
                    RowFrame(labelOf(setting, note), problem = trouble, locked = !open) {
                        val default = setting.default
                        if (moved && hovered && open && wanted == null && default != null && trouble == null && !typing.busy) {
                            Pill(T.reset, {
                                typing.clear()
                                write(default)
                            }, Modifier.padding(end = 12.dp), quiet = true, small = true)
                        }
                        Control(app, setting, note, value, wanted, open, typing, ::write)
                    }
                }
                // Not as the firmware starts it.
                if (moved) Box(Modifier.align(Alignment.CenterStart).size(2.dp, 24.dp).background(Color.White.copy(alpha = 0.6f)))
            }
        }
    }
}

/** What is typed into a setting's field and is not on the glasses yet, and how its last write went. */
private class Typing {
    var draft by mutableStateOf<TextFieldValue?>(null)

    // What the glasses had when the typing began. Only a text that differs from it is written: a field that was
    // clicked and left must not put back a value that changed elsewhere in the meantime.
    var base: String? = null
    var problem by mutableStateOf<String?>(null)
    var failed by mutableStateOf(false)
    var busy by mutableStateOf(false)

    fun clear() {
        draft = null
        base = null
        problem = null
        failed = false
    }
}

// Written by hand: words, or a number with no two ends to slide between.
private fun typed(setting: GlassesSetting): Boolean = setting.writable && setting.options.isEmpty() && when (setting.kind) {
    SettingKind.STRING -> true
    SettingKind.INT, SettingKind.FLOAT -> setting.range?.min == null || setting.range?.max == null
    else -> false
}

/** What to send for [text], or what is wrong with it. A comma is a decimal point too. */
private fun checked(setting: GlassesSetting, text: String): Pair<String, String?> {
    if (setting.kind == SettingKind.STRING) return text to null
    val number = text.trim().replace(',', '.').toBigDecimalOrNull() ?: return text to T.enterNumber
    val whole = setting.kind == SettingKind.INT
    if (whole && number.stripTrailingZeros().scale() > 0) return text to T.wholeOnly
    fun plain(end: Double) = if (end == Math.floor(end)) end.toLong().toString() else end.toString()
    setting.range?.min?.let { if (number.toDouble() < it) return text to T.atLeast.fill(plain(it)) }
    setting.range?.max?.let { if (number.toDouble() > it) return text to T.atMost.fill(plain(it)) }
    return (if (whole) number.toBigInteger().toString() else number.toPlainString()) to null
}

/**
 * A value typed in its row. It is written on Enter and on leaving the field, never while typing: each write crosses
 * to the phone and on to the glasses. Escape puts back what the glasses have. One that did not get there stays as
 * typed, with the way to try again.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ValueField(app: App, setting: GlassesSetting, value: String?, open: Boolean, waiting: Boolean, typing: Typing) {
    val number = setting.kind != SettingKind.STRING
    val saved = value.orEmpty()
    val focus = LocalFocusManager.current
    val window = LocalWindowInfo.current
    val place = LocalTyped.current
    val tight = LocalTight.current
    val hover = remember { MutableInteractionSource() }
    val hovered by hover.collectIsHoveredAsState()
    var focused by remember { mutableStateOf(false) }
    var bounds by remember { mutableStateOf<Rect?>(null) }
    val busy = typing.busy || waiting
    // A write that is quick shows nothing.
    val late = late(busy)

    fun changed() = typing.draft?.let { it.text != (typing.base ?: saved) } == true
    // [asked] by Enter or the way to try again. Leaving the field writes too, but never sends again by itself
    // what was already turned away.
    fun commit(asked: Boolean = true) {
        val text = typing.draft?.text ?: return
        if (typing.busy || typing.failed && !asked) return
        // Nothing new, or a number rubbed out: an empty text is a value, an empty number is not.
        if (!changed() || text == saved || number && text.isBlank()) return typing.clear()
        val (plain, problem) = checked(setting, text)
        typing.problem = problem
        if (problem != null) return
        typing.failed = false
        typing.busy = true
        // On the app's own scope: leaving the page does not take a write back.
        app.scope.launch {
            val done = app.phone.set(setting.key, plain)
            typing.busy = false
            if (!done) typing.failed = true else {
                // Written: what is in the field is what the glasses have, and the cursor stays where it was.
                typing.base = plain
                if (typing.draft?.text == text && plain != text) typing.draft = TextFieldValue(plain, TextRange(plain.length))
            }
        }
    }
    // Up and down change what is typed by one in its last place, ten with Shift. Nothing is written yet.
    fun step(by: Int) {
        val now = (typing.draft?.text ?: saved).trim().replace(',', '.').toBigDecimalOrNull() ?: return
        val places = if (setting.kind == SettingKind.INT) 0 else now.scale().coerceAtLeast(0)
        val next = now.add(BigDecimal(by).movePointLeft(places)).toPlainString()
        if (typing.draft == null) typing.base = saved
        typing.problem = null
        typing.failed = false
        typing.draft = TextFieldValue(next, TextRange(next.length))
    }
    if (focused) {
        KeyLayer { event ->
            if (event.type != KeyEventType.KeyDown) return@KeyLayer false
            when (event.key) {
                Key.Enter, Key.NumPadEnter -> commit()
                // First back to what the glasses have, then out of the field.
                Key.Escape -> if (changed() || typing.problem != null || typing.failed) typing.clear() else focus.clearFocus()
                Key.DirectionUp -> if (number) step(if (event.isShiftPressed) 10 else 1) else return@KeyLayer false
                Key.DirectionDown -> if (number) step(if (event.isShiftPressed) -10 else -1) else return@KeyLayer false
                else -> return@KeyLayer false
            }
            true
        }
    }
    // Leaving the page is leaving the field. Kept current: the first drawing's own would write against an old value.
    val leave by rememberUpdatedState {
        if (focused) place.bounds = null
        commit(asked = false)
    }
    DisposableEffect(Unit) { onDispose { leave() } }

    val bad = typing.problem != null || typing.failed
    val shape = RoundedCornerShape(8.dp)
    val style = Visor.type.body.copy(
        color = if (busy) Visor.colors.textSecondary else Visor.colors.textPrimary,
        textAlign = if (number) TextAlign.End else TextAlign.Start, fontFeatureSettings = "tnum",
    )
    val unit = setting.range?.unit.orEmpty()
    val field = @Composable {
        BasicTextField(
            value = typing.draft ?: TextFieldValue(saved),
            onValueChange = { next ->
                val edited = next.text != (typing.draft?.text ?: saved)
                if (typing.draft == null) typing.base = saved
                typing.draft = next
                if (edited) {
                    typing.failed = false
                    // Said when the field is left, taken back on the key that mends it.
                    if (typing.problem != null && checked(setting, next.text).second == null) typing.problem = null
                }
            },
            enabled = open,
            singleLine = true,
            textStyle = style,
            cursorBrush = SolidColor(Visor.colors.textPrimary),
            modifier = Modifier.width(if (number) 112.dp else if (tight) 200.dp else 320.dp).height(36.dp).clip(shape).background(Visor.colors.raised)
                .border(
                    if (focused && !bad) 2.dp else 1.dp,
                    when {
                        bad -> Visor.colors.signal
                        focused -> Color.White.copy(alpha = 0.6f)
                        hovered && open -> Visor.colors.control
                        else -> Visor.colors.hairline
                    },
                    shape,
                )
                .hoverable(hover)
                .onGloballyPositioned {
                    bounds = it.boundsInWindow()
                    if (focused) place.bounds = bounds
                }
                .onFocusChanged {
                    if (it.isFocused) place.bounds = bounds
                    if (focused && !it.isFocused) {
                        place.bounds = null
                        // The window going behind another is not leaving the field: nothing is written then.
                        if (window.isWindowFocused) commit(asked = false) else if (!changed()) typing.clear()
                    }
                    focused = it.isFocused
                },
            decorationBox = { inner ->
                Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                        // At rest a long text ends in an ellipsis; the field under it still takes the click.
                        val resting = !number && !focused
                        Box(Modifier.fillMaxWidth().alpha(if (resting) 0f else 1f), propagateMinConstraints = true) { inner() }
                        if (resting) Text(typing.draft?.text ?: saved, style = style, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (unit.isNotEmpty()) Text(unit, style = Visor.type.body, color = Visor.colors.textTertiary, modifier = Modifier.padding(start = 4.dp))
                }
            },
        )
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        // Where Reset stands: the way to try again, or the wait once it is long enough to be seen.
        if (typing.failed && !typing.busy) Pill(T.tryAgain, { commit() }, Modifier.padding(end = 8.dp), quiet = true, small = true)
        else if (late) Box(Modifier.padding(end = 8.dp)) { Spinner(14.dp, Visor.colors.textSecondary) }
        if (number) field() else {
            // The whole of a text too long for its field, on a pointer that rests there.
            TooltipArea(delayMillis = 600, tooltip = {
                if (!focused && saved.length > 40) {
                    Box(Modifier.widthIn(max = 360.dp).clip(shape).background(Visor.colors.control).padding(horizontal = 12.dp, vertical = 8.dp)) {
                        Text(saved, style = Visor.type.label, color = Visor.colors.textPrimary)
                    }
                }
            }) { field() }
        }
    }
}

/** A value as a person reads it: a choice's name, yes or no, a number with its unit. */
private fun valueWords(setting: GlassesSetting, value: String?): String = when {
    value == null -> "—"
    setting.options.isNotEmpty() -> setting.options.firstOrNull { it.value == value }?.label ?: value
    setting.kind == SettingKind.BOOL -> if (value == "true") T.valueOn else T.valueOff
    else -> value + setting.range?.unit.orEmpty()
}

@Composable
private fun Control(app: App, setting: GlassesSetting, note: SettingNote?, value: String?, wanted: String?, open: Boolean, typing: Typing, write: (String) -> Unit) {
    run {
        val waiting = wanted != null || setting.pending
        if (typed(setting)) {
            ValueField(app, setting, value, open, waiting, typing)
            return@run
        }
        if (late(waiting)) Box(Modifier.padding(end = 10.dp)) { Spinner(14.dp, Visor.colors.textSecondary) }
        val range = setting.range
        when {
            setting.options.isNotEmpty() -> Choice(setting.options.map { it.value to it.label }, value, open, max = if (LocalTight.current) 180.dp else 260.dp, onPick = write)
            setting.kind == SettingKind.BOOL -> {
                val invert = note?.invert == true
                val on = (value == "true") != invert
                Toggle(on, if (open) { now: Boolean -> write((now != invert).toString()) } else null, locked = !open)
            }
            range?.min != null && range.max != null && value?.toDoubleOrNull() != null -> {
                val whole = setting.kind == SettingKind.INT
                Slide(
                    value.toDouble().toFloat(), range.min!!.toFloat()..range.max!!.toFloat(), (range.step ?: if (whole) 1.0 else 0.0).toFloat(), open,
                    label = { (if (whole) it.toDouble().roundToLong().toString() else "%.1f".format(it)) + range.unit },
                    onDone = { write(if (whole) it.toDouble().roundToLong().toString() else it.toString()) },
                )
            }
            else -> Text(value.orEmpty(), style = Visor.type.label, color = Visor.colors.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 240.dp))
        }
    }
}

/** The phone's words for a setting, else the catalogue's, else its key made readable. */
private fun labelOf(setting: GlassesSetting, note: SettingNote?): String =
    note?.label ?: setting.label ?: setting.key.replace('_', ' ').replaceFirstChar { it.uppercase() }
