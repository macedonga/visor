package com.macedonga.visor.device

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.macedonga.visor.res.*
import com.macedonga.visor.res.Res
import com.macedonga.visor.settings.LocalSettingsDeck
import com.macedonga.visor.settings.Rows
import com.macedonga.visor.settings.SectionLabel
import com.macedonga.visor.settings.SettingsPage
import com.macedonga.visor.settings.ValueRow
import com.macedonga.visor.settings.row
import com.macedonga.visor.ui.stringResource
import com.macedonga.visor.ui.temperatureWords

/** The link and the glasses as the firmware reports them, raw: what the Glasses page does not show. */
@Composable
fun DiagnosticsPage() {
    val state by LocalSettingsDeck.current.glasses.collectAsStateWithLifecycle()
    SettingsPage(stringResource(Res.string.settings_diagnostics), light = 0.3f) {
        item(key = "link") {
            Rows(
                { ValueRow(stringResource(Res.string.diag_stage), state.link.name.lowercase(), onClick = null) },
                state.reason.takeIf { it.isNotBlank() }?.let { r -> row { ValueRow(stringResource(Res.string.diag_reason), r, onClick = null) } },
                state.failure?.let { f -> row { ValueRow(stringResource(Res.string.diag_failure), f.name.lowercase(), onClick = null) } },
                { ValueRow(stringResource(Res.string.diag_verdict), state.diagnosis?.name?.lowercase() ?: "–", onClick = null) },
            )
        }
        val device = state.device
        val info = state.info
        if (info != null || device?.battery != null || device?.worn != null || device?.hinge != null) {
            item(key = "device") {
                Column {
                    SectionLabel(stringResource(Res.string.glasses_title))
                    Rows(
                        device?.battery?.let { b -> row { ValueRow(stringResource(Res.string.diag_battery_temp), temperatureWords(b.temperatureC, decimals = 1), onClick = null) } },
                        device?.worn?.let { w -> row { ValueRow(stringResource(Res.string.diag_worn), w.toString(), onClick = null) } },
                        device?.hinge?.let { h -> row { ValueRow(stringResource(Res.string.diag_hinge), h.lowercase(), onClick = null) } },
                        info?.model?.takeIf { it.isNotEmpty() }?.let { m -> row { ValueRow(stringResource(Res.string.details_model), m, onClick = null) } },
                        info?.build?.let { b -> row { ValueRow(stringResource(Res.string.diag_build), b, onClick = null) } },
                    )
                }
            }
        }
    }
}
