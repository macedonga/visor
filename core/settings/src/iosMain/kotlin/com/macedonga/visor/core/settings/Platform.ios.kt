package com.macedonga.visor.core.settings

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSBundle
import platform.Foundation.NSLocale
import platform.Foundation.NSString
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.create
import platform.Foundation.currentLocale
import platform.Foundation.preferredLanguages
import platform.Foundation.localizedStringForLocaleIdentifier

// The tables are in the app's bundle, by their file names.
@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
internal actual fun tableText(name: String): String? {
    val path = NSBundle.mainBundle.pathForResource(name.substringBeforeLast('.'), name.substringAfterLast('.')) ?: return null
    return NSString.create(contentsOfFile = path, encoding = NSUTF8StringEncoding, error = null)?.toString()
}

// The first language the person asked the phone for, "it" out of "it-IT".
internal actual fun phoneLanguage(): String = (NSLocale.preferredLanguages.firstOrNull() as? String).orEmpty().substringBefore('-')

actual fun localeName(tag: String): String {
    val id = tag.trim().replace('-', '_')
    return NSLocale.currentLocale.localizedStringForLocaleIdentifier(id).ifEmpty { id }
}
