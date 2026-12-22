package com.macedonga.visor.core.settings

/** The text of one of this module's tables (settings.tsv, settings_ui.json); null when the app does not carry it. */
internal expect fun tableText(name: String): String?

/** The phone's language, as in "it". */
internal expect fun phoneLanguage(): String

/** A locale written "en_GB" or "en-GB", by the name the phone gives it. */
expect fun localeName(tag: String): String
