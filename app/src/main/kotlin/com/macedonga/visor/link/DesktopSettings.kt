package com.macedonga.visor.link

import android.content.Context
import com.macedonga.visor.computers.settingsTopics
import com.macedonga.visor.core.link.SettingsTopics
import com.macedonga.visor.core.settings.GlassesSettings
import com.macedonga.visor.home.LastSeen
import com.macedonga.visor.settings.GlassesPin
import com.macedonga.visor.settings.Pins
import com.macedonga.visor.settings.pinOf
import com.macedonga.visor.settings.shownOn
import com.macedonga.visor.ui.getString
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.runBlocking
import org.jetbrains.compose.resources.StringResource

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
        val pinned = pins.ids.value.mapNotNull { (pinOf(it) as? GlassesPin)?.key }
        return settingsTopics(product, settings, pinned, { it.shownOn(product) }, context::words)
    }
}

/**
 * A shared word as this app's own string of the same name, which is what the computers were always sent. The shared
 * words are a copy of this app's string files; were a name ever missing here, the copy answers.
 */
private fun Context.words(word: StringResource): String {
    val id = resources.getIdentifier(word.key, "string", packageName)
    return if (id != 0) getString(id) else runBlocking { getString(word) }
}
