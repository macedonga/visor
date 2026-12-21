package com.macedonga.visor.desktop.ui

import androidx.compose.foundation.ContextMenuArea
import androidx.compose.foundation.ContextMenuItem
import androidx.compose.foundation.DefaultContextMenuRepresentation
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.LocalContextMenuRepresentation
import androidx.compose.foundation.TooltipArea
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.rememberScrollbarAdapter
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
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
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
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
import kotlin.math.roundToLong
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The glasses' settings, laid out as the phone lays them out: its topics on the left, a topic's rows on the right,
 * and a search over every one. While the glasses are away the last values stay on show, locked.
 */
@Composable
fun SettingsPage(app: App, serial: String?) {
    val state by app.phone.state.collectAsState()
    val status by app.phone.status.collectAsState()
    val settings by app.phone.settings.collectAsState()
    val layout by app.phone.layout.collectAsState()
    val wanted by app.phone.wanted.collectAsState()
    val ready = state is LinkState.Connected && status?.link == Link.CONNECTED
    var query by remember { mutableStateOf("") }
    var chosen by remember { mutableStateOf<String?>(null) }
    // Inside Advanced: the firmware group that is open, none for the list of them.
    var group by remember { mutableStateOf<String?>(null) }

    // A phone that does not send its layout still has the settings: they fall into the groups the catalogue gives them.
    val topics = remember(layout, settings) {
        layout?.topics?.takeIf { it.isNotEmpty() }
            ?: settings.values.groupBy { it.group ?: "" }.toSortedMap().map { (group, list) ->
                SettingsTopic(group, group.ifEmpty { T.settings }, listOf(SettingsSection(keys = list.map { it.key })))
            }
    }
    val pins = layout?.pins.orEmpty().filter { it in settings }
    val notes = layout?.notes.orEmpty()
    // With the phone's topics there is more than they show: every setting, by the firmware's own groups.
    val curated = layout?.topics?.isNotEmpty() == true
    val shown = chosen?.takeIf { id -> id == PINNED && pins.isNotEmpty() || id == ADVANCED && curated || topics.any { it.id == id } }
        ?: if (pins.isNotEmpty()) PINNED else topics.firstOrNull()?.id
    // Where a setting lives, for what the search finds.
    val homes = remember(topics, curated) { if (curated) topics.flatMap { t -> t.sections.flatMap { s -> s.keys.map { it to t.title } } }.toMap() else emptyMap() }

    val pair = shown(app, serial)
    PageColumn(1000.dp, scrolls = false) {
        PageTitle(T.settings, sub = pair.name)
        LinkTrouble(app, Modifier.padding(bottom = 14.dp))
        // Settings are the connected pair's. Another pair says so, with the one thing that gets to its own.
        if (pair.other) {
            val scope = rememberCoroutineScope()
            val notice = LocalNotice.current
            var connecting by remember { mutableStateOf(false) }
            Card {
                RowFrame(T.connectThese) {
                    Pill(T.connect, {
                        val wanted = pair.pair?.serial ?: return@Pill
                        connecting = true
                        scope.launch {
                            if (!app.phone.use(wanted)) notice.show(T.noAnswer)
                            connecting = false
                        }
                    }, small = true, enabled = state is LinkState.Connected, busy = connecting)
                }
            }
            return@PageColumn
        }
        if (settings.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                if (state is LinkState.Connected) Spinner() else Text(T.settingsEmpty, style = Visor.type.body, color = Visor.colors.textSecondary)
            }
            return@PageColumn
        }
        Row(Modifier.fillMaxSize()) {
            Column(Modifier.width(240.dp).fillMaxHeight()) {
                SearchField(query, { query = it }, T.search, Modifier.fillMaxWidth())
                Gap(12.dp)
                Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
                    if (pins.isNotEmpty()) TopicLine(T.pinned, shown == PINNED && query.isBlank()) { chosen = PINNED; query = "" }
                    for (topic in topics) TopicLine(topic.title, shown == topic.id && query.isBlank()) { chosen = topic.id; query = "" }
                    if (curated) {
                        Hairline(Modifier.padding(vertical = 16.dp))
                        TopicLine(T.advanced, shown == ADVANCED && query.isBlank()) {
                            chosen = ADVANCED
                            group = null
                            query = ""
                        }
                    }
                }
            }
            Box(Modifier.weight(1f).fillMaxHeight().padding(start = 40.dp)) {
                // Each place starts at its top.
                val scroll = key(shown, group) { rememberScrollState() }
                Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(bottom = 96.dp, end = 12.dp)) {
                    // Why nothing answers a click, where the eye starts.
                    if (!ready) {
                        Card { RowFrame(T.settingsLocked, sub = pairWords(pair, state is LinkState.Connected)) }
                        Gap(14.dp)
                    }
                    val words = query.trim()
                    when {
                        words.isNotEmpty() -> {
                            val hits = settings.values.filter { words.lowercase() in (labelOf(it, notes[it.key]) + " " + it.key).lowercase() }.sortedBy { labelOf(it, notes[it.key]) }
                            if (hits.isEmpty()) Text(T.noResults, style = Visor.type.body, color = Visor.colors.textSecondary, modifier = Modifier.padding(16.dp))
                            else Section(app, null, hits.take(60), notes, wanted, ready) { hit ->
                                if (curated) homes[hit.key] ?: (T.advanced + " › " + groupTitle(hit.group)) else null
                            }
                        }
                        shown == ADVANCED -> Advanced(app, settings, notes, wanted, ready, status?.display == true, group) { group = it }
                        shown == PINNED -> Section(app, null, pins.mapNotNull { settings[it] }, notes, wanted, ready)
                        else -> topics.firstOrNull { it.id == shown }?.sections?.map { it.title to it.keys.mapNotNull(settings::get) }
                            ?.filter { it.second.isNotEmpty() }
                            ?.forEachIndexed { i, (title, rows) -> Section(app, title, rows, notes, wanted, ready, first = i == 0) }
                    }
                }
                VerticalScrollbar(rememberScrollbarAdapter(scroll), Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(vertical = 6.dp), style = BAR)
            }
        }
    }
}

private const val PINNED = "\u0000pinned"
private const val ADVANCED = "\u0000advanced"

@Composable
private fun TopicLine(title: String, chosen: Boolean, onClick: () -> Unit) {
    val touch = remember { MutableInteractionSource() }
    val hovered by touch.collectIsHoveredAsState()
    Box(
        Modifier.fillMaxWidth().height(36.dp).clip(RoundedCornerShape(10.dp))
            .background(if (chosen) CHOSEN else if (hovered) HOVER else Color.Transparent)
            .hoverable(touch).pointerHoverIcon(PointerIcon.Hand).clickable(touch, null, onClick = onClick)
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Text(title, style = Visor.type.body, color = if (chosen) Visor.colors.textPrimary else Visor.colors.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun Section(
    app: App, title: String?, rows: List<GlassesSetting>, notes: Map<String, SettingNote>, wanted: Map<String, String>, ready: Boolean,
    first: Boolean = true, raw: Boolean = false, where: (GlassesSetting) -> String? = { null },
) {
    if (rows.isEmpty()) return
    if (title != null) SectionLabel(title, top = if (first) 0.dp else 8.dp)
    Card {
        rows.forEachIndexed { i, setting ->
            key(setting.key) {
                if (i > 0) Hairline()
                SettingRow(app, setting, notes[setting.key], wanted[setting.key], ready, raw, where(setting))
            }
        }
    }
    Gap(14.dp)
}

/**
 * Every setting the glasses have, by the firmware's groups as the phone orders them: the groups, then one group's
 * rows. Another model's groups come last and dim, as on the phone.
 */
@Composable
private fun Advanced(
    app: App, settings: Map<String, GlassesSetting>, notes: Map<String, SettingNote>, wanted: Map<String, String>, ready: Boolean,
    display: Boolean, group: String?, onGroup: (String?) -> Unit,
) {
    var onlyChanged by remember { mutableStateOf(false) }
    val byGroup = remember(settings) { settings.values.groupBy { it.group ?: OTHER } }
    // The phone's order, then whatever a newer catalogue adds.
    val order = GROUPS.filter { it in byGroup } + (byGroup.keys - GROUPS.toSet()).sorted()
    fun rows(name: String) = byGroup[name].orEmpty().sortedBy { labelOf(it, notes[it.key]) }
    // A context menu in the app's own colours.
    val menu = DefaultContextMenuRepresentation(Visor.colors.control, Visor.colors.textPrimary, Color(0xFF47474B))

    CompositionLocalProvider(LocalContextMenuRepresentation provides menu) {
        if (group != null && group in byGroup) {
            val list = rows(group)
            KeyLayer { event ->
                if (event.type == KeyEventType.KeyDown && event.key == Key.DirectionLeft && event.isAltPressed) {
                    onGroup(null)
                    true
                } else false
            }
            BackLine(T.advanced) { onGroup(null) }
            Text(groupTitle(group), style = Visor.type.title, color = Visor.colors.textPrimary, modifier = Modifier.padding(start = 16.dp, top = 10.dp))
            Text(countWords(list), style = Visor.type.label, color = Visor.colors.textSecondary, modifier = Modifier.padding(start = 16.dp, top = 4.dp, bottom = 16.dp))
            Box(Modifier.graphicsLayer { alpha = if (!display && group in DISPLAY_GROUPS) OTHER_MODEL else 1f }) {
                Column { Section(app, null, list, notes, wanted, ready, raw = true) }
            }
            return@CompositionLocalProvider
        }
        Text(T.advancedNote, style = Visor.type.body, color = Visor.colors.textSecondary, modifier = Modifier.padding(horizontal = 16.dp))
        Row(Modifier.padding(start = 16.dp, top = 14.dp, bottom = 16.dp)) { FilterChip(T.onlyChanged, onlyChanged) { onlyChanged = !onlyChanged } }
        if (onlyChanged) {
            val changed = order.map { it to rows(it).filter(::changed) }.filter { it.second.isNotEmpty() }
            if (changed.isEmpty()) Text(T.noneChanged, style = Visor.type.body, color = Visor.colors.textSecondary, modifier = Modifier.padding(horizontal = 16.dp))
            changed.forEachIndexed { i, (name, list) -> Section(app, groupTitle(name), list, notes, wanted, ready, first = i == 0, raw = true) }
        } else {
            val (own, others) = order.partition { display || it !in DISPLAY_GROUPS }
            Card {
                own.forEachIndexed { i, name ->
                    if (i > 0) Hairline()
                    GroupRow(name, byGroup[name].orEmpty()) { onGroup(name) }
                }
            }
            if (others.isNotEmpty()) {
                SectionLabel(T.otherModels)
                Card(Modifier.graphicsLayer { alpha = OTHER_MODEL }) {
                    others.forEachIndexed { i, name ->
                        if (i > 0) Hairline()
                        GroupRow(name, byGroup[name].orEmpty()) { onGroup(name) }
                    }
                }
            }
        }
    }
}

@Composable
private fun GroupRow(name: String, list: List<GlassesSetting>, onClick: () -> Unit) {
    RowFrame(groupTitle(name), sub = countWords(list), onClick = onClick) {
        Icon(Icons.Chevron, null, Modifier.size(18.dp), tint = Visor.colors.textTertiary)
    }
}

/** The way back up, where a page's title would start. */
@Composable
private fun BackLine(to: String, onClick: () -> Unit) {
    val touch = remember { MutableInteractionSource() }
    val hovered by touch.collectIsHoveredAsState()
    Row(
        Modifier.height(36.dp).clip(RoundedCornerShape(10.dp)).background(if (hovered) HOVER else Color.Transparent)
            .hoverable(touch).pointerHoverIcon(PointerIcon.Hand).clickable(touch, null, onClick = onClick).padding(start = 8.dp, end = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Back, null, Modifier.size(18.dp), tint = Visor.colors.textSecondary)
        Text(to, style = Visor.type.body, color = Visor.colors.textSecondary, modifier = Modifier.padding(start = 4.dp))
    }
}

/** A choice that is on or off, among the rows it narrows. */
@Composable
private fun FilterChip(text: String, on: Boolean, onClick: () -> Unit) {
    val touch = remember { MutableInteractionSource() }
    val hovered by touch.collectIsHoveredAsState()
    Box(
        Modifier.height(30.dp).clip(RoundedCornerShape(50))
            .background(if (on) Visor.colors.textPrimary else if (hovered) Color(0xFF3D3D41) else Visor.colors.control)
            .hoverable(touch).pointerHoverIcon(PointerIcon.Hand).clickable(touch, null, onClick = onClick).padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = Visor.type.label, color = if (on) Visor.colors.canvas else Visor.colors.textPrimary, maxLines = 1)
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

private fun countWords(list: List<GlassesSetting>): String {
    val changed = list.count(::changed)
    return listOfNotNull(settingsCount(list.size), (if (changed == 1) T.settingsChangedOne else T.settingsChanged).fill(changed).takeIf { changed > 0 }).joinToString(" · ")
}

// One, a few, many: the three a language may tell apart. Where "a few" is its own word, 21 counts as one.
private fun settingsCount(n: Int): String {
    val slavic = T.settingsFew != T.settingsMany
    return when {
        if (slavic) n % 10 == 1 && n % 100 != 11 else n == 1 -> T.settingsOne
        slavic && n % 10 in 2..4 && n % 100 !in 12..14 -> T.settingsFew
        else -> T.settingsMany
    }.fill(n)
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
 * it: with its key, a mark when it is not at its default and the way back to it, and a read-only one as plain words.
 */
@Composable
private fun SettingRow(app: App, setting: GlassesSetting, note: SettingNote?, wanted: String?, ready: Boolean, raw: Boolean = false, where: String? = null) {
    val scope = rememberCoroutineScope()
    val notice = LocalNotice.current
    val value = wanted ?: setting.value ?: setting.default
    val open = ready && setting.writable
    fun write(next: String) {
        scope.launch { if (!app.phone.set(setting.key, next)) notice.show(T.noAnswer) }
    }
    val typing = remember(setting.key) { Typing() }
    // A field says what is wrong with it where its row's second line is, so nothing moves.
    val trouble = typing.problem ?: T.notSaved.takeIf { typing.failed }
    if (raw) {
        val clipboard = LocalClipboardManager.current
        val touch = remember { MutableInteractionSource() }
        val hovered by touch.collectIsHoveredAsState()
        val moved = changed(setting)
        ContextMenuArea(items = {
            listOf(ContextMenuItem(T.copyKey) {
                clipboard.setText(AnnotatedString(setting.key))
                notice.show(T.copied)
            })
        }) {
            Box(Modifier.hoverable(touch)) {
                if (!setting.writable) {
                    // Only for reading: said in words, since a switch that never answers looks broken.
                    RowFrame(labelOf(setting, note), sub = setting.key, code = true, before = T.readOnly) {
                        Text(valueWords(setting, value), style = Visor.type.label, color = Visor.colors.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 240.dp))
                    }
                } else {
                    RowFrame(labelOf(setting, note), sub = setting.key.takeIf { trouble == null }, problem = trouble, locked = !open, code = true) {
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
        return
    }
    RowFrame(labelOf(setting, note), sub = (where ?: note?.note).takeIf { trouble == null }, problem = trouble, locked = !open) {
        Control(app, setting, note, value, wanted, open, typing, ::write)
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
    val hover = remember { MutableInteractionSource() }
    val hovered by hover.collectIsHoveredAsState()
    var focused by remember { mutableStateOf(false) }
    var bounds by remember { mutableStateOf<Rect?>(null) }
    val busy = typing.busy || waiting
    // A write that is quick shows nothing.
    var late by remember { mutableStateOf(false) }
    LaunchedEffect(busy) {
        late = false
        if (busy) {
            delay(300)
            late = true
        }
    }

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
            modifier = Modifier.width(if (number) 112.dp else 320.dp).height(36.dp).clip(shape).background(Visor.colors.raised)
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
        if (waiting) Box(Modifier.padding(end = 10.dp)) { Spinner(14.dp, Visor.colors.textSecondary) }
        val range = setting.range
        when {
            setting.options.isNotEmpty() -> Choice(setting.options.map { it.value to it.label }, value, open, write)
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
