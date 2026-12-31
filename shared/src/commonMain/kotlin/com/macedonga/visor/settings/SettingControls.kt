package com.macedonga.visor.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.macedonga.visor.res.*
import com.macedonga.visor.res.Res
import com.macedonga.visor.ui.stringResource
import com.macedonga.visor.core.design.Visor
import com.macedonga.visor.core.settings.Control
import com.macedonga.visor.core.settings.DisplayWords
import com.macedonga.visor.core.settings.SettingsBook
import com.macedonga.visor.core.settings.Kind
import com.macedonga.visor.core.settings.SettingInfo
import com.macedonga.visor.core.settings.SettingSpec
import com.macedonga.visor.core.settings.SettingsState
import com.macedonga.visor.core.settings.asBool
import com.macedonga.visor.core.settings.display
import com.macedonga.visor.core.settings.isProtected
import com.macedonga.visor.core.settings.number
import com.macedonga.visor.core.settings.offeredOn
import com.macedonga.visor.core.settings.same
import com.macedonga.visor.core.settings.unitSuffix
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlinx.coroutines.delay

/** Every key Visor knows of: the tables, the mapping, and whatever the glasses hold beyond them. */
fun allKeys(settings: SettingsBook, state: SettingsState): Set<String> =
    settings.catalogue.keys + settings.specs.keys + state.stored.keys

/** The mapping for [key], or a read-only stand-in for a key the glasses hold that nothing maps. */
fun specOf(settings: SettingsBook, key: String): SettingSpec = settings.specs[key] ?: SettingSpec(
    key = key,
    label = key.replace('_', ' ').replaceFirstChar { it.uppercase() },
    note = null,
    group = OTHER,
    control = Control.ReadOnly,
    invert = false,
    confidence = "low",
)

const val OTHER = "Other"

/** The value in force: being written, else stored, else the firmware default once read (or once there is no store). */
fun SettingsState.valueOf(key: String, info: SettingInfo?): String? =
    pending[key] ?: stored[key] ?: info?.default?.takeIf { readAt != null || unserved }

/**
 * [valueOf] for a row. Some settings have no default in the firmware and are not on the glasses until first set
 * (#256, #282): once read, those that can be written are off or empty, not unread.
 */
fun SettingsState.valueOf(spec: SettingSpec, info: SettingInfo?): String? = valueOf(spec.key, info) ?: when {
    readAt == null && !unserved -> null
    info?.writable != true || spec.control is Control.ReadOnly -> null
    info.kind == Kind.BOOL -> "false"
    else -> ""
}

/** A unitless range as a share of its span. */
fun Control.Range.percent(x: Double): String = "${((x - min) / (max - min) * 100).roundToInt()}%"

/** A range with no unit reads as a share of its span. */
val Control.Range.share: Boolean get() = unit.isEmpty() && min >= 0 && max > min

/** Set on the glasses to something other than the default. */
fun SettingsState.changed(key: String, info: SettingInfo?): Boolean {
    val have = stored[key] ?: return false
    val default = info?.default ?: return have.isNotEmpty()
    return !same(info.kind, have, default)
}

/** A page opened with the glasses ready reads what moved since the last read, all of it the first time. */
@Composable
fun ReadSettingsWhenReady(settings: SettingsBook, ready: Boolean) {
    LaunchedEffect(Unit) {
        if (ready) settings.read(full = settings.state.value.readAt == null)
    }
}

/** A switch as the wire takes it: ints as 1 and 0. */
fun boolWire(info: SettingInfo?, on: Boolean) = if (info?.kind == Kind.INT) (if (on) "1" else "0") else on.toString()

/** The options a row offers; the ones the Meta app keeps for other glasses show only in Advanced. */
fun Control.Choice.shown(current: String, product: Int?, engineering: Boolean = false) =
    options.filter { engineering || it.value == current || (!it.hidden && it.offeredOn(product)) }

@Composable
fun displayWords() = DisplayWords(stringResource(Res.string.sum_on), stringResource(Res.string.sum_off), stringResource(Res.string.settings_not_set))

/** A value in the phone's language. */
@Composable
fun SettingSpec.words(value: String): String {
    val c = control
    val words = displayWords()
    return when {
        value.isBlank() && c != Control.Toggle && (c !is Control.Choice || c.options.none { it.value == value.trim() }) -> words.notSet
        c is Control.Range && c.share -> value.trim().toDoubleOrNull()?.let { c.percent(it) } ?: display(value, words)
        else -> display(value, words)
    }
}

/** One glasses setting as its mapping calls for; an engineering page adds the key and the stored value. */
@Composable
fun GlassesRow(key: String, overline: String? = null) {
    val host = LocalHost.current
    val engineering = host.engineering
    val settings = host.settings
    val state = host.state
    val info = settings.catalogue[key]
    val spec = specOf(settings, key)
    val writable = info?.writable == true && spec.control !is Control.ReadOnly
    val value = state.valueOf(spec, info)
    val locked = writable && !host.ready
    val changed = state.changed(key, info)
    // Sent and not yet seen back: a ring turns, and after a while a line says the glasses have not answered.
    val busy = key in state.pending
    var slow by remember(key) { mutableStateOf(false) }
    LaunchedEffect(busy) {
        slow = false
        if (busy) {
            delay(SLOW_MS)
            slow = true
        }
    }
    val problem = when {
        key in state.kept -> stringResource(Res.string.settings_kept)
        busy && slow -> stringResource(Res.string.settings_no_answer)
        else -> null
    }
    val keyLine = if (engineering) "$key = " + (state.stored[key]?.let { "\"$it\"" } ?: stringResource(Res.string.settings_raw_default, info?.default ?: "?")) else null
    val dense = engineering
    val long = { host.openDetails(glassesPin(key)) }
    val refused = stringResource(Res.string.settings_not_sent)
    val write: (String) -> Unit = { if (!settings.write(key, it)) host.notice.show(refused) }
    var sheet by remember(key) { mutableStateOf(false) }

    // A phone language speaks with the phone's voice, so its speed is set in Android's text-to-speech settings.
    val elsewhere = host.deck.elsewhere(key)
    if (elsewhere != null) {
        ValueRow(
            spec.label, stringResource(Res.string.settings_in_phone_settings),
            onClick = elsewhere.open,
            onLongClick = long, changed = changed, overline = overline, keyLine = keyLine, problem = problem, dense = dense, busy = busy,
        )
        return
    }

    if (!writable || value == null) {
        ValueRow(
            spec.label, if (value == null) stringResource(Res.string.settings_not_read) else spec.words(value), onClick = null, onLongClick = long,
            locked = locked, changed = changed, overline = overline, keyLine = keyLine, problem = problem, dense = dense, busy = busy,
            dim = !host.ready,
        )
        return
    }
    when (val c = spec.control) {
        Control.Toggle -> ToggleRow(
            spec.label, on = asBool(value) != spec.invert,
            onChange = { on -> write(boolWire(info, on != spec.invert)) },
            onLongClick = long, locked = locked, changed = changed, overline = overline, keyLine = keyLine, problem = problem, dense = dense, busy = busy,
        )

        is Control.Choice -> {
            val own = host.deck.ownOption?.takeIf { it.key == key }
            val ownOn = host.deck.ownChosen(key, value) != null
            val current = if (own != null && ownOn) own.id else value.trim()
            val shown = c.shown(value.trim(), host.product, engineering)
            if (own == null && shown.size <= 4 && shown.all { it.label.length <= 16 && it.detail == null } && shown.any { it.value == current }) {
                PillsRow(
                    spec.label, shown.map { it.value to it.label }, current, onPick = write,
                    onLongClick = long, locked = locked, changed = changed, overline = overline, keyLine = keyLine, problem = problem, dense = dense, busy = busy,
                )
            } else {
                ValueRow(spec.label, host.deck.words(key, value), onClick = { sheet = true }, onLongClick = long, locked = locked, changed = changed, overline = overline, keyLine = keyLine, problem = problem, dense = dense, busy = busy)
                if (own != null && ownOn && !engineering) own.more()
                if (sheet) {
                    ChoiceSheet(
                        spec.label,
                        shown.map { Triple(it.value, it.label, it.detail) } + listOfNotNull(own?.let { Triple(it.id, it.label(), it.detail()) }),
                        current,
                        onPick = { picked ->
                            own?.choose?.invoke(picked == own.id)
                            write(if (picked == own?.id) own.carrier else picked)
                        },
                        onDismiss = { sheet = false }, sub = spec.note.takeIf { engineering },
                    )
                }
            }
        }

        is Control.Range -> {
            val now = value.trim().toDoubleOrNull() ?: c.min
            val notches = ((c.max - c.min) / c.step).roundToLong()
            fun snap(x: Double): Double = (c.min + ((x - c.min) / c.step).roundToLong() * c.step).coerceIn(c.min, c.max)
            SliderRow(
                spec.label, now.toFloat(), c.min.toFloat()..c.max.toFloat(), if (notches in 2..100) (notches - 1).toInt() else 0,
                words = {
                    val s = snap(it.toDouble())
                    if (!engineering && c.share) c.percent(s) else number(s) + unitSuffix(c.unit)
                },
                onDone = { x ->
                    val s = snap(x.toDouble())
                    settings.write(key, if (info?.kind == Kind.INT) s.roundToLong().toString() else number(s)).also { if (!it) host.notice.show(refused) }
                },
                onLongClick = long, locked = locked, changed = changed, overline = overline, keyLine = keyLine, problem = problem, dense = dense, busy = busy,
            )
        }

        is Control.Number -> {
            ValueRow(spec.label, spec.words(value), onClick = { sheet = true }, onLongClick = long, locked = locked, changed = changed, overline = overline, keyLine = keyLine, problem = problem, dense = dense, busy = busy)
            if (sheet) {
                val integer = info?.kind == Kind.INT
                TextSheet(
                    spec.label, value.trim(), onSave = write, onDismiss = { sheet = false }, sub = spec.note.takeIf { engineering },
                    keyboard = if (integer) KeyboardType.Number else KeyboardType.Decimal,
                    filter = { t -> t.filter { it.isDigit() || it == '-' || (!integer && it == '.') } },
                    valid = { t ->
                        val x = if (integer) t.toLongOrNull()?.toDouble() else t.toDoubleOrNull()
                        x != null && c.min.let { it == null || x >= it } && c.max.let { it == null || x <= it }
                    },
                )
            }
        }

        is Control.Text -> {
            ValueRow(spec.label, value.ifEmpty { stringResource(Res.string.settings_not_set) }, onClick = { sheet = true }, onLongClick = long, locked = locked, changed = changed, overline = overline, keyLine = keyLine, problem = problem, dense = dense, busy = busy)
            if (sheet) {
                TextSheet(
                    spec.label, value, onSave = { write(it.trim()) }, onDismiss = { sheet = false }, sub = spec.note.takeIf { engineering },
                    singleLine = c.what != "prompt",
                    secret = c.what == "password",
                    keyboard = when (c.what) {
                        "phone number" -> KeyboardType.Phone
                        "password" -> KeyboardType.Password
                        "uri" -> KeyboardType.Uri
                        "build number" -> KeyboardType.Number
                        else -> KeyboardType.Text
                    },
                    filter = { it.take(c.max) },
                    valid = { t -> c.what != "phone number" || t.all { it.isDigit() || it in "+ " } },
                )
            }
        }

        Control.Locale, is Control.App -> {
            val current = value.trim()
            val options = host.deck.phoneOptions(c)
            val shown = options.firstOrNull { it.value == current }?.label?.takeIf { c is Control.App } ?: spec.words(value)
            ValueRow(spec.label, shown, onClick = { sheet = true }, onLongClick = long, locked = locked, changed = changed, overline = overline, keyLine = keyLine, problem = problem, dense = dense, busy = busy)
            if (sheet) {
                ChoiceSheet(
                    spec.label, options.map { Triple(it.value, it.label, it.value.takeIf { v -> v.isNotEmpty() && v != it.label }) }, current,
                    onPick = { if (it != current) write(it) }, onDismiss = { sheet = false },
                )
            }
        }

        // The rarer encodings keep their own editors.
        else -> RowFrame(
            spec.label, onClick = null, onLongClick = long, locked = locked, changed = changed, overline = overline,
            keyLine = keyLine, problem = problem, dense = dense, busy = busy,
            below = { host.deck.editor(spec, value, !locked, write) },
        )
    }
}

private const val SLOW_MS = 8_000L

/** Everything about one setting, from a long press: what it does, its default, the pin, the way back. */
@Composable
fun SettingDetails(id: String, onDismiss: () -> Unit) {
    val host = LocalHost.current
    val pins = host.deck.pins
    val key = when (val pin = pinOf(id)) {
        is GlassesPin -> pin.key
        // A feature or one of Visor's own switches: the app that has them says what they are.
        else -> return host.deck.otherDetails(id, onDismiss)
    }
    val settings = host.settings
    val state = host.state
    val info = settings.catalogue[key]
    val spec = specOf(settings, key)
    val value = state.valueOf(spec, info)
    val default = info?.default
    val restriction = host.deck.elsewhere(key)?.why
    val canRestore = restriction == null && host.ready && info?.writable == true && spec.control !is Control.ReadOnly && state.changed(key, info)
    val refused = stringResource(Res.string.settings_not_sent)
    VisorSheet(onDismiss) {
        SheetBody {
            SheetTitle(spec.label, restriction ?: spec.note.takeIf { host.engineering })
            Row(Modifier.fillMaxWidth().padding(horizontal = SIDE).padding(bottom = 18.dp), horizontalArrangement = Arrangement.spacedBy(28.dp)) {
                Reading(stringResource(Res.string.settings_now), value?.let { host.deck.words(key, it) } ?: stringResource(Res.string.settings_not_read))
                Reading(stringResource(Res.string.settings_default), default?.let { spec.words(it) } ?: stringResource(Res.string.settings_unknown))
            }
            Row(Modifier.padding(horizontal = SIDE), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (canRestore && default != null) {
                    ActionPill(stringResource(Res.string.settings_restore), {
                        if (!settings.write(key, default)) host.notice.show(refused)
                        onDismiss()
                    })
                }
                if (pins != null) ActionPill(stringResource(if (pins.has(id)) Res.string.settings_unpin else Res.string.settings_pin), { pins.toggle(id); onDismiss() }, quiet = true)
            }
            Column(Modifier.padding(horizontal = SIDE).padding(top = 22.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (host.engineering) {
                    KeyLine(key)
                    val how = when {
                        info == null -> stringResource(Res.string.settings_how_nothing)
                        else -> info.field?.takeIf { !info.viaDrive }?.let { stringResource(Res.string.settings_how_field, it) }
                            ?: stringResource(Res.string.settings_how_drive, info.driveNamespace)
                    }
                    Text(how, style = Visor.type.label, color = Visor.colors.textSecondary)
                    Text(stringResource(Res.string.settings_mapping, spec.confidence), style = Visor.type.label, color = Visor.colors.textSecondary)
                }
                when {
                    info == null -> Unit
                    isProtected(key) -> Text(stringResource(Res.string.settings_never_written), style = Visor.type.label, color = Visor.colors.textSecondary)
                    !info.writable -> Text(stringResource(Res.string.settings_no_way_to_write), style = Visor.type.label, color = Visor.colors.textSecondary)
                }
            }
        }
    }
}

@Composable
internal fun Reading(label: String, value: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, style = Visor.type.label, color = Visor.colors.textSecondary)
        Text(value, style = Visor.type.body, color = Visor.colors.textPrimary)
    }
}
