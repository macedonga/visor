package com.macedonga.visor.outside

import com.macedonga.visor.computers.SettingsAnswers
import com.macedonga.visor.core.connection.GlassesConnection
import com.macedonga.visor.core.settings.GlassesSettings
import javax.inject.Inject
import javax.inject.Singleton

/** The glasses' settings for VDK apps, from Visor's catalogue: all readable, the everyday ones writable. */
@Singleton
class KitSettings @Inject constructor(connection: GlassesConnection, settings: GlassesSettings) : SettingsAnswers(connection, settings)
