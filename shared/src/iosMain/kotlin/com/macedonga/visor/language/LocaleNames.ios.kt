package com.macedonga.visor.language

import platform.Foundation.NSLocale
import platform.Foundation.currentLocale
import platform.Foundation.localizedStringForLocaleIdentifier

actual fun ownLocaleName(tag: String): String {
    val id = tag.replace('-', '_')
    return NSLocale(localeIdentifier = id).localizedStringForLocaleIdentifier(id).replaceFirstChar { it.titlecase() }
}

actual fun localLocaleName(tag: String): String =
    NSLocale.currentLocale.localizedStringForLocaleIdentifier(tag.replace('-', '_')).replaceFirstChar { it.titlecase() }
