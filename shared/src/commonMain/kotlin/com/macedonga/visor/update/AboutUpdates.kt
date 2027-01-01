package com.macedonga.visor.update

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.macedonga.visor.res.*
import com.macedonga.visor.res.Res
import com.macedonga.visor.settings.AboutPage
import com.macedonga.visor.settings.ActionPill
import com.macedonga.visor.settings.MobileDataSheet
import com.macedonga.visor.settings.ProgressBar
import com.macedonga.visor.settings.RoundIcon
import com.macedonga.visor.settings.RowFrame
import com.macedonga.visor.settings.ValueRow
import com.macedonga.visor.ui.VisorIcons
import com.macedonga.visor.ui.byteWords
import com.macedonga.visor.ui.stringResource

/** The About page over a phone's look for a newer Visor: the release when there is one, its notes, and the switch to look. */
@Composable
fun AboutUpdates(updates: UpdateModel, version: String, debug: Boolean, credits: List<Pair<String, String>>, onLink: (String) -> Unit) {
    val newer by updates.newer.collectAsStateWithLifecycle()
    val noted by updates.noted.collectAsStateWithLifecycle()
    val looking by updates.enabled.collectAsStateWithLifecycle()
    val news = remember(noted) { noted?.let { newsOf(it.notes, updates.otherPhone) }.orEmpty() }
    var asking by rememberSaveable { mutableStateOf(false) }
    var reading by rememberSaveable { mutableStateOf(false) }
    AboutPage(
        version = version,
        debug = debug,
        credits = credits,
        update = newer?.let { release ->
            {
                UpdateRow(
                    updates, release,
                    onGet = {
                        when {
                            updates.step == null -> onLink(release.url)
                            updates.metered -> asking = true
                            else -> updates.get(anyNetwork = false)
                        }
                    },
                )
            }
        },
        notes = if (news.isEmpty()) null else ({ ValueRow(stringResource(Res.string.update_notes), null, onClick = { reading = true }) }),
        looking = looking.takeIf { updates.looks },
        onLooking = updates::setEnabled,
        onLink = onLink,
    )
    newer?.takeIf { asking }?.let { MobileDataSheet("Visor ${it.version}", it.bytes, updates::get) { asking = false } }
    noted?.takeIf { reading && news.isNotEmpty() }?.let { NewsSheet(it.version, news, onPage = { onLink(it.page) }) { reading = false } }
}

/** A newer Visor: from its download to Android's install, or only the way to its page. */
@Composable
private fun UpdateRow(updates: UpdateModel, release: Release, onGet: () -> Unit) {
    val step = updates.step?.collectAsStateWithLifecycle()?.value
    val inUse = updates.inUse?.collectAsStateWithLifecycle()?.value
    val size = if (release.bytes > 0) byteWords(release.bytes) else null
    val name = "Visor ${release.version}"
    val coming = step as? UpdateStep.Coming
    RowFrame(
        stringResource(Res.string.update_ready, release.version),
        onClick = null,
        sub = when (step) {
            UpdateStep.Out -> size
            is UpdateStep.Coming -> when {
                step.forWifi -> stringResource(Res.string.on_phone_wifi)
                step.stalled -> stringResource(Res.string.on_phone_network)
                else -> stringResource(Res.string.on_phone_so_far, byteWords(step.done), size.orEmpty())
            }
            UpdateStep.Checking -> stringResource(Res.string.on_phone_checking)
            UpdateStep.Ready -> when (inUse) {
                InUse.LIVE -> stringResource(Res.string.live_notification_title)
                InUse.LIVE_AI -> stringResource(Res.string.meta_ai_live_ai)
                InUse.IMPORT -> stringResource(Res.string.mood_importing)
                null -> null
            }
            else -> null
        },
        problem = when (step) {
            is UpdateStep.Failed -> if (step.noSpace) stringResource(Res.string.on_phone_full, name) else stringResource(Res.string.on_phone_failed)
            UpdateStep.NotInstalled -> stringResource(Res.string.language_failed, name)
            else -> null
        },
        busy = step == UpdateStep.Checking || step == UpdateStep.Installing,
        below = coming?.takeIf { release.bytes > 0 }?.let { { ProgressBar(it.done.toFloat() / release.bytes, Modifier.fillMaxWidth()) } },
    ) {
        val beside = Modifier.padding(start = 12.dp)
        when (step) {
            null, UpdateStep.Out -> ActionPill(stringResource(Res.string.language_download), onGet, beside)
            is UpdateStep.Coming -> RoundIcon(VisorIcons.Close, stringResource(Res.string.meta_ai_stop), updates::stop)
            UpdateStep.Ready -> ActionPill(stringResource(Res.string.prompter_update), updates::install, beside, enabled = inUse == null)
            is UpdateStep.Failed -> ActionPill(stringResource(Res.string.try_again), onGet, beside)
            UpdateStep.NotInstalled -> ActionPill(stringResource(Res.string.try_again), updates::install, beside, enabled = inUse == null)
            UpdateStep.Checking, UpdateStep.Installing -> Unit
        }
    }
}
