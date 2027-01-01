package com.macedonga.visor.media

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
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
import com.macedonga.visor.core.media.LiveOverlay
import com.macedonga.visor.core.media.LiveSettings
import com.macedonga.visor.core.media.LiveWifi
import com.macedonga.visor.core.media.StreamQuality
import com.macedonga.visor.res.Res
import com.macedonga.visor.res.live_auto
import com.macedonga.visor.res.live_listen_long
import com.macedonga.visor.res.live_overlay_grid
import com.macedonga.visor.res.live_overlay_heat
import com.macedonga.visor.res.live_overlay_readouts
import com.macedonga.visor.res.live_picture_only
import com.macedonga.visor.res.live_settings_bitrate
import com.macedonga.visor.res.live_settings_frame_rate
import com.macedonga.visor.res.live_settings_on_picture
import com.macedonga.visor.res.live_settings_quality
import com.macedonga.visor.res.live_settings_replay
import com.macedonga.visor.res.live_settings_resolution
import com.macedonga.visor.res.live_settings_title
import com.macedonga.visor.res.live_settings_wifi
import com.macedonga.visor.res.live_wifi_connection
import com.macedonga.visor.res.live_wifi_direct
import com.macedonga.visor.res.live_wifi_glasses
import com.macedonga.visor.res.live_wifi_network
import com.macedonga.visor.res.live_wifi_network_auto
import com.macedonga.visor.res.live_wifi_network_note
import com.macedonga.visor.res.live_wifi_password_hint
import com.macedonga.visor.res.live_wifi_password_saved
import com.macedonga.visor.res.settings_save
import com.macedonga.visor.res.wifi_network_name
import com.macedonga.visor.res.wifi_open
import com.macedonga.visor.res.wifi_password
import com.macedonga.visor.settings.ActionPill
import com.macedonga.visor.settings.Footnote
import com.macedonga.visor.settings.Pills
import com.macedonga.visor.settings.PillsRow
import com.macedonga.visor.settings.Rows
import com.macedonga.visor.settings.SIDE
import com.macedonga.visor.settings.SectionLabel
import com.macedonga.visor.settings.SettingsPage
import com.macedonga.visor.settings.SheetField
import com.macedonga.visor.settings.SheetTitle
import com.macedonga.visor.settings.ToggleRow
import com.macedonga.visor.settings.ValueRow
import com.macedonga.visor.settings.VisorSheet
import com.macedonga.visor.settings.row
import com.macedonga.visor.shared.PhoneLive
import com.macedonga.visor.ui.stringResource

/** The Live view's settings. */
@Composable
fun LiveSettingsScreen(model: PhoneLive) {
    val settings by model.settings.collectAsStateWithLifecycle()
    var networkSheet by remember { mutableStateOf(false) }

    SettingsPage(stringResource(Res.string.live_settings_title), sheet = {
        if (networkSheet) {
            val phone = remember { model.phoneNetwork().orEmpty() }
            var saved by remember { mutableStateOf<List<String>>(emptyList()) }
            LaunchedEffect(Unit) { saved = model.savedNetworks() }
            var name by remember { mutableStateOf(settings.wifiSsid.ifEmpty { phone }) }
            var password by remember { mutableStateOf(settings.wifiPassword) }
            var open by remember { mutableStateOf(settings.wifiOpen) }
            val suggestions = remember(phone, saved) { (listOfNotNull(phone.takeIf { it.isNotEmpty() }) + saved).distinct() }
            VisorSheet({ networkSheet = false }) {
                SheetTitle(stringResource(Res.string.live_wifi_network))
                if (suggestions.isNotEmpty()) {
                    Box(Modifier.padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
                        Pills(suggestions.map { it to it }, name.trim().takeIf { it in suggestions }) { picked ->
                            name = picked
                            if (picked in saved && picked != settings.wifiSsid) {
                                password = ""
                                open = false
                            }
                        }
                    }
                }
                SheetField(name, { name = it }, hint = stringResource(Res.string.wifi_network_name), focus = name.isEmpty())
                Box(Modifier.padding(horizontal = 16.dp).padding(top = 12.dp, bottom = 10.dp)) {
                    Pills(listOf(false to stringResource(Res.string.wifi_password), true to stringResource(Res.string.wifi_open)), open) { open = it }
                }
                if (!open) {
                    SheetField(
                        password, { password = it },
                        hint = stringResource(Res.string.live_wifi_password_hint),
                        secret = true,
                        focus = name.isNotEmpty() && password.isEmpty(),
                    )
                }
                val trimmed = name.trim()
                val valid = trimmed.isEmpty() || open || password.isEmpty() || password.length >= 8
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = SIDE).padding(top = 16.dp),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ActionPill(stringResource(Res.string.settings_save), {
                        model.update {
                            if (trimmed.isEmpty()) it.copy(wifiSsid = "", wifiPassword = "", wifiOpen = false)
                            else it.copy(wifiSsid = trimmed, wifiPassword = if (open) "" else password, wifiOpen = open)
                        }
                        networkSheet = false
                    }, enabled = valid)
                }
            }
        }
    }) {
        item(key = "quality") {
            Column {
                SectionLabel(stringResource(Res.string.live_settings_quality))
                Rows(
                    { ToggleRow(stringResource(Res.string.live_auto), !settings.manual, { auto -> model.update { it.copy(manual = !auto) } }) },
                    if (settings.manual) row {
                        PillsRow(
                            stringResource(Res.string.live_settings_resolution), StreamQuality.entries.filter { it != StreamQuality.LIVE_AI }.map { it to it.label },
                            settings.quality, { q -> model.update { it.copy(quality = q) } },
                        )
                    } else null,
                    if (settings.manual) row {
                        PillsRow(
                            stringResource(Res.string.live_settings_bitrate),
                            listOf(600_000, 1_000_000, 1_500_000, 2_500_000, 4_000_000, 6_000_000, 8_000_000).map { it to "${oneDecimal(it / 1_000_000f)} Mbit/s" },
                            settings.bitrate, { b -> model.update { it.copy(bitrate = b) } },
                        )
                    } else null,
                    if (settings.manual) row {
                        PillsRow(stringResource(Res.string.live_settings_frame_rate), listOf(24, 30).map { it to "$it fps" }, settings.frameRate, { f -> model.update { it.copy(frameRate = f) } })
                    } else null,
                )
            }
        }
        item(key = "replay") {
            Column(Modifier.padding(top = 28.dp)) {
                Rows(
                    if (model.records) row {
                        PillsRow(
                            stringResource(Res.string.live_settings_replay), listOf(30, 60, 120, 180).map { it to spanWords(it.toLong()) }, settings.replaySeconds,
                            { r -> model.update { it.copy(replaySeconds = r) } },
                        )
                    } else null,
                    { ToggleRow(stringResource(Res.string.live_listen_long), settings.listen, { on -> model.update { it.copy(listen = on) } }) },
                )
            }
        }
        if (model.wifiChoices.isNotEmpty()) item(key = "wifi") {
            Column {
                SectionLabel(stringResource(Res.string.live_settings_wifi))
                Rows(
                    {
                        PillsRow(
                            stringResource(Res.string.live_wifi_connection),
                            model.wifiChoices.map { w ->
                                w to when (w) {
                                    LiveWifi.DIRECT -> stringResource(Res.string.live_wifi_direct)
                                    LiveWifi.GLASSES -> stringResource(Res.string.live_wifi_glasses)
                                    LiveWifi.NETWORK -> stringResource(Res.string.live_wifi_network)
                                }
                            },
                            settings.wifi,
                            { w -> model.update { it.copy(wifi = w) } },
                        )
                    },
                    if (settings.wifi == LiveWifi.NETWORK) row {
                        ValueRow(
                            stringResource(Res.string.wifi_network_name),
                            settings.wifiSsid.ifEmpty { stringResource(Res.string.live_wifi_network_auto) },
                            onClick = { networkSheet = true },
                        )
                    } else null,
                    if (settings.wifi == LiveWifi.NETWORK && settings.wifiSsid.isNotEmpty()) row {
                        val value = when {
                            settings.wifiOpen -> stringResource(Res.string.wifi_open)
                            settings.wifiPassword.isNotEmpty() -> "•".repeat(minOf(settings.wifiPassword.length, 12))
                            else -> stringResource(Res.string.live_wifi_password_saved)
                        }
                        ValueRow(
                            stringResource(Res.string.wifi_password),
                            value,
                            onClick = { networkSheet = true },
                        )
                    } else null,
                )
                if (settings.wifi == LiveWifi.NETWORK) Footnote(stringResource(Res.string.live_wifi_network_note))
            }
        }
        item(key = "picture") {
            Column {
                SectionLabel(stringResource(Res.string.live_settings_on_picture))
                LiveOverlayRows(model, settings)
            }
        }
    }
}

/** What sits on the picture, each on or off: here and in the Live view's sheet. */
@Composable
internal fun LiveOverlayRows(model: PhoneLive, settings: LiveSettings) {
    val overlays = listOf(
        LiveOverlay.READOUTS to Res.string.live_overlay_readouts,
        LiveOverlay.HEAT to Res.string.live_overlay_heat,
        LiveOverlay.GRID to Res.string.live_overlay_grid,
    )
    Rows(listOf(null to Res.string.live_picture_only) + if (settings.pictureOnly) emptyList() else overlays) { (overlay, name) ->
        if (overlay == null) {
            ToggleRow(stringResource(name), settings.pictureOnly, { on -> model.update { it.copy(pictureOnly = on) } })
        } else {
            ToggleRow(stringResource(name), overlay in settings.overlays, { model.setOverlay(overlay, it) })
        }
    }
}
