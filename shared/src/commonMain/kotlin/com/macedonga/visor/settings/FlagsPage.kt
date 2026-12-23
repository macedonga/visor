package com.macedonga.visor.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.macedonga.visor.core.session.LinkState
import com.macedonga.visor.res.*
import com.macedonga.visor.res.Res
import com.macedonga.visor.core.design.Visor
import com.macedonga.visor.ui.VisorIcons
import com.macedonga.visor.ui.capitalFirst
import com.macedonga.visor.ui.pluralStringResource
import com.macedonga.visor.ui.stringResource

enum class FlagsBusy { READING, READING_FULL, SENDING }

/** How the last read or write ended; [why] is a write's failure. */
data class FlagsNote(val kind: Kind, val why: String = "") {
    enum class Kind { NOT_READ, SENT, RESENT, NOT_SENT }
}

/** What a checked param does, from Visor's own notes. */
class FlagNote(val product: String, val does: String, val change: String?)

/**
 * The glasses' MobileConfig as the page shows it: each param's [types] (1 a switch, 2 a whole number, 3 text, 4 a
 * decimal) and value, where a param with no value runs on the firmware's own. [original] holds the values from before
 * Visor's first write, null while Visor has written none.
 */
data class FlagsView(
    val values: Map<String, Any> = emptyMap(),
    val types: Map<String, Int> = emptyMap(),
    val readAt: Long? = null,
    val busy: FlagsBusy? = null,
    val note: FlagsNote? = null,
    val original: Map<String, Any>? = null,
)

/** What the Flags page asks of the phone's copy of the glasses' configuration. */
interface FlagsModel {
    val view: kotlinx.coroutines.flow.StateFlow<FlagsView>
    val notes: kotlinx.coroutines.flow.StateFlow<Map<String, FlagNote>>
    fun read()

    /** Send [changes]; the params in [unset] go back to the firmware's own values. */
    fun apply(changes: Map<String, Any>, unset: Set<String> = emptySet())
}

/** The glasses' values against what is staged ([pending], where null takes a param out) and what was there before Visor. */
private class Staged(val state: FlagsView, pending: Map<String, Any?>) {
    // Whatever the glasses already hold is not a change.
    val changes = pending.filter { (k, v) -> if (v == null) k in state.values else !sameFlag(state.values[k], v) }
    fun now(n: String) = state.values[n]
    fun shown(n: String) = if (n in changes) changes[n] else state.values[n]
    fun original(n: String) = (state.original ?: state.values)[n]
    fun changed(n: String) = !sameFlag(shown(n), original(n))

    /** The params the glasses hold differently from before Visor's first write. */
    val sent: List<String> = state.original?.let { o -> (o.keys + state.values.keys).filter { !sameFlag(state.values[it], o[it]) }.sorted() }.orEmpty()
}

/** Meta's server-side switches and values (MobileConfig) on the glasses, one by one; [time] says when they were read. */
@Composable
fun FlagsPage(model: FlagsModel, time: (Long) -> String) {
    val state by model.view.collectAsStateWithLifecycle()
    val notes by model.notes.collectAsStateWithLifecycle()
    val glasses by LocalSettingsDeck.current.glasses.collectAsStateWithLifecycle()
    val ready = glasses.link == LinkState.READY
    val idle = ready && state.busy == null
    var pending by remember { mutableStateOf(mapOf<String, Any?>()) }
    var query by rememberSaveable { mutableStateOf("") }
    var editing by remember { mutableStateOf<String?>(null) }
    val staged = Staged(state, pending)
    val stage: (String, Any?) -> Unit = { n, v -> pending = pending + (n to v) }
    val checked = notes.keys.filter { it in state.types }
        .groupBy { notes.getValue(it).product }
        .entries.sortedWith(compareBy({ PRODUCT_ORDER.indexOf(it.key).let { i -> if (i < 0) PRODUCT_ORDER.size else i } }, { it.key }))
    val needle = query.trim().lowercase().replace(' ', '_')
    // Names whose own part starts with the words come first.
    val found = if (needle.length >= 2) {
        state.types.keys.filter { needle in it.lowercase() }.sortedWith(compareBy({ !it.substringAfter('.').lowercase().startsWith(needle) }, { it }))
    } else null

    @Composable
    fun row(n: String) = FlagRow(n, staged, FlagKind.of(state.types[n]), { stage(n, it) }, { editing = n })

    SettingsPage(
        stringResource(Res.string.settings_flags),
        light = 0.3f,
        actions = {
            if (state.busy != null) Spinner(Modifier.padding(horizontal = 13.dp))
            else if (ready && state.types.isNotEmpty()) RoundIcon(VisorIcons.Refresh, stringResource(Res.string.advanced_read_again), { model.read() })
        },
        sheet = {
            editing?.let { n ->
                FlagKind.of(state.types[n])?.let { kind ->
                    key(n) { FlagSheet(n, kind, staged, notes[n], { stage(n, it) }, { editing = null }) }
                }
            }
        },
    ) {
        item(key = "state") {
            Column {
                state.readAt?.let { at -> Rows({ ValueRow(stringResource(Res.string.flags_last_read), time(at), onClick = null, dense = true) }) }
                state.busy?.let { Footnote(busyText(it)) }
                state.note?.let { Footnote(noteText(it)) }
                if (!ready) Footnote(stringResource(Res.string.settings_connect_to_change))
            }
        }
        if (state.types.isEmpty()) {
            item(key = "read") {
                Row(Modifier.padding(horizontal = SIDE).padding(top = 14.dp)) {
                    ActionPill(stringResource(Res.string.flags_read), { model.read() }, enabled = idle)
                }
            }
        } else {
            item(key = "search") {
                SearchField(query, { query = it }, stringResource(Res.string.flags_search), Modifier.padding(horizontal = 16.dp).padding(top = 14.dp))
            }
            if (found != null) {
                item(key = "found") {
                    Column(Modifier.padding(top = 12.dp)) {
                        if (found.isEmpty()) Footnote(stringResource(Res.string.nothing_found))
                        Rows(found.take(SHOWN)) { row(it) }
                        if (found.size > SHOWN) Footnote(pluralStringResource(Res.plurals.flags_more, found.size - SHOWN, found.size - SHOWN))
                    }
                }
            } else {
                for ((product, names) in checked) {
                    item(key = "product:$product") { SectionLabel(capitalFirst(product)) }
                    cardItems(names.sorted(), { "c:$it" }) { row(it) }
                }
            }
            if (staged.changes.isNotEmpty()) {
                item(key = "changes") {
                    Column {
                        SectionLabel(stringResource(Res.string.flags_to_send))
                        Rows(staged.changes.keys.sorted()) { n ->
                            ValueRow(
                                n.substringAfter('.'), stringResource(Res.string.flags_change, flagWords(staged.now(n)), flagWords(staged.changes[n])),
                                onClick = { editing = n }, keyLine = n, dense = true,
                            )
                        }
                        Row(Modifier.padding(horizontal = SIDE).padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            ActionPill(stringResource(Res.string.flags_send), {
                                model.apply(staged.changes.mapNotNull { (k, v) -> v?.let { k to it } }.toMap(), staged.changes.filterValues { it == null }.keys)
                            }, enabled = idle)
                            ActionPill(stringResource(Res.string.flags_discard), { pending = emptyMap() }, quiet = true)
                        }
                    }
                }
            }
            if (staged.sent.isNotEmpty()) {
                item(key = "sent") {
                    Column {
                        SectionLabel(stringResource(Res.string.flags_changed))
                        Rows(staged.sent) { n ->
                            ValueRow(
                                n.substringAfter('.'), stringResource(Res.string.flags_change, flagWords(staged.original(n)), flagWords(staged.now(n))),
                                onClick = { editing = n }, keyLine = n, dense = true,
                            )
                        }
                        Row(Modifier.padding(horizontal = SIDE).padding(top = 14.dp)) {
                            // Staged like any other change, to be looked at before it goes.
                            ActionPill(stringResource(Res.string.flags_restore), { pending = staged.sent.associateWith { staged.original(it) } }, quiet = true)
                        }
                    }
                }
            }
        }
    }
}

/** A param in a list: a switch flips in place, any other value opens its sheet. */
@Composable
private fun FlagRow(n: String, staged: Staged, kind: FlagKind?, onStage: (Any?) -> Unit, onOpen: () -> Unit) {
    val title = n.substringAfter('.')
    val value = staged.shown(n)
    val open = onOpen.takeIf { kind != null }
    if (kind == FlagKind.SWITCH && value is Boolean) {
        ToggleRow(title, value, { onStage(it) }, onLongClick = open, changed = staged.changed(n), keyLine = n, dense = true)
    } else {
        ValueRow(title, flagWords(value), onClick = open, changed = staged.changed(n), keyLine = n, dense = true)
    }
}

/** One param's value to type or pick, what the glasses hold against what was there before Visor, and the way back to it. */
@Composable
private fun FlagSheet(n: String, kind: FlagKind, staged: Staged, note: FlagNote?, onStage: (Any?) -> Unit, onDismiss: () -> Unit) {
    val shown = staged.shown(n)
    val now = staged.now(n)
    val original = staged.original(n)
    var draft by remember { mutableStateOf(if (shown == null || kind == FlagKind.SWITCH) "" else flagText(shown)) }
    var on by remember { mutableStateOf(shown as? Boolean) }
    // Long text, such as a list of origins, wraps.
    val long = remember { kind == FlagKind.TEXT && draft.length > 40 }
    val value: Any? = if (kind == FlagKind.SWITCH) on else flagValue(kind, draft)
    val problem = when {
        value != null || draft.isBlank() || kind == FlagKind.SWITCH -> null
        kind == FlagKind.WHOLE && WHOLE.matches(draft.trim()) -> stringResource(Res.string.flags_out_of_range)
        kind == FlagKind.WHOLE -> stringResource(Res.string.flags_not_whole)
        else -> stringResource(Res.string.flags_not_number)
    }
    val back = !sameFlag(shown, original)
    VisorSheet(onDismiss) {
        SheetBody {
            SheetTitle(n, note?.let { listOfNotNull(it.does, it.change).joinToString(" ") })
            if (back || !sameFlag(now, original)) {
                Row(Modifier.fillMaxWidth().padding(horizontal = SIDE).padding(bottom = 18.dp), horizontalArrangement = Arrangement.spacedBy(28.dp)) {
                    Reading(stringResource(Res.string.settings_now), flagWords(now))
                    Reading(stringResource(Res.string.flags_original), flagWords(original))
                }
            }
            if (kind == FlagKind.SWITCH) {
                Row(Modifier.padding(horizontal = SIDE)) {
                    Pills(listOf(true to stringResource(Res.string.sum_on), false to stringResource(Res.string.sum_off)), on) { on = it }
                }
            } else {
                SheetField(
                    draft, { draft = if (kind == FlagKind.DECIMAL) it.replace(',', '.') else it },
                    singleLine = !long, options = flagKeyboard(kind), focus = true, label = n,
                )
                if (problem != null) {
                    Text(
                        problem, style = Visor.type.label, color = Visor.colors.signal,
                        modifier = Modifier.padding(horizontal = SIDE).padding(top = 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
            }
        }
        SheetAnswers(
            stringResource(Res.string.flags_set), { onStage(value); onDismiss() },
            stringResource(
                when {
                    !back -> Res.string.cancel
                    original == null -> Res.string.settings_restore
                    else -> Res.string.flags_restore_original
                },
            ),
            { if (back) onStage(original); onDismiss() },
            enabled = value != null && !sameFlag(value, shown),
        )
    }
}

/** A value as a row shows it: text in quotes and cut short, a decimal always with its point, nothing as Default. */
@Composable
private fun flagWords(value: Any?): String = when (value) {
    null -> stringResource(Res.string.settings_default)
    true -> stringResource(Res.string.sum_on)
    false -> stringResource(Res.string.sum_off)
    is String -> "\"" + (if (value.length > CUT) value.take(CUT) + "…" else value) + "\""
    else -> flagText(value)
}

@Composable
private fun busyText(b: FlagsBusy) = stringResource(
    when (b) {
        FlagsBusy.READING -> Res.string.flags_busy_reading
        FlagsBusy.READING_FULL -> Res.string.flags_busy_reading_full
        FlagsBusy.SENDING -> Res.string.features_sending
    },
)

@Composable
private fun noteText(n: FlagsNote) = when (n.kind) {
    FlagsNote.Kind.NOT_READ -> stringResource(Res.string.flags_note_not_read)
    FlagsNote.Kind.SENT -> stringResource(Res.string.flags_note_sent)
    FlagsNote.Kind.RESENT -> stringResource(Res.string.flags_note_resent)
    FlagsNote.Kind.NOT_SENT -> stringResource(Res.string.flags_note_not_sent, n.why)
}

private const val SHOWN = 60
private const val CUT = 24
private val WHOLE = Regex("[+-]?\\d+")

// Which glasses a param is for, as its namespace says; the firmware is one image for all of them.
private val PRODUCT_ORDER = listOf("glasses", "Ray-Ban Meta", "Oakley", "Ray-Ban Display", "neural band", "Meta AI app", "iPhone app")
