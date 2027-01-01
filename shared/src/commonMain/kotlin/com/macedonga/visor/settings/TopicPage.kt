package com.macedonga.visor.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.macedonga.visor.core.connection.isDisplayProduct
import com.macedonga.visor.core.settings.SettingsBook
import com.macedonga.visor.core.settings.SettingsState
import com.macedonga.visor.core.settings.asBool
import com.macedonga.visor.core.settings.offeredOn
import com.macedonga.visor.res.*
import com.macedonga.visor.res.Res
import com.macedonga.visor.ui.capitalFirst
import com.macedonga.visor.ui.pluralStringResource
import com.macedonga.visor.ui.stringResource

/** One topic: what the app has of its own on it first ([own]), then the glasses' settings by section. */
@Composable
fun TopicPage(topic: Topic, own: LazyListScope.() -> Unit = {}) {
    val deck = LocalSettingsDeck.current
    val known = deck.settings.specs.keys
    val product = rememberProduct(deck)
    val state by deck.settings.state.collectAsStateWithLifecycle()
    SettingsPage(stringResource(topic.title)) {
        own()
        for ((i, section) in topic.sections.withIndex()) {
            // Rows the Meta app keeps for other glasses are left to Advanced.
            val keys = section.second.filter { it in known && state.inUse(it, deck.settings) && specOf(deck.settings, it).let { spec -> spec.offeredOn(product) && !deck.unshown(spec) } }
            if (keys.isEmpty()) continue
            item(key = "section-$i") {
                Column {
                    val heading = section.first
                    if (heading != null) SectionLabel(stringResource(heading))
                    Rows(
                        *keys.flatMap { key ->
                            val recording = deck.recordingLength.takeIf { key == VIDEO_LENGTH && isDisplayProduct(product) }
                            listOfNotNull(row { GlassesRow(key) }, recording?.let { row { RecordingLengthRow(it) } })
                        }.toTypedArray(),
                    )
                }
            }
        }
    }
}

/** Whether [topic] has a row to show for [product]: the band is the Display's, and a topic needs a setting this phone shows. */
fun SettingsDeck.hasRows(topic: Topic, product: Int?): Boolean =
    (topic != Topic.BAND || isDisplayProduct(product)) &&
        topic.keys.any { it in settings.specs && specOf(settings, it).let { spec -> spec.offeredOn(product) && !unshown(spec) } }

/** The topics as cards of rows: those [shown], each with its [summary], leading where [open] takes it. */
fun LazyListScope.topicCards(shown: (Topic) -> Boolean, summary: @Composable (Topic) -> String?, open: (Topic) -> Unit) {
    for ((i, card) in Topic.CARDS.withIndex()) {
        val topics = card.filter(shown)
        if (topics.isEmpty()) continue
        item(key = "card-$i") {
            Column(Modifier.padding(top = 14.dp)) {
                for (topic in topics) NavRow(topic.icon, stringResource(topic.title), summary(topic), onClick = { open(topic) })
            }
        }
    }
}

/** A topic in a few words, from where the glasses' settings stand now; null for a topic that is about more than them. */
@Composable
fun glassesWords(topic: Topic, settings: SettingsBook, state: SettingsState): String? {
    val deck = LocalSettingsDeck.current
    @Composable fun shown(key: String): String? = state.valueOf(key, settings.catalogue[key])?.let { deck.words(key, it) }
    fun isOn(key: String): Boolean? = state.valueOf(key, settings.catalogue[key])?.let { asBool(it) != specOf(settings, key).invert }
    return when (topic) {
        Topic.CONTROLS -> listOfNotNull(
            shown("capture_mode")?.let { stringResource(Res.string.sum_controls_press, it) },
            shown("tap_and_hold_mapping")?.let { stringResource(Res.string.sum_controls_hold, it) },
        ).joinToString(" · ")
        Topic.SOUND -> listOfNotNull(
            shown("notification_volume")?.let { stringResource(Res.string.sum_sound_volume, it) },
            stringResource(Res.string.sum_headphone).takeIf { isOn("sg_headphone_mode_enabled") == true },
        ).joinToString(" · ")
        Topic.WEAR -> listOfNotNull(
            stringResource(Res.string.sum_wear_detection).takeIf { isOn("wear_detection_enabled") == true },
            stringResource(Res.string.sum_battery_saver).takeIf { isOn("battery_saver_mode_enabled") == true },
        ).joinToString(" · ")
        Topic.CAMERA -> listOfNotNull(shown("resolution_and_framerate"), shown(VIDEO_LENGTH)).joinToString(" · ")
        Topic.PRIVACY -> when (isOn("location_global_enabled")) {
            true -> stringResource(Res.string.sum_location_on)
            false -> stringResource(Res.string.sum_location_off)
            null -> ""
        }
        else -> null
    }
}

/** [base] as a topic row's summary: with how many of its settings are changed, a capital first unless [keepCase]. */
@Composable
fun topicSummary(topic: Topic, base: String, settings: SettingsBook, state: SettingsState, keepCase: Boolean = false): String {
    val changed = topic.keys.count { state.inUse(it, settings) && state.changed(it, settings.catalogue[it]) }
    val words = if (changed > 0) listOf(base, pluralStringResource(Res.plurals.sum_changed, changed, changed)).filter { it.isNotEmpty() }.joinToString(" · ") else base
    return if (keepCase) words else capitalFirst(words)
}
