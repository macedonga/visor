package com.macedonga.visor.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.runtime.Composable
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

/** Every setting by firmware group, then this phone's tools. */
@Composable
fun AdvancedScreen(open: (NavKey) -> Unit, model: SettingsViewModel = hiltViewModel()) = AdvancedPage(onGroup = { open(SettingsGroupKey(it)) }) {
    val glasses by model.connection.state.collectAsStateWithLifecycle()
    Rows(
        { NavRow(VisorIcons.Flag, stringResource(R.string.settings_flags), null, onClick = { open(FlagsKey) }, onCard = true) },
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

/** One firmware group, every key in it. */
@Composable
fun SettingsGroupScreen(group: String) = SettingsGroupPage(group)
