package com.macedonga.visor.setup

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.macedonga.visor.res.*
import com.macedonga.visor.res.Res
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.macedonga.visor.settings.LocalSettingsDeck
import com.macedonga.visor.settings.NavRow
import com.macedonga.visor.settings.ValueRow
import com.macedonga.visor.settings.row
import com.macedonga.visor.settings.RowFrame
import com.macedonga.visor.settings.Rows
import com.macedonga.visor.settings.SettingsPage
import com.macedonga.visor.ui.stringResource

/** The way to the switches the phone keeps for a pair, one step a line. */
@Composable
fun switchSteps(switches: PhoneSwitches?): List<String> = listOf(
    stringResource(Res.string.switches_open),
    stringResource(Res.string.switches_find),
    stringResource(if (switches == PhoneSwitches.WITH_NOTIFICATIONS) Res.string.switches_on_display else Res.string.switches_on),
)

/** The same steps as a page of the settings. */
@Composable
fun PhoneSwitchesPage(switches: PhoneSwitches, onPhoneSettings: () -> Unit) {
    val steps = switchSteps(switches)
    val glasses by LocalSettingsDeck.current.glasses.collectAsStateWithLifecycle()
    val links = glasses.device?.profiles
    SettingsPage(stringResource(Res.string.switches_title), light = 0.3f) {
        item(key = "steps") { Rows(steps.withIndex().toList()) { (i, step) -> RowFrame(step, onClick = null, overline = "${i + 1}") } }
        item(key = "open") {
            Column(Modifier.padding(top = 14.dp)) { Rows({ NavRow(null, stringResource(Res.string.switches_settings), null, onClick = onPhoneSettings, onCard = true) }) }
        }
        // What the glasses say they have of each, once they say.
        if (links != null) {
            item(key = "links") {
                Column(Modifier.padding(top = 14.dp)) {
                    Rows(
                        { ValueRow(stringResource(Res.string.switch_texts), profileWords(links.map), onClick = null) },
                        { ValueRow(stringResource(Res.string.switch_contacts), profileWords(links.pbap), onClick = null) },
                        if (switches == PhoneSwitches.WITH_NOTIFICATIONS) row { ValueRow(stringResource(Res.string.switch_notifications), profileWords(links.ancs), onClick = null) } else null,
                    )
                }
            }
        }
    }
}

@Composable
private fun profileWords(state: String): String = stringResource(
    when (state) {
        "CONNECTED" -> Res.string.profile_connected
        "CONNECTING" -> Res.string.profile_connecting
        else -> Res.string.profile_off
    },
)
