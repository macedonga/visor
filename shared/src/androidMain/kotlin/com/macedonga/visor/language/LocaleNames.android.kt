package com.macedonga.visor.language

import java.util.Locale

/** A locale's own name, in itself: "Русский (Россия)". */
fun Locale.ownName(): String = getDisplayName(this).replaceFirstChar { it.titlecase(this) }

actual fun ownLocaleName(tag: String): String = Locale.forLanguageTag(tag).ownName()

actual fun localLocaleName(tag: String): String =
    Locale.forLanguageTag(tag).getDisplayName(Locale.getDefault()).replaceFirstChar { it.titlecase() }

/** The language as the phone's own classes name it. */
val GlassesLanguage.javaLocale: Locale get() = Locale.forLanguageTag(tag)
