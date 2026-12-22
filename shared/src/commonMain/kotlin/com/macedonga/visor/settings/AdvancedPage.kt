package com.macedonga.visor.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.macedonga.visor.core.connection.isDisplayProduct
import com.macedonga.visor.core.session.LinkState
import com.macedonga.visor.core.settings.GROUPS
import com.macedonga.visor.core.settings.SettingsBook
import com.macedonga.visor.core.settings.SettingsState
import com.macedonga.visor.core.settings.offeredOn
import com.macedonga.visor.ui.VisorIcons
import com.macedonga.visor.res.*
import com.macedonga.visor.res.Res
import com.macedonga.visor.ui.pluralStringResource
import com.macedonga.visor.ui.stringResource

/** Every setting by firmware group, other models' groups last and dimmed, then the app's [tools]. */
@Composable
fun AdvancedPage(onGroup: (String) -> Unit, tools: (@Composable ColumnScope.() -> Unit)? = null) {
    val deck = LocalSettingsDeck.current
    val settings = deck.settings
    val glasses by deck.glasses.collectAsStateWithLifecycle()
    val state by settings.state.collectAsStateWithLifecycle()
    val display = isDisplayProduct(rememberProduct(deck))
    val byGroup = allKeys(settings, state).filter { !deck.unshown(specOf(settings, it)) }.groupBy { specOf(settings, it).group }
    val (own, others) = ALL_GROUPS.filter { byGroup[it] != null }.partition { display || it !in DISPLAY_GROUPS }

    SettingsPage(
        stringResource(Res.string.advanced_title),
        light = 0.3f,
        actions = {
            if (state.reading) Spinner(Modifier.padding(horizontal = 13.dp))
            else if (glasses.link == LinkState.READY) RoundIcon(VisorIcons.Refresh, stringResource(Res.string.advanced_read_again), { settings.read(full = true) })
        },
    ) {
        item(key = "groups") {
            Rows(own) { group -> GroupRow(group, byGroup[group].orEmpty(), state, settings, onGroup) }
        }
        if (others.isNotEmpty()) {
            item(key = "others") {
                Column {
                    SectionLabel(stringResource(Res.string.advanced_other_models))
                    Rows(others) { group -> GroupRow(group, byGroup[group].orEmpty(), state, settings, onGroup, dim = true) }
                }
            }
        }
        if (tools != null) {
            item(key = "tools") {
                Column {
                    SectionLabel(stringResource(Res.string.advanced_tools))
                    tools()
                }
            }
        }
    }
}

@Composable
private fun GroupRow(group: String, keys: List<String>, state: SettingsState, settings: SettingsBook, open: (String) -> Unit, dim: Boolean = false) {
    val changed = keys.count { state.changed(it, settings.catalogue[it]) }
    NavRow(
        null, groupTitle(group),
        if (changed > 0) pluralStringResource(Res.plurals.advanced_group_sum_changed, keys.size, keys.size, changed) else pluralStringResource(Res.plurals.advanced_group_sum, keys.size, keys.size),
        onClick = { open(group) }, dim = dim, onCard = true,
    )
}

/** One firmware group, every key in it. */
@Composable
fun SettingsGroupPage(group: String) {
    val deck = LocalSettingsDeck.current
    val settings = deck.settings
    val state by settings.state.collectAsStateWithLifecycle()
    val dim = group in DISPLAY_GROUPS && !isDisplayProduct(rememberProduct(deck))
    val keys = groupKeys(settings, state, group).filter { !deck.unshown(specOf(settings, it)) }.sortedBy { specOf(settings, it).label }

    SettingsPage(groupTitle(group), light = 0.3f, engineering = true) {
        item(key = "keys") {
            Column(Modifier.alpha(if (dim) 0.55f else 1f)) {
                Rows(keys) { GlassesRow(it) }
            }
        }
    }
}

/** All of a firmware group's keys. */
fun groupKeys(settings: SettingsBook, state: SettingsState, group: String): List<String> =
    allKeys(settings, state).filter { specOf(settings, it).group == group }

val ALL_GROUPS = GROUPS + OTHER

// The catalogue's English group names stay the ids.
private val GROUP_TITLES = mapOf(
    "Glasses" to Res.string.group_glasses,
    "Sound" to Res.string.group_sound,
    "Touch and gestures" to Res.string.group_touch,
    "Camera" to Res.string.group_camera,
    "Video and live" to Res.string.group_video,
    "Meta AI" to Res.string.group_meta_ai,
    "Live AI and translation" to Res.string.group_live_ai,
    "Calls and messages" to Res.string.group_calls,
    "Notifications" to Res.string.group_notifications,
    "Music and media" to Res.string.group_media,
    "Connectivity" to Res.string.group_connectivity,
    "Health and fitness" to Res.string.group_health,
    "Accessibility" to Res.string.group_accessibility,
    "Privacy and data" to Res.string.group_privacy,
    "Updates and system" to Res.string.group_updates,
    "Display" to Res.string.group_display,
    "Neural band gestures" to Res.string.group_band,
    "Developer and tests" to Res.string.group_developer,
    OTHER to Res.string.group_other,
)

/** A group's name in the phone's language. */
@Composable
fun groupTitle(group: String): String = GROUP_TITLES[group]?.let { stringResource(it) } ?: group

/** The glasses' settings a search for [needle] finds, the curated ones this model is offered first; [skip] are left out. */
fun settingHits(needle: String, settings: SettingsBook, state: SettingsState, product: Int?, skip: Set<String> = emptySet()): List<String> {
    val display = isDisplayProduct(product)
    return allKeys(settings, state).filter { key ->
        val spec = specOf(settings, key)
        key !in skip &&
            (needle in spec.label.lowercase() || needle.replace(' ', '_') in key || needle in spec.note.orEmpty().lowercase() || needle in spec.group.lowercase())
    }.sortedWith(compareBy({ Topic.of(it) == null || !specOf(settings, it).offeredOn(product) }, { specOf(settings, it).group in DISPLAY_GROUPS && !display }, { specOf(settings, it).label }))
        .take(MAX_RESULTS)
}

/** The found settings as rows, one lazy item each; they work right where they are found. */
fun LazyListScope.settingRows(keys: List<String>, settings: SettingsBook, product: Int?) {
    cardItems(keys, { "g:$it" }) { key ->
        // A row the Meta app keeps for other glasses lives in Advanced only.
        val topic = Topic.of(key)?.takeIf { specOf(settings, key).offeredOn(product) }
        GlassesRow(key, overline = topic?.let { stringResource(it.title) } ?: "${stringResource(Res.string.advanced_title)} · ${groupTitle(specOf(settings, key).group)}")
    }
}

private const val MAX_RESULTS = 60
