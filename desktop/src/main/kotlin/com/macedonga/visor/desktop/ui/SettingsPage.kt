package com.macedonga.visor.desktop.ui

import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.macedonga.visor.core.design.Visor
import com.macedonga.visor.core.link.LinkState
import com.macedonga.visor.core.link.SettingNote
import com.macedonga.visor.core.link.SettingsSection
import com.macedonga.visor.core.link.SettingsTopic
import com.macedonga.visor.desktop.App
import com.macedonga.visor.desktop.T
import com.macedonga.visor.kit.protocol.GlassesSetting
import com.macedonga.visor.kit.protocol.Link
import com.macedonga.visor.kit.protocol.SettingKind
import kotlinx.coroutines.launch
import kotlin.math.roundToLong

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

    // A phone that does not send its layout still has the settings: they fall into the groups the catalogue gives them.
    val topics = remember(layout, settings) {
        layout?.topics?.takeIf { it.isNotEmpty() }
            ?: settings.values.groupBy { it.group ?: "" }.toSortedMap().map { (group, list) ->
                SettingsTopic(group, group.ifEmpty { T.settings }, listOf(SettingsSection(keys = list.map { it.key })))
            }
    }
    val pins = layout?.pins.orEmpty().filter { it in settings }
    val notes = layout?.notes.orEmpty()
    val shown = chosen?.takeIf { id -> id == PINNED && pins.isNotEmpty() || topics.any { it.id == id } } ?: if (pins.isNotEmpty()) PINNED else topics.firstOrNull()?.id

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
                }
            }
            Box(Modifier.weight(1f).fillMaxHeight().padding(start = 40.dp)) {
                val scroll = rememberScrollState()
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
                            else Section(app, null, hits.take(60), notes, wanted, ready)
                        }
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
private fun Section(app: App, title: String?, rows: List<GlassesSetting>, notes: Map<String, SettingNote>, wanted: Map<String, String>, ready: Boolean, first: Boolean = true) {
    if (rows.isEmpty()) return
    if (title != null) SectionLabel(title, top = if (first) 0.dp else 8.dp)
    Card {
        rows.forEachIndexed { i, setting ->
            key(setting.key) {
                if (i > 0) Hairline()
                SettingRow(app, setting, notes[setting.key], wanted[setting.key], ready)
            }
        }
    }
    Gap(14.dp)
}

/** One setting: a switch, a choice, a slider, or its value when it is only for reading. */
@Composable
private fun SettingRow(app: App, setting: GlassesSetting, note: SettingNote?, wanted: String?, ready: Boolean) {
    val scope = rememberCoroutineScope()
    val notice = LocalNotice.current
    val value = wanted ?: setting.value ?: setting.default
    val open = ready && setting.writable
    fun write(next: String) {
        scope.launch { if (!app.phone.set(setting.key, next)) notice.show(T.noAnswer) }
    }
    RowFrame(labelOf(setting, note), sub = note?.note, locked = !open) {
        if (wanted != null || setting.pending) Box(Modifier.padding(end = 10.dp)) { Spinner(14.dp, Visor.colors.textSecondary) }
        val range = setting.range
        when {
            setting.options.isNotEmpty() -> Choice(setting.options.map { it.value to it.label }, value, open, ::write)
            setting.kind == SettingKind.BOOL -> {
                val invert = note?.invert == true
                val on = (value == "true") != invert
                Toggle(on, if (open) { now -> write((now != invert).toString()) } else null, locked = !open)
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
