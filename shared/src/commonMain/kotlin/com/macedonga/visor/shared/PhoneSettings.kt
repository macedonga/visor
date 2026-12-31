package com.macedonga.visor.shared

import com.macedonga.visor.AboutKey
import com.macedonga.visor.AccountsKey
import com.macedonga.visor.AdvancedKey
import com.macedonga.visor.AppsKey
import com.macedonga.visor.BackupKey
import com.macedonga.visor.ComputersKey
import com.macedonga.visor.ProgramsKey
import com.macedonga.visor.DeviceKey
import com.macedonga.visor.EventLogKey
import com.macedonga.visor.FlagsKey
import com.macedonga.visor.GlassesKey
import com.macedonga.visor.AgentsKey
import com.macedonga.visor.IntegrationsKey
import com.macedonga.visor.MemoriesKey
import com.macedonga.visor.NotifyAppsKey
import com.macedonga.visor.PlaceKey
import com.macedonga.visor.SwitchesKey
import com.macedonga.visor.TopicKey
import com.macedonga.visor.WifiNetworksKey
import com.macedonga.visor.settings.placeOf
import com.macedonga.visor.core.connection.isDisplayProduct
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.macedonga.visor.core.design.Visor
import com.macedonga.visor.media.ImportAlone
import com.macedonga.visor.res.*
import com.macedonga.visor.programs.ProgramsModel
import com.macedonga.visor.res.Res
import com.macedonga.visor.settings.LocalSettingsDeck
import com.macedonga.visor.settings.PhoneBackup
import com.macedonga.visor.settings.NavRow
import com.macedonga.visor.settings.SIDE
import com.macedonga.visor.settings.SettingsSheet
import com.macedonga.visor.settings.Topic
import com.macedonga.visor.settings.allKeys
import com.macedonga.visor.settings.changed
import com.macedonga.visor.settings.glassesWords
import com.macedonga.visor.settings.hasRows
import com.macedonga.visor.settings.rememberProduct
import com.macedonga.visor.settings.settingHits
import com.macedonga.visor.settings.settingRows
import com.macedonga.visor.settings.specOf
import com.macedonga.visor.settings.topicCards
import com.macedonga.visor.settings.topicSummary
import com.macedonga.visor.ui.VisorIcons
import com.macedonga.visor.ui.pluralStringResource
import com.macedonga.visor.ui.stringResource
import org.jetbrains.compose.resources.StringResource

/** The settings over a [Phone]: the pair itself, what the phone keeps for it in its own Settings, the topics the glasses have settings on, every setting by group, the app's own rows, and search over them. */
@Composable
fun PhoneSettings(
    version: String, language: String, onLanguage: (() -> Unit)?, open: (PlaceKey) -> Unit, has: (PlaceKey) -> Boolean, onChangeOwner: (String?) -> Unit, newer: String? = null,
    alone: ImportAlone? = null, backup: PhoneBackup? = null, programs: ProgramsModel? = null, dateWords: (Long) -> String = { "" },
) = SettingsSheet({ open(GlassesKey) }, onChangeOwner) { query, taken ->
    val deck = LocalSettingsDeck.current
    val settings = deck.settings
    val state by settings.state.collectAsStateWithLifecycle()
    val product = rememberProduct(deck)
    val needle = query.trim().lowercase()
    val found = remember(needle, state.stored.keys, product) {
        if (needle.isEmpty()) null else settingHits(needle, settings, state, product).filter { !deck.unshown(specOf(settings, it)) }
    }
    // A topic leads where it does on Android, to its own page where this phone has one.
    val placed = { topic: Topic -> placeOf(topic).takeIf(has) }
    val shown = { topic: Topic -> deck.hasRows(topic, product) || (placed(topic) ?: TopicKey(topic.name)).let { key -> key !is TopicKey && has(key) } || (topic == Topic.HEARING && !isDisplayProduct(product)) || (topic == Topic.PHOTOS && alone != null) }
    // A word may be a stem, which then also catches the whole word typed out.
    val pages = if (needle.isEmpty()) emptyList() else pageHits(product, shown, placed, has).filter { (title, words, _) ->
        needle in title.lowercase() || words?.let { stringResource(it).split(',') }.orEmpty().any { needle in it || (it.length >= 4 && it in needle) }
    }
    val rows: LazyListScope.() -> Unit = {
        when {
            found == null -> {
                item(key = "glasses") {
                    Column(Modifier.padding(top = 18.dp)) {
                        NavRow(VisorIcons.Glasses, stringResource(Res.string.glasses_title), null, onClick = { open(GlassesKey) })
                        if (has(ComputersKey)) NavRow(VisorIcons.Computer, stringResource(Res.string.computers_title), null, onClick = { open(ComputersKey) })
                        if (has(ProgramsKey)) NavRow(VisorIcons.Apps, stringResource(Res.string.settings_kit_network), programs?.let { letIn(it) }, onClick = { open(ProgramsKey) })
                    }
                }
                if (has(SwitchesKey)) item(key = "switches") {
                    Column(Modifier.padding(top = 14.dp)) { NavRow(VisorIcons.Chat, stringResource(Res.string.switches_title), null, onClick = { open(SwitchesKey) }) }
                }
                // The Display's own pages, up front as on Android.
                if (isDisplayProduct(product)) item(key = "display") {
                    Column(Modifier.padding(top = 14.dp)) {
                        NavRow(VisorIcons.Wifi, stringResource(Res.string.wifi_networks), null, onClick = { open(WifiNetworksKey) })
                        NavRow(VisorIcons.People, stringResource(Res.string.accounts_title), null, onClick = { open(AccountsKey) })
                    }
                }
                topicCards(
                    shown,
                    {
                        val words = if (it == Topic.PHOTOS && alone != null) {
                            val on by alone.on.collectAsStateWithLifecycle()
                            stringResource(Res.string.sum_import, stringResource(if (on) Res.string.import_charging else Res.string.import_off).lowercase())
                        } else glassesWords(it, settings, state).orEmpty()
                        topicSummary(it, words, settings, state).ifEmpty { null }
                    },
                ) { open(placed(it) ?: TopicKey(it.name)) }
                item(key = "advanced") {
                    val all = allKeys(settings, state).filter { !deck.unshown(specOf(settings, it)) }
                    val changed = all.count { state.changed(it, settings.catalogue[it]) }
                    Column(Modifier.padding(top = 14.dp)) {
                        NavRow(VisorIcons.Code, stringResource(Res.string.advanced_title), pluralStringResource(Res.plurals.advanced_group_sum_changed, all.size, all.size, changed), onClick = { open(AdvancedKey) })
                        if (onLanguage != null) NavRow(VisorIcons.Globe, stringResource(Res.string.app_language), language, onClick = onLanguage)
                        if (backup != null) {
                            val last by backup.last.collectAsStateWithLifecycle()
                            NavRow(
                                VisorIcons.Archive, stringResource(Res.string.backup_title),
                                last?.let { stringResource(Res.string.backup_sum_last, dateWords(it)) } ?: stringResource(Res.string.backup_sum_never),
                                onClick = { open(BackupKey()) },
                            )
                        }
                        NavRow(VisorIcons.Info, stringResource(Res.string.about_title), newer?.let { stringResource(Res.string.about_sum_update, version, it) } ?: stringResource(Res.string.about_sum, version), onClick = { open(AboutKey) })
                    }
                }
            }
            found.isEmpty() && pages.isEmpty() -> item(key = "nothing") {
                Text(stringResource(Res.string.nothing_found), style = Visor.type.body, color = Visor.colors.textSecondary, modifier = Modifier.padding(horizontal = SIDE, vertical = 12.dp))
            }
            else -> {
                items(pages, key = { "p:${it.first}" }) { (title, _, key) ->
                    NavRow(null, title, null, onClick = {
                        taken()
                        open(key)
                    })
                }
                if (pages.isNotEmpty() && found.isNotEmpty()) item(key = "keys-gap") { Spacer(Modifier.height(14.dp)) }
                settingRows(found, settings, product)
            }
        }
    }
    rows
}

/** How many programs the open door lets in, as Android's Apps row says it. */
@Composable
private fun letIn(programs: ProgramsModel): String? {
    val on by programs.clients.on.collectAsStateWithLifecycle()
    val all by programs.clients.all.collectAsStateWithLifecycle()
    return if (on && all.isNotEmpty()) pluralStringResource(Res.plurals.apps_programs_count, all.size, all.size) else null
}

/** The pages search can find by name or by the comma-separated words they hold: Android's list, where this phone has the page. */
@Composable
private fun pageHits(product: Int?, shown: (Topic) -> Boolean, placed: (Topic) -> PlaceKey?, has: (PlaceKey) -> Boolean): List<Triple<String, StringResource?, PlaceKey>> =
    Topic.entries.filter(shown).map { Triple(stringResource(it.title), if (it == Topic.HEARING) Res.string.search_words_hearing else null, placed(it) ?: TopicKey(it.name)) } + listOfNotNull(
        Triple(stringResource(Res.string.wifi_networks), Res.string.search_words_wifi, WifiNetworksKey).takeIf { isDisplayProduct(product) },
        Triple(stringResource(Res.string.webapps_row), Res.string.search_words_webapps, AppsKey).takeIf { isDisplayProduct(product) },
        Triple(stringResource(Res.string.accounts_title), Res.string.search_words_accounts, AccountsKey).takeIf { isDisplayProduct(product) },
        Triple(stringResource(Res.string.glasses_title), Res.string.search_words_glasses, GlassesKey),
        Triple(stringResource(Res.string.apps_title), Res.string.search_words_apps, AppsKey),
        Triple(stringResource(Res.string.computers_title), Res.string.search_words_computers, ComputersKey),
        Triple(stringResource(Res.string.settings_kit_network), Res.string.search_words_apps, ProgramsKey),
        Triple(stringResource(Res.string.advanced_title), Res.string.search_words_advanced, AdvancedKey),
        Triple(stringResource(Res.string.backup_title), Res.string.search_words_backup, BackupKey()),
        Triple(stringResource(Res.string.about_title), Res.string.search_words_about, AboutKey),
        Triple(stringResource(Res.string.notify_apps_title), Res.string.search_words_notify_apps, NotifyAppsKey),
        Triple(stringResource(Res.string.settings_flags), Res.string.search_words_flags, FlagsKey),
        Triple(stringResource(Res.string.settings_diagnostics), Res.string.search_words_diagnostics, DeviceKey),
        Triple(stringResource(Res.string.settings_event_log), Res.string.search_words_event_log, EventLogKey),
        Triple(stringResource(Res.string.meta_ai_memories), Res.string.search_words_memories, MemoriesKey),
        Triple(stringResource(Res.string.reminders_title), Res.string.search_words_reminders, MemoriesKey),
        Triple(stringResource(Res.string.mcp_title), Res.string.search_words_mcp, IntegrationsKey),
        Triple(stringResource(Res.string.agents_title), Res.string.search_words_agents, AgentsKey),
    ).filter { has(it.third) }
