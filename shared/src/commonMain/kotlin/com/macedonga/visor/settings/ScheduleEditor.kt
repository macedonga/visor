package com.macedonga.visor.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.macedonga.visor.ui.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.macedonga.visor.res.*
import com.macedonga.visor.res.Res
import com.macedonga.visor.core.design.Visor
import com.macedonga.visor.core.settings.Control
import com.macedonga.visor.core.settings.SettingsBook
import com.macedonga.visor.core.settings.Kind
import com.macedonga.visor.core.settings.SettingSpec
import com.macedonga.visor.ui.uses24Hours
import com.macedonga.visor.ui.weekdayNames
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import com.macedonga.visor.ui.VisorIcons
import com.macedonga.visor.ui.asHeading

/** A number packing several values: a switch per flag, choices for the wider fields. */
@Composable
fun BitsControl(spec: SettingSpec, c: Control.Bits, value: String?, enabled: Boolean, write: (String) -> Unit) {
    val now = value?.trim()?.toLongOrNull() ?: 0L
    var open by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Spacer(Modifier.weight(1f))
        ActionPill(stringResource(if (enabled) Res.string.adv_edit else Res.string.adv_view), { open = true }, quiet = true)
    }
    if (!open) return
    var bits by remember(now) { mutableLongStateOf(now) }
    FullDialog(spec.label, enabled, canSave = bits != now, onDismiss = { open = false }, onSave = {
        open = false
        write(bits.toString())
    }) {
        for (f in c.fields) {
            val mask = ((1L shl f.width) - 1) shl f.shift
            val field = (bits and mask) ushr f.shift
            val options = f.options.map { it.value.toLong() to it.label }
            if (f.width == 1) {
                SwitchLine(f.label, field != 0L, enabled) { bits = if (it) bits or mask else bits and mask.inv() }
            } else if (enabled) {
                Text(f.label, style = Visor.type.body, color = Visor.colors.textPrimary)
                Pills(options, field, on = Visor.colors.control) { v -> bits = (bits and mask.inv()) or (v shl f.shift) }
            } else {
                ShownValue(f.label, options.firstOrNull { it.first == field }?.second ?: stringResource(Res.string.adv_value_n, field.toString()))
            }
        }
        EditorNote(stringResource(Res.string.adv_stored_as, bits))
    }
}

/** The days as the calendar names them, Monday first. */
private val DAYS = listOf("mon", "tue", "wed", "thu", "fri", "sat", "sun")

private data class ProfileSetting(val name: String, val type: String, val arg: Long)
private data class Profile(val name: String, val settings: List<ProfileSetting>)

/** [profile] is an index into the calendar's profiles, -1 for none. */
private data class Window(val day: String, val start: String, val end: String, val profile: Int)

/** [default] is an index into [profiles], -1 for none; the JSON names them. */
private data class Calendar(val version: Long, val default: Int, val profiles: List<Profile>, val schedule: List<Window>)

private fun JsonObject.text(name: String, or: String = ""): String = (get(name) as? JsonPrimitive)?.content ?: or

private fun JsonObject.objects(name: String): List<JsonObject> = (get(name) as? JsonArray).orEmpty().filterIsInstance<JsonObject>()

private fun parseCalendar(text: String?): Calendar? {
    if (text.isNullOrBlank()) return Calendar(1, -1, emptyList(), emptyList())
    return try {
        val o = Json.parseToJsonElement(text) as JsonObject
        val profiles = o["profiles"] as? JsonObject ?: JsonObject(emptyMap())
        val names = profiles.keys.toList()
        Calendar(
            version = (o["version"] as? JsonPrimitive)?.longOrNull ?: 1,
            default = names.indexOf(o.text("default")),
            profiles = names.map { name ->
                Profile(name, (profiles.getValue(name) as JsonObject).objects("settings").map {
                    val type = it.text("type", "bool")
                    val arg = it["arg"] as? JsonPrimitive
                    ProfileSetting((it.getValue("name") as JsonPrimitive).content, type, if (type == "bool") (if (arg?.booleanOrNull == true) 1 else 0) else arg?.longOrNull ?: 0)
                })
            },
            schedule = o.objects("schedule").map {
                Window(it.text("day", "mon"), it.text("start", "09:00"), it.text("end", "17:00"), names.indexOf(it.text("profile")))
            },
        )
    } catch (_: Exception) {
        null
    }
}

private fun Calendar.nameOf(i: Int): String = profiles.getOrNull(i)?.name?.trim().orEmpty()

private fun Calendar.toJson(): String = buildJsonObject {
    put("version", version)
    put("default", nameOf(default))
    putJsonObject("profiles") {
        for (p in profiles) {
            putJsonObject(p.name.trim()) {
                putJsonArray("settings") {
                    for (s in p.settings) add(buildJsonObject {
                        put("name", s.name)
                        put("type", s.type)
                        if (s.type == "bool") put("arg", s.arg != 0L) else put("arg", s.arg)
                    })
                }
            }
        }
    }
    put("schedule", buildJsonArray {
        for (w in schedule) add(buildJsonObject {
            put("day", w.day)
            put("start", w.start)
            put("end", w.end)
            put("profile", nameOf(w.profile))
        })
    })
}.toString()

/** The continuous AI camera calendar: named profiles that set switches and numbers, and weekly windows. */
@Composable
fun ScheduleControl(spec: SettingSpec, settings: SettingsBook, value: String?, enabled: Boolean, write: (String) -> Unit) {
    val start = remember(value) { parseCalendar(value) }
    var open by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (start == null) Text(stringResource(Res.string.adv_unreadable), style = Visor.type.label, color = Visor.colors.signal, modifier = Modifier.weight(1f)) else Spacer(Modifier.weight(1f))
        ActionPill(stringResource(if (enabled) Res.string.adv_edit else Res.string.adv_view), { open = true }, quiet = true, enabled = start != null)
    }
    if (!open || start == null) return
    val days = DAYS.zip(weekdayNames())
    var cal by remember(start) { mutableStateOf(start) }
    val names = cal.profiles.map { it.name.trim() }
    val valid = cal.profiles.isEmpty() || (names.all { it.isNotEmpty() } && names.distinct().size == names.size &&
        cal.default in cal.profiles.indices && cal.schedule.all { it.profile in cal.profiles.indices })
    val choices = names.mapIndexed { i, n -> i to n.ifEmpty { stringResource(Res.string.adv_profile_n, i + 1) } }
    // The first "Profile N" no profile has, for Add.
    var free = 1
    var freeName = stringResource(Res.string.adv_profile_n, free)
    while (freeName in names) freeName = stringResource(Res.string.adv_profile_n, ++free)
    FullDialog(spec.label, enabled, canSave = valid && cal != start, onDismiss = { open = false }, onSave = {
        open = false
        write(if (cal.profiles.isEmpty()) "" else cal.toJson())
    }) {
        if (!valid) EditorNote(stringResource(Res.string.adv_calendar_invalid), Visor.colors.signal)
        if (enabled || cal.profiles.isNotEmpty()) EditorLabel(stringResource(Res.string.adv_profiles))
        cal.profiles.forEachIndexed { i, p ->
            EditorCard {
                if (enabled) {
                    EditorField(p.name, { n -> cal = cal.editProfile(i) { it.copy(name = n) } }, Modifier.fillMaxWidth(), hint = stringResource(Res.string.details_name))
                } else {
                    Text(p.name, style = Visor.type.body, color = Visor.colors.textPrimary)
                }
                p.settings.forEachIndexed { k, s ->
                    ProfileSettingRow(settings, s, enabled, onChange = { new ->
                        cal = cal.editProfile(i) { q -> q.copy(settings = q.settings.mapIndexed { m, x -> if (m == k) new else x }) }
                    }, onRemove = {
                        cal = cal.editProfile(i) { q -> q.copy(settings = q.settings.filterIndexed { m, _ -> m != k }) }
                    })
                }
                if (enabled) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SettingPicker(settings) { key, type -> cal = cal.editProfile(i) { q -> q.copy(settings = q.settings + ProfileSetting(key, type, 0)) } }
                    ActionPill(stringResource(Res.string.adv_remove), { cal = cal.withoutProfile(i) }, quiet = true)
                }
            }
        }
        if (enabled) ActionPill(stringResource(Res.string.adv_add_profile), {
            cal = cal.copy(profiles = cal.profiles + Profile(freeName, emptyList()), default = if (cal.default < 0) cal.profiles.size else cal.default)
        }, quiet = true)

        if (choices.isNotEmpty()) {
            EditorLabel(stringResource(Res.string.adv_default_profile))
            if (enabled) Pills(choices, cal.default, on = Visor.colors.control) { cal = cal.copy(default = it) } else ShownText(choices, cal.default)
        }

        if (cal.schedule.isNotEmpty() || (enabled && choices.isNotEmpty())) EditorLabel(stringResource(Res.string.adv_windows))
        cal.schedule.forEachIndexed { i, w ->
            EditorCard {
                if (enabled) Pills(days, w.day, on = Visor.colors.control) { d -> cal = cal.editWindow(i) { it.copy(day = d) } } else ShownText(days, w.day)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    TimeButton(stringResource(Res.string.adv_from, w.start), w.start, enabled) { t -> cal = cal.editWindow(i) { it.copy(start = t) } }
                    TimeButton(stringResource(Res.string.adv_to, w.end), w.end, enabled) { t -> cal = cal.editWindow(i) { it.copy(end = t) } }
                }
                if (enabled) Pills(choices, w.profile, on = Visor.colors.control) { n -> cal = cal.editWindow(i) { it.copy(profile = n) } } else ShownText(choices, w.profile)
                if (enabled) ActionPill(stringResource(Res.string.adv_remove), { cal = cal.copy(schedule = cal.schedule.filterIndexed { j, _ -> j != i }) }, quiet = true)
            }
        }
        if (enabled && choices.isNotEmpty()) ActionPill(stringResource(Res.string.adv_add_window), {
            cal = cal.copy(schedule = cal.schedule + Window("mon", "09:00", "17:00", if (cal.default >= 0) cal.default else 0))
        }, quiet = true)

        Row(Modifier.padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(Res.string.adv_calendar_version), style = Visor.type.body, color = Visor.colors.textPrimary, modifier = Modifier.weight(1f))
            NumberField(cal.version, enabled) { cal = cal.copy(version = it) }
        }
    }
}

private fun Calendar.editProfile(i: Int, edit: (Profile) -> Profile) = copy(profiles = profiles.mapIndexed { j, q -> if (j == i) edit(q) else q })

private fun Calendar.editWindow(i: Int, edit: (Window) -> Window) = copy(schedule = schedule.mapIndexed { j, x -> if (j == i) edit(x) else x })

/** Drops profile [i] and the windows that use it; a default of [i] moves to the first profile left. */
private fun Calendar.withoutProfile(i: Int): Calendar {
    val left = profiles.filterIndexed { j, _ -> j != i }
    fun shift(p: Int) = if (p > i) p - 1 else p
    return copy(
        profiles = left,
        default = if (default == i) (if (left.isEmpty()) -1 else 0) else shift(default),
        schedule = schedule.filter { it.profile != i }.map { it.copy(profile = shift(it.profile)) },
    )
}

@Composable
private fun ProfileSettingRow(settings: SettingsBook, s: ProfileSetting, enabled: Boolean, onChange: (ProfileSetting) -> Unit, onRemove: () -> Unit) {
    val label = settings.specs[s.name]?.label ?: s.name
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (s.type == "bool") {
            SwitchLine(label, s.arg != 0L, enabled, Modifier.weight(1f), sub = s.name) { onChange(s.copy(arg = if (it) 1 else 0)) }
        } else {
            Column(Modifier.weight(1f)) {
                Text(label, style = Visor.type.body, color = Visor.colors.textPrimary)
                KeyLine(s.name)
            }
            NumberField(s.arg, enabled) { onChange(s.copy(arg = it)) }
        }
        if (enabled) RoundIcon(VisorIcons.Close, stringResource(Res.string.adv_remove), onRemove, tint = Visor.colors.textSecondary)
    }
}

/** The chosen one of [options], as words, in an editor opened to view. */
@Composable
private fun <T> ShownText(options: List<Pair<T, String>>, selected: T) {
    Text(options.firstOrNull { it.first == selected }?.second ?: stringResource(Res.string.settings_not_set), style = Visor.type.body, color = Visor.colors.textSecondary)
}

/** Add a switch or a number the glasses keep, for a profile to set. */
@Composable
private fun SettingPicker(settings: SettingsBook, onPick: (String, String) -> Unit) {
    var picking by remember { mutableStateOf(false) }
    ActionPill(stringResource(Res.string.adv_add_setting), { picking = true }, quiet = true)
    if (!picking) return
    val choices = remember {
        settings.catalogue.values.filter { it.kind == Kind.BOOL || it.kind == Kind.INT }
            .map { Triple(it.key, settings.specs[it.key]?.label ?: it.key, if (it.kind == Kind.BOOL) "bool" else "int") }
            .sortedBy { it.second }
    }
    ChoiceSheet(
        stringResource(Res.string.adv_add_setting),
        choices.map { Triple(it.first, it.second, it.first) },
        null,
        onPick = { key -> onPick(key, choices.first { it.first == key }.third) },
        onDismiss = { picking = false },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TimeButton(label: String, time: String, enabled: Boolean, onSet: (String) -> Unit) {
    var picking by remember { mutableStateOf(false) }
    if (!enabled) {
        Text(label, style = Visor.type.body, color = Visor.colors.textSecondary)
        return
    }
    ActionPill(label, { picking = true }, quiet = true)
    if (!picking) return
    val (h, m) = time.split(':').let { (it.getOrNull(0)?.toIntOrNull() ?: 9) to (it.getOrNull(1)?.toIntOrNull() ?: 0) }
    val state = rememberTimePickerState(initialHour = h.coerceIn(0, 23), initialMinute = m.coerceIn(0, 59), is24Hour = uses24Hours())
    VisorSheet({ picking = false }) {
        SheetBody { TimePicker(state, Modifier.align(Alignment.CenterHorizontally).padding(horizontal = 16.dp)) }
        SheetAnswers(stringResource(Res.string.adv_set), {
            picking = false
            onSet("${state.hour}".padStart(2, '0') + ":" + "${state.minute}".padStart(2, '0'))
        }, stringResource(Res.string.cancel), { picking = false })
    }
}

/** A full-screen editor: Close, the title and, when [editable], Save in a bar over the content. */
@Composable
internal fun FullDialog(title: String, editable: Boolean, canSave: Boolean, onDismiss: () -> Unit, onSave: () -> Unit, content: @Composable () -> Unit) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(
            Modifier
                .fillMaxSize()
                .background(Visor.colors.canvas)
                .windowInsetsPadding(WindowInsets.safeDrawing),
        ) {
            Row(Modifier.fillMaxWidth().height(BAR).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                RoundIcon(VisorIcons.Close, stringResource(Res.string.close), onDismiss)
                BasicText(
                    title,
                    style = Visor.type.title.copy(color = Visor.colors.textPrimary),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    autoSize = TextAutoSize.StepBased(minFontSize = 18.sp, maxFontSize = Visor.type.title.fontSize, stepSize = 1.sp),
                    modifier = Modifier.weight(1f).asHeading().padding(start = 4.dp, end = 8.dp),
                )
                if (editable) ActionPill(stringResource(Res.string.settings_save), onSave, Modifier.padding(end = 8.dp), enabled = canSave)
            }
            Column(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) { content() }
        }
    }
}

/** The editor under the row of a rarer encoding, where both phones have the same one. */
@Composable
fun CommonEditor(spec: SettingSpec, settings: SettingsBook, value: String?, enabled: Boolean, write: (String) -> Unit) {
    when (val c = spec.control) {
        is Control.Bits -> BitsControl(spec, c, value, enabled, write)
        Control.Schedule -> ScheduleControl(spec, settings, value, enabled, write)
        is Control.Structured -> StructuredControl(spec, c, value, enabled, write)
        else -> Unit
    }
}
