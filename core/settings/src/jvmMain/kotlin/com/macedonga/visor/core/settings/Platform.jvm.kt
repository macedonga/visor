package com.macedonga.visor.core.settings

internal actual fun tableText(name: String): String? =
    GlassesSettings::class.java.getResourceAsStream(name)?.bufferedReader()?.use { it.readText() }

internal actual fun phoneLanguage(): String = java.util.Locale.getDefault().language

actual fun localeName(tag: String): String = localeOf(tag).displayName

/** "en_GB" or "en-GB" as a Locale. */
fun localeOf(tag: String): java.util.Locale = java.util.Locale.forLanguageTag(tag.trim().replace('_', '-'))

/** A Locale the way the phone app writes it: language, underscore, country. */
fun localeValue(locale: java.util.Locale): String = if (locale.country.isEmpty()) locale.language else "${locale.language}_${locale.country}"
