package com.macedonga.visor.shared

import platform.UIKit.UIPasteboard
import platform.Foundation.NSLocale
import platform.Foundation.localizedStringForLanguageCode
import platform.Foundation.NSBundle
import platform.Foundation.NSURL
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationOpenSettingsURLString

/** Opens Settings, on Visor's own page: Bluetooth and the pair's switches are one level up from it. */
internal fun openPhoneSettings() {
    val url = NSURL.URLWithString(UIApplicationOpenSettingsURLString) ?: return
    UIApplication.sharedApplication.openURL(url, emptyMap<Any?, Any>(), null)
}

/** Opens [link] in the iPhone's browser. */
internal fun openLink(link: String) {
    val url = NSURL.URLWithString(link) ?: return
    UIApplication.sharedApplication.openURL(url, emptyMap<Any?, Any>(), null)
}

/** This build of Visor, as its version and its build number. */
internal fun appVersion(): Pair<String, String> = NSBundle.mainBundle.let { bundle ->
    (bundle.objectForInfoDictionaryKey("CFBundleShortVersionString") as? String).orEmpty() to (bundle.objectForInfoDictionaryKey("CFBundleVersion") as? String).orEmpty()
}

/** What the iPhone app is built on. */
internal val CREDITS = listOf(
    "Inter" to "SIL OFL 1.1",
    "Compose Multiplatform" to "Apache 2.0",
    "Kotlin, kotlinx" to "Apache 2.0",
    "Ktor" to "Apache 2.0",
    "Skia" to "BSD 3-Clause",
)

/** The language Visor's screens are in, named in itself; iOS keeps the choice on Visor's page of its Settings. */
internal fun appLanguageName(): String {
    val tag = NSBundle.mainBundle.preferredLocalizations.firstOrNull() as? String ?: "en"
    return NSLocale(tag).localizedStringForLanguageCode(tag)?.replaceFirstChar { it.uppercase() } ?: tag
}

/** Puts [text] on the iPhone's clipboard. */
internal fun copyText(text: String) {
    UIPasteboard.generalPasteboard.string = text
}
