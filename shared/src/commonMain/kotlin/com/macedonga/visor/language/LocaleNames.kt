package com.macedonga.visor.language

/** The own name of the locale a language tag such as "ru-RU" names, in itself: "Русский (Россия)". */
expect fun ownLocaleName(tag: String): String

/** Its name in the phone's language. */
expect fun localLocaleName(tag: String): String
