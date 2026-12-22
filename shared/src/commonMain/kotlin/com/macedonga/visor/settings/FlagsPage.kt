package com.macedonga.visor.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.macedonga.visor.core.session.LinkState
import com.macedonga.visor.res.*
import com.macedonga.visor.res.Res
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

/** The glasses' MobileConfig as the page shows it: each param's [types] (1 is a switch), its value, and whether a way back is kept. */
data class FlagsView(
    val values: Map<String, Any> = emptyMap(),
    val types: Map<String, Int> = emptyMap(),
    val readAt: Long? = null,
    val busy: FlagsBusy? = null,
    val note: FlagsNote? = null,
    val restorable: Boolean = false,
)

/** What the Flags page asks of the phone's copy of the glasses' configuration. */
interface FlagsModel {
    val view: kotlinx.coroutines.flow.StateFlow<FlagsView>
    val notes: kotlinx.coroutines.flow.StateFlow<Map<String, FlagNote>>
    fun read()
    fun apply(changes: Map<String, Any>)
    fun restore()
}

/** Meta's server-side switches (MobileConfig) on the glasses, one by one; [time] says when they were read. */
@Composable
fun FlagsPage(model: FlagsModel, time: (Long) -> String) {
    val state by model.view.collectAsStateWithLifecycle()
    val notes by model.notes.collectAsStateWithLifecycle()
    val glasses by LocalSettingsDeck.current.glasses.collectAsStateWithLifecycle()
    val ready = glasses.link == LinkState.READY
    val idle = ready && state.busy == null
    var pending by remember { mutableStateOf(mapOf<String, Any>()) }
    var query by rememberSaveable { mutableStateOf("") }
    var details by remember { mutableStateOf<String?>(null) }
    // Whatever the glasses already hold is not a change.
    val changes = pending.filter { (k, v) -> state.values[k] != v }
    fun value(name: String) = changes[name] ?: state.values[name]
    val checked = notes.keys.filter { state.types[it] == 1 }
        .groupBy { notes.getValue(it).product }
        .entries.sortedWith(compareBy({ PRODUCT_ORDER.indexOf(it.key).let { i -> if (i < 0) PRODUCT_ORDER.size else i } }, { it.key }))
    val needle = query.trim().lowercase().replace(' ', '_')
    val found = if (needle.length >= 2) state.types.filter { (name, type) -> type == 1 && needle in name }.keys.sorted() else null

    SettingsPage(
        stringResource(Res.string.settings_flags),
        light = 0.3f,
        actions = {
            if (state.busy != null) Spinner(Modifier.padding(horizontal = 13.dp))
            else if (ready && state.types.isNotEmpty()) RoundIcon(VisorIcons.Refresh, stringResource(Res.string.advanced_read_again), { model.read() })
        },
        sheet = {
            details?.let { n ->
                VisorSheet({ details = null }) { SheetBody { SheetTitle(n, notes[n]?.let { listOfNotNull(it.does, it.change).joinToString(" ") }) } }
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
            for ((product, names) in checked) {
                item(key = "product:$product") { SectionLabel(capitalFirst(product)) }
                cardItems(names.sorted(), { "c:$it" }) { n ->
                    ToggleRow(n.substringAfter('.'), value(n) == true, { on -> pending = pending + (n to on) }, onLongClick = { details = n }, keyLine = n, dense = true)
                }
            }
            item(key = "all") {
                Column {
                    SectionLabel(stringResource(Res.string.flags_all))
                    SearchField(query, { query = it }, stringResource(Res.string.flags_search), Modifier.padding(horizontal = 16.dp).padding(bottom = 12.dp))
                    if (found != null) {
                        if (found.isEmpty()) Footnote(stringResource(Res.string.nothing_found))
                        Rows(found.take(SHOWN)) { n ->
                            ToggleRow(n.substringAfter('.'), value(n) == true, { on -> pending = pending + (n to on) }, onLongClick = { details = n }, keyLine = n, dense = true)
                        }
                        if (found.size > SHOWN) Footnote(pluralStringResource(Res.plurals.flags_more, found.size - SHOWN, found.size - SHOWN))
                    }
                }
            }
            if (changes.isNotEmpty()) {
                item(key = "changes") {
                    Column {
                        SectionLabel(stringResource(Res.string.flags_to_send))
                        Rows(changes.keys.toList()) { k ->
                            ValueRow(k, stringResource(if (changes[k] == true) Res.string.sum_on else Res.string.sum_off), onClick = null, dense = true)
                        }
                        Row(Modifier.padding(horizontal = SIDE).padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            ActionPill(stringResource(Res.string.flags_send), { model.apply(changes) }, enabled = idle)
                            ActionPill(stringResource(Res.string.flags_discard), { pending = emptyMap() }, quiet = true)
                        }
                    }
                }
            }
            if (state.restorable) {
                item(key = "baseline") {
                    Row(Modifier.padding(horizontal = SIDE).padding(top = 28.dp)) {
                        ActionPill(stringResource(Res.string.flags_restore), { pending = emptyMap(); model.restore() }, quiet = true, enabled = idle)
                    }
                }
            }
        }
    }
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

// Which glasses a param is for, as its namespace says; the firmware is one image for all of them.
private val PRODUCT_ORDER = listOf("glasses", "Ray-Ban Meta", "Oakley", "Ray-Ban Display", "neural band", "Meta AI app", "iPhone app")
