package com.macedonga.visor.shared

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import com.macedonga.visor.core.settings.Control
import com.macedonga.visor.core.settings.localeName
import com.macedonga.visor.gallery.momentDay
import com.macedonga.visor.res.Res
import com.macedonga.visor.res.backup_keys_warn_iphone
import com.macedonga.visor.ui.BackEdge
import com.macedonga.visor.ui.EdgeBack
import kotlin.experimental.ExperimentalNativeApi
import platform.Foundation.NSDate
import platform.Foundation.NSDateFormatter
import platform.Foundation.NSDateFormatterMediumStyle
import platform.Foundation.NSDateFormatterNoStyle
import platform.Foundation.NSDateFormatterShortStyle
import platform.Foundation.NSLocale
import platform.Foundation.availableLocaleIdentifiers
import platform.Foundation.currentLocale
import platform.Foundation.dateWithTimeIntervalSince1970
import platform.Foundation.localeIdentifier
import platform.Foundation.localeWithLocaleIdentifier
import platform.UIKit.UIApplication
import platform.UIKit.UIPasteboard

/** The app on an iPhone: the screens the two phones share, over what this phone can do so far. */
@Composable
fun VisorApp(phone: Phone, mark: Boolean = true, onDemo: (() -> Unit)? = null) = PhoneApp(phone, rememberIphoneHost(), mark, onDemo)

/** The demo on an iPhone, its way out to [onLeave]. */
@Composable
fun VisorDemo(onLeave: () -> Unit) = DemoApp(rememberIphoneHost(), onLeave)

@OptIn(ExperimentalNativeApi::class)
@Composable
private fun rememberIphoneHost(): PhoneHost = remember {
    val (name, build) = appVersion()
    PhoneHost(
        version = name, build = "$name ($build)", debug = Platform.isDebugBinary, credits = CREDITS,
        language = appLanguageName(), onLanguage = ::openPhoneSettings,
        openSettings = ::openPhoneSettings, openLink = ::openLink,
        copy = { UIPasteboard.generalPasteboard.string = it }, paste = ::pasteboardText,
        share = { shareText(it) }, shareFile = { shareFile(it) },
        dateWords = ::dateWords, dateTimeWords = ::dateTimeWords, momentDay = ::momentDay, today = ::today,
        locale = NSLocale.currentLocale.localeIdentifier, localeOptions = ::localeOptions,
        keysWarning = Res.string.backup_keys_warn_iphone,
        homeHost = { rememberHomeHost(it) },
        computers = { ComputersRoute(it) },
        phoneAccess = { PhoneAccessRoute(it.assistant?.store) },
        livePicture = { (it as? IosLive)?.let { live -> rememberLivePicture(live) } },
        keepAwake = { on ->
            DisposableEffect(on) {
                UIApplication.sharedApplication.idleTimerDisabled = on
                onDispose { UIApplication.sharedApplication.idleTimerDisabled = false }
            }
        },
        hideBars = { on ->
            DisposableEffect(on) {
                barsHidden(on)
                onDispose { barsHidden(false) }
            }
        },
        loginSheet = { page, redirect, onCode -> MetaLoginSheet(page, redirect, onCode) },
        links = openedLinks, opens = notices.opens,
        onSwitches = { (it as? IosPhone)?.connectCallsAndTexts() },
        backTaker = { enabled, onBack -> EdgeBack(enabled, onBack) },
        backEdge = { BackEdge() },
    )
}

/** A day as the iPhone writes a date. */
private fun dateWords(millis: Long): String = NSDateFormatter().apply {
    dateStyle = NSDateFormatterMediumStyle
    timeStyle = NSDateFormatterNoStyle
}.stringFromDate(NSDate.dateWithTimeIntervalSince1970(millis / 1000.0))

/** Today as a file's name gives it, 2026-12-22. */
private fun today(): String = NSDateFormatter().apply {
    locale = NSLocale.localeWithLocaleIdentifier("en_US_POSIX")
    dateFormat = "yyyy-MM-dd"
}.stringFromDate(NSDate())

/** A moment as the iPhone writes a date and a time. */
private fun dateTimeWords(millis: Long): String = NSDateFormatter().apply {
    dateStyle = NSDateFormatterMediumStyle
    timeStyle = NSDateFormatterShortStyle
}.stringFromDate(NSDate.dateWithTimeIntervalSince1970(millis / 1000.0))

/** The locales the iPhone knows as a setting takes them, its own first. */
private fun localeOptions(thisPhone: String): List<Control.Option> {
    val own = NSLocale.currentLocale.localeIdentifier
    val all = NSLocale.availableLocaleIdentifiers.filterIsInstance<String>()
        .filter { id -> id != own && id.count { it == '_' } == 1 && id.substringAfter('_').length == 2 }
        .map { Control.Option(it, localeName(it)) }
        .sortedBy { it.label }
    return listOf(Control.Option(own, thisPhone)) + all
}
