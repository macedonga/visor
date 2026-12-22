package com.macedonga.visor.computers

import com.macedonga.visor.core.link.SettingNote
import com.macedonga.visor.core.link.SettingsSection
import com.macedonga.visor.core.link.SettingsTopic
import com.macedonga.visor.core.link.SettingsTopics
import com.macedonga.visor.core.settings.GlassesSettings
import com.macedonga.visor.core.settings.offeredOn
import com.macedonga.visor.settings.Topic
import org.jetbrains.compose.resources.StringResource

/**
 * The phone's layout of the glasses' settings, as a computer shows it: the topics [shown] for [product], their
 * sections, the [pinned] keys and the phone's [words] for each heading.
 */
fun settingsTopics(
    product: Int?,
    settings: GlassesSettings,
    pinned: List<String>,
    shown: (Topic) -> Boolean,
    words: (StringResource) -> String,
): SettingsTopics {
    val specs = settings.specs
    val catalogue = settings.catalogue
    val topics = Topic.entries.filter(shown).mapNotNull { topic ->
        val sections = topic.sections.mapNotNull { (heading, keys) ->
            val shownKeys = keys.filter { it in catalogue && specs[it]?.offeredOn(product) == true }
            shownKeys.takeIf { it.isNotEmpty() }?.let { SettingsSection(heading?.let(words), it) }
        }
        sections.takeIf { it.isNotEmpty() }?.let { SettingsTopic(topic.name, words(topic.title), it) }
    }
    // Pinned glasses settings are shown whatever the product, as the Settings screen does.
    val notes = (topics.flatMap { t -> t.sections.flatMap { it.keys } } + pinned).distinct().mapNotNull { key ->
        specs[key]?.takeIf { it.invert }?.let { key to SettingNote(label = it.label, invert = true) }
    }.toMap()
    return SettingsTopics(product, topics, pinned, notes)
}
