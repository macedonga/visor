package com.macedonga.visor.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.macedonga.visor.res.*
import com.macedonga.visor.res.Res
import com.macedonga.visor.ui.stringResource
import com.macedonga.visor.update.NEW_DISCUSSION_URL
import com.macedonga.visor.update.NEW_ISSUE_URL
import com.macedonga.visor.update.PRIVACY_URL
import com.macedonga.visor.update.REPO_URL

/**
 * What this is: Visor's [version], the glasses' firmware, and the work it stands on. [newer] is a later Visor, as its
 * version and where to get it; [looking] is whether Visor looks for one by itself, null where the phone's store does.
 */
@Composable
fun AboutPage(
    version: String,
    debug: Boolean,
    credits: List<Pair<String, String>>,
    newer: Pair<String, String>?,
    looking: Boolean?,
    onLooking: (Boolean) -> Unit,
    onLink: (String) -> Unit,
) {
    val glasses by LocalSettingsDeck.current.glasses.collectAsStateWithLifecycle()
    SettingsPage(stringResource(Res.string.about_title), light = 0.35f) {
        item(key = "versions") {
            Rows(
                { ValueRow("Visor", version, onClick = null, sub = if (debug) stringResource(Res.string.about_debug) else null) },
                newer?.let { (later, link) ->
                    {
                        RowFrame(stringResource(Res.string.update_ready, later), onClick = null) {
                            ActionPill(
                                stringResource(Res.string.language_download), { onLink(link) },
                                modifier = Modifier.padding(start = 12.dp),
                            )
                        }
                    }
                },
                { ValueRow(stringResource(Res.string.glasses_firmware), glasses.info?.build?.let(::firmwareWords) ?: stringResource(Res.string.settings_unknown), onClick = null) },
            )
        }
        if (looking != null) {
            item(key = "updates") {
                Column(Modifier.padding(top = 14.dp)) {
                    Rows({ ToggleRow(stringResource(Res.string.update_look), looking, onLooking) })
                }
            }
        }
        item(key = "privacy") {
            Column(Modifier.padding(top = 14.dp)) {
                Rows({ ValueRow(stringResource(Res.string.about_privacy), null, onClick = { onLink(PRIVACY_URL) }) })
            }
        }
        item(key = "github") {
            Column {
                SectionLabel("GitHub")
                Rows(
                    { ValueRow(stringResource(Res.string.about_report), null, onClick = { onLink(NEW_ISSUE_URL) }) },
                    { ValueRow(stringResource(Res.string.about_discuss), null, onClick = { onLink(NEW_DISCUSSION_URL) }) },
                    { ValueRow(stringResource(Res.string.about_star), null, onClick = { onLink(REPO_URL) }) },
                )
            }
        }
        item(key = "credits") {
            Column {
                SectionLabel(stringResource(Res.string.about_credits))
                Rows(
                    *credits.map { (name, licence) -> @Composable { ValueRow(name, licence, onClick = null) } }.toTypedArray(),
                )
            }
        }
    }
}
