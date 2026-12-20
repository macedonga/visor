package com.macedonga.visor.link

import android.content.Context
import com.macedonga.visor.core.link.SettingNote
import com.macedonga.visor.core.link.SettingsSection
import com.macedonga.visor.core.link.SettingsTopic
import com.macedonga.visor.core.link.SettingsTopics
import com.macedonga.visor.core.settings.GlassesSettings
import com.macedonga.visor.core.settings.offeredOn
import com.macedonga.visor.home.LastSeen
import com.macedonga.visor.settings.GlassesPin
import com.macedonga.visor.settings.Pins
import com.macedonga.visor.settings.Topic
import com.macedonga.visor.settings.pinOf
import com.macedonga.visor.settings.shownOn
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/** The phone's layout of the glasses' settings, as the desktop shows it: topics, sections, pins and the words the phone uses. */
@Singleton
class DesktopSettings @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settings: GlassesSettings,
    private val pins: Pins,
    private val lastSeen: LastSeen,
) {
    fun topics(): SettingsTopics {
        // The same product the Settings screen filters by: as read now, else as it last said.
        val product = settings.state.value.product ?: lastSeen.product.value
        val specs = settings.specs
        val catalogue = settings.catalogue
        val topics = Topic.entries.filter { it.shownOn(product) }.mapNotNull { topic ->
            val sections = topic.sections.mapNotNull { (heading, keys) ->
                val shown = keys.filter { it in catalogue && specs[it]?.offeredOn(product) == true }
                shown.takeIf { it.isNotEmpty() }?.let { SettingsSection(heading?.let { id -> context.getString(id) }, it) }
            }
            sections.takeIf { it.isNotEmpty() }?.let { SettingsTopic(topic.name, context.getString(topic.title), it) }
        }
        // Pinned glasses settings are shown whatever the product, as the Settings screen does.
        val pinned = pins.ids.value.mapNotNull { (pinOf(it) as? GlassesPin)?.key }
        val notes = (topics.flatMap { t -> t.sections.flatMap { it.keys } } + pinned).distinct().mapNotNull { key ->
            specs[key]?.takeIf { it.invert }?.let { key to SettingNote(label = it.label, invert = true) }
        }.toMap()
        return SettingsTopics(product, topics, pinned, notes)
    }
}
