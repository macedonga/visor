package com.macedonga.visor.media

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.macedonga.visor.core.design.Visor
import com.macedonga.visor.core.media.WifiAsk
import com.macedonga.visor.res.Res
import com.macedonga.visor.res.cancel
import com.macedonga.visor.res.import_wifi_copy
import com.macedonga.visor.res.import_wifi_glasses
import com.macedonga.visor.res.import_wifi_home
import com.macedonga.visor.res.import_wifi_join
import com.macedonga.visor.res.import_wifi_waiting
import com.macedonga.visor.res.mcp_copied
import com.macedonga.visor.res.settings_save
import com.macedonga.visor.res.wifi_failed
import com.macedonga.visor.res.wifi_network_name
import com.macedonga.visor.res.wifi_open
import com.macedonga.visor.res.wifi_password
import com.macedonga.visor.res.wifi_password_hint
import com.macedonga.visor.res.wifi_wrong_password
import com.macedonga.visor.settings.Pills
import com.macedonga.visor.settings.Rows
import com.macedonga.visor.settings.SIDE
import com.macedonga.visor.settings.SheetAnswers
import com.macedonga.visor.settings.SheetField
import com.macedonga.visor.settings.SheetTitle
import com.macedonga.visor.settings.Spinner
import com.macedonga.visor.settings.ValueRow
import com.macedonga.visor.settings.VisorSheet
import com.macedonga.visor.settings.WidePill
import com.macedonga.visor.ui.stringResource
import kotlinx.coroutines.delay

/**
 * What an import waits on the person for, as a sheet over the screen that started it: the network this phone is on,
 * or the glasses' own network to join. Closing the sheet ends the import. [onCopy] puts text on the phone's clipboard.
 */
@Composable
fun ImportSteps(media: PhoneMedia, onCopy: (String) -> Unit) {
    val ask by media.wifiAsk.collectAsStateWithLifecycle()
    when (val step = ask) {
        is WifiAsk.Home -> HomeNetwork(step, media)
        is WifiAsk.Join -> JoinByHand(step, onCopy, media::stopImport)
        null -> Unit
    }
}

/** The network this phone is on, for the glasses to join: its name and password, or the glasses' own network instead. */
@Composable
private fun HomeNetwork(step: WifiAsk.Home, media: PhoneMedia) {
    var name by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var open by remember { mutableStateOf(false) }
    VisorSheet(media::stopImport) {
        SheetTitle(stringResource(Res.string.import_wifi_home))
        SheetField(name, { name = it }, hint = stringResource(Res.string.wifi_network_name), focus = true)
        Box(Modifier.padding(horizontal = 16.dp).padding(top = 12.dp, bottom = 10.dp)) {
            Pills(listOf(false to stringResource(Res.string.wifi_password), true to stringResource(Res.string.wifi_open)), open) { open = it }
        }
        if (!open) SheetField(password, { password = it }, hint = stringResource(Res.string.wifi_password_hint), secret = true)
        val problem = when {
            step.wrongPassword -> Res.string.wifi_wrong_password
            step.failed -> Res.string.wifi_failed
            else -> null
        }
        if (problem != null) {
            Text(stringResource(problem), style = Visor.type.label, color = Visor.colors.signal, modifier = Modifier.padding(horizontal = SIDE).padding(top = 8.dp))
        }
        Column(Modifier.fillMaxWidth().padding(horizontal = SIDE).padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            WidePill(
                stringResource(Res.string.settings_save), { media.useNetwork(name.trim(), if (open) "" else password) }, Modifier.fillMaxWidth(),
                enabled = name.isNotBlank() && (open || password.length >= 8), busy = step.checking,
            )
            WidePill(stringResource(Res.string.import_wifi_glasses), media::useGlassesNetwork, Modifier.fillMaxWidth(), quiet = true, enabled = !step.checking)
        }
    }
}

/** The glasses' own network, for the person to join in the phone's settings: its name, its password, and the wait. */
@Composable
private fun JoinByHand(step: WifiAsk.Join, onCopy: (String) -> Unit, onCancel: () -> Unit) {
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(COPIED_MS)
            copied = false
        }
    }
    VisorSheet(onCancel) {
        SheetTitle(stringResource(Res.string.import_wifi_join))
        Rows(
            { ValueRow(stringResource(Res.string.wifi_network_name), step.name, onClick = null) },
            { ValueRow(stringResource(Res.string.wifi_password), step.password, onClick = null) },
        )
        Row(Modifier.padding(horizontal = SIDE).padding(top = 16.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Spinner(Modifier.padding(end = 10.dp))
            Text(stringResource(Res.string.import_wifi_waiting), style = Visor.type.label, color = Visor.colors.textSecondary)
        }
        SheetAnswers(
            stringResource(if (copied) Res.string.mcp_copied else Res.string.import_wifi_copy),
            {
                onCopy(step.password)
                copied = true
            },
            stringResource(Res.string.cancel), onCancel,
        )
    }
}

private const val COPIED_MS = 2_000L
