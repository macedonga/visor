package com.macedonga.visor.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.NavKey
import com.macedonga.visor.DeviceKey
import com.macedonga.visor.EventLogKey
import com.macedonga.visor.FlagsKey
import com.macedonga.visor.R
import com.macedonga.visor.connection.CameraCorrectionFlow
import com.macedonga.visor.RequestLogKey
import com.macedonga.visor.SettingsGroupKey
import com.macedonga.visor.core.connection.isDisplayBuild
import com.macedonga.visor.core.connection.isDisplayProduct
import com.macedonga.visor.core.design.Visor
import com.macedonga.visor.core.session.LinkState
import com.macedonga.visor.core.settings.GROUPS
import com.macedonga.visor.core.settings.GlassesSettings
import com.macedonga.visor.core.settings.SettingsState
import com.macedonga.visor.ui.VisorIcons

/** Every setting by firmware group, other models' groups last and dimmed, then the tools. */
@Composable
fun AdvancedScreen(open: (NavKey) -> Unit, model: SettingsViewModel = hiltViewModel()) {
    var sheet by remember { mutableStateOf<String?>(null) }
    val glasses by model.connection.state.collectAsStateWithLifecycle()
    val state by model.settings.state.collectAsStateWithLifecycle()
    val display = isDisplayProduct(rememberProduct(model.settings, model.lastSeen))
    val byGroup = allKeys(model.settings, state).groupBy { specOf(model.settings, it).group }
    val (own, others) = ALL_GROUPS.filter { byGroup[it] != null }.partition { display || it !in DISPLAY_GROUPS }

    SettingsPage(
        stringResource(R.string.advanced_title),
        light = 0.3f,
        actions = {
            if (state.reading) Spinner(Modifier.padding(horizontal = 13.dp))
            else if (glasses.link == LinkState.READY) RoundIcon(VisorIcons.Refresh, stringResource(R.string.advanced_read_again), { model.settings.read(full = true) })
        },
    ) {
        item(key = "groups") {
            Rows(own) { group -> GroupRow(group, byGroup[group].orEmpty(), state, model, open) }
        }
        if (others.isNotEmpty()) {
            item(key = "others") {
                Column {
                    SectionLabel(stringResource(R.string.advanced_other_models))
                    Rows(others) { group -> GroupRow(group, byGroup[group].orEmpty(), state, model, open, dim = true) }
                }
            }
        }
        item(key = "tools") {
            Column {
                SectionLabel(stringResource(R.string.advanced_tools))
                Rows(
                    { NavRow(VisorIcons.Flag, stringResource(R.string.settings_flags), null, onClick = { open(FlagsKey) }, onCard = true) },
                    {
                        NavRow(
                            VisorIcons.Camera, stringResource(R.string.ai_camera_fix), stringResource(R.string.ai_camera_fix_sub),
                            onClick = { sheet = "camera_fix" }, onCard = true,
                        )
                    },
                    { NavRow(VisorIcons.Pulse, stringResource(R.string.settings_diagnostics), null, onClick = { open(DeviceKey) }, onCard = true) },
                    { NavRow(VisorIcons.Lines, stringResource(R.string.settings_event_log), null, onClick = { open(EventLogKey) }, onCard = true) },
                    { NavRow(VisorIcons.Globe, stringResource(R.string.requests_title), null, onClick = { open(RequestLogKey) }, onCard = true) },
                    { BugReportRow(model) },
                )
                // The bond needs a Display connected now.
                if (isDisplayBuild(glasses.info?.build) && classicBondOffered) {
                    Spacer(Modifier.height(12.dp))
                    Rows({ ClassicBondRows() })
                }
            }
        }
    }
    if (sheet == "camera_fix") CameraFixSheet(model.correction) { sheet = null }
}

/**
 * The assistant camera correction: what it does and costs, then the wait, then what the glasses said. A sheet closed
 * while the report is on its way leaves the correction running, and the row shows the same state when reopened.
 */
@Composable
private fun CameraFixSheet(correction: CameraCorrectionFlow, onDismiss: () -> Unit) {
    val state by correction.state.collectAsStateWithLifecycle()
    val close = {
        correction.reset()
        onDismiss()
    }
    VisorSheet(onDismiss = close) {
        when (state.phase) {
            CameraCorrectionFlow.Phase.IDLE -> {
                SheetBody { SheetTitle(stringResource(R.string.ai_camera_fix), stringResource(R.string.ai_camera_fix_what)) }
                SheetAnswers(
                    stringResource(R.string.ai_camera_fix_run), { correction.check() },
                    stringResource(R.string.cancel), onDismiss,
                )
            }
            CameraCorrectionFlow.Phase.CHECKING -> {
                SheetBody { SheetTitle(stringResource(R.string.ai_camera_fix_waiting), stringResource(R.string.ai_camera_fix_cost)) }
                OnePill(stringResource(R.string.cancel)) { correction.cancel(); onDismiss() }
            }
            CameraCorrectionFlow.Phase.CONFIRM -> {
                SheetBody { SheetTitle(stringResource(R.string.ai_camera_fix_confirm), stringResource(R.string.ai_camera_fix_cost)) }
                SheetAnswers(
                    stringResource(R.string.ai_camera_fix_apply), { correction.confirm() },
                    stringResource(R.string.cancel), { correction.cancel(); onDismiss() },
                )
            }
            CameraCorrectionFlow.Phase.SENDING -> {
                SheetBody { SheetTitle(stringResource(R.string.ai_camera_fix_sending)) }
                OnePill(stringResource(R.string.close), onDismiss)
            }
            CameraCorrectionFlow.Phase.NOT_PRESENT -> {
                SheetBody { SheetTitle(stringResource(R.string.ai_camera_fix_not_present)) }
                OnePill(stringResource(R.string.close), onDismiss)
            }
            CameraCorrectionFlow.Phase.ABSENT -> {
                SheetBody { SheetTitle(stringResource(R.string.ai_camera_fix_absent)) }
                OnePill(stringResource(R.string.close), onDismiss)
            }
            CameraCorrectionFlow.Phase.ALREADY_OFF -> {
                SheetBody { SheetTitle(stringResource(R.string.ai_camera_fix_already_off)) }
                SheetAnswers(
                    stringResource(R.string.ai_camera_fix_again), { correction.check() },
                    stringResource(R.string.close), onDismiss,
                )
            }
            CameraCorrectionFlow.Phase.SENT -> {
                SheetBody { SheetTitle(stringResource(R.string.ai_camera_fix_sent)) }
                SheetAnswers(
                    stringResource(R.string.ai_camera_fix_again), { correction.check() },
                    stringResource(R.string.close), onDismiss,
                )
            }
            CameraCorrectionFlow.Phase.FAILED -> {
                SheetBody { SheetTitle(stringResource(R.string.ai_camera_fix_failed, state.detail)) }
                OnePill(stringResource(R.string.close), onDismiss)
            }
        }
    }
}

/** One wide pill under a sheet's words, for a state that has a single way out. */
@Composable
private fun OnePill(label: String, onTap: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = SIDE).padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        WidePill(label, onTap, Modifier.weight(1f), quiet = true)
    }
}

/** Asks the glasses for a bug report; it lands in Download/Visor. */
@Composable
private fun BugReportRow(model: SettingsViewModel) {
    val host = LocalHost.current
    val asked = stringResource(R.string.bug_report_asked)
    NavRow(
        VisorIcons.Download, stringResource(R.string.event_log_bug_report), null,
        onClick = {
            model.media.requestBugReport()
            host.notice.show(asked)
        },
        onCard = true, enabled = host.ready, chevron = false,
    )
}

@Composable
private fun GroupRow(group: String, keys: List<String>, state: SettingsState, model: SettingsViewModel, open: (NavKey) -> Unit, dim: Boolean = false) {
    val changed = keys.count { state.changed(it, model.settings.catalogue[it]) }
    NavRow(
        null, groupTitle(group),
        if (changed > 0) pluralStringResource(R.plurals.advanced_group_sum_changed, keys.size, keys.size, changed) else pluralStringResource(R.plurals.advanced_group_sum, keys.size, keys.size),
        onClick = { open(SettingsGroupKey(group)) }, dim = dim, onCard = true,
    )
}

/** One firmware group, every key in it. */
@Composable
fun SettingsGroupScreen(group: String, model: SettingsViewModel = hiltViewModel()) {
    val state by model.settings.state.collectAsStateWithLifecycle()
    val dim = group in DISPLAY_GROUPS && !isDisplayProduct(rememberProduct(model.settings, model.lastSeen))
    val keys = groupKeys(model.settings, state, group).sortedBy { specOf(model.settings, it).label }

    SettingsPage(groupTitle(group), light = 0.3f, engineering = true) {
        item(key = "keys") {
            Column(Modifier.alpha(if (dim) 0.55f else 1f)) {
                Rows(keys) { GlassesRow(it) }
            }
        }
    }
}

/** All of a firmware group's keys. */
internal fun groupKeys(settings: GlassesSettings, state: SettingsState, group: String): List<String> =
    allKeys(settings, state).filter { specOf(settings, it).group == group }

internal val ALL_GROUPS = GROUPS + OTHER

// The catalogue's English group names stay the ids.
private val GROUP_TITLES = mapOf(
    "Glasses" to R.string.group_glasses,
    "Sound" to R.string.group_sound,
    "Touch and gestures" to R.string.group_touch,
    "Camera" to R.string.group_camera,
    "Video and live" to R.string.group_video,
    "Meta AI" to R.string.group_meta_ai,
    "Live AI and translation" to R.string.group_live_ai,
    "Calls and messages" to R.string.group_calls,
    "Notifications" to R.string.group_notifications,
    "Music and media" to R.string.group_media,
    "Connectivity" to R.string.group_connectivity,
    "Health and fitness" to R.string.group_health,
    "Accessibility" to R.string.group_accessibility,
    "Privacy and data" to R.string.group_privacy,
    "Updates and system" to R.string.group_updates,
    "Display" to R.string.group_display,
    "Neural band gestures" to R.string.group_band,
    "Developer and tests" to R.string.group_developer,
    OTHER to R.string.group_other,
)

/** A group's name in the phone's language. */
@Composable
internal fun groupTitle(group: String): String = GROUP_TITLES[group]?.let { stringResource(it) } ?: group
