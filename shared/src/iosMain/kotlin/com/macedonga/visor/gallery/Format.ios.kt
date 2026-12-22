package com.macedonga.visor.gallery

import androidx.compose.runtime.Composable
import kotlin.native.concurrent.ThreadLocal
import platform.Foundation.NSCalendar
import platform.Foundation.NSCalendarUnitYear
import platform.Foundation.NSDate
import platform.Foundation.NSDateComponents
import platform.Foundation.NSDateFormatter
import platform.Foundation.NSDateFormatterFullStyle
import platform.Foundation.NSDateFormatterMediumStyle
import platform.Foundation.NSDateFormatterNoStyle
import platform.Foundation.NSDateFormatterShortStyle
import platform.Foundation.NSLocale
import platform.Foundation.NSNumber
import platform.Foundation.NSNumberFormatter
import platform.Foundation.NSNumberFormatterDecimalStyle
import platform.Foundation.NSNumberFormatterRoundHalfUp
import platform.Foundation.NSRelativeDateTimeFormatter
import platform.Foundation.NSRelativeDateTimeFormatterStyleNamed
import platform.Foundation.NSTimeZone
import platform.Foundation.dateWithTimeIntervalSince1970
import platform.Foundation.localTimeZone
import platform.Foundation.timeZoneForSecondsFromGMT

actual fun dayOf(millis: Long): Long {
    val seconds = millis.floorDiv(1000)
    val ahead = NSTimeZone.localTimeZone.secondsFromGMTForDate(NSDate.dateWithTimeIntervalSince1970(seconds.toDouble()))
    return (seconds + ahead).floorDiv(DAY_S)
}

actual fun yearOf(date: Long): Int {
    val calendar = NSCalendar.currentCalendar
    calendar.timeZone = utc()
    return calendar.component(NSCalendarUnitYear, noon(date)).toInt()
}

@Composable
actual fun dayWords(date: Long, skeleton: String): String {
    val formatter = NSDateFormatter()
    formatter.timeZone = utc()
    formatter.setLocalizedDateFormatFromTemplate(skeleton)
    return formatter.stringFromDate(noon(date)).replaceFirstChar { it.titlecase() }
}

@Composable
actual fun clockTime(at: Long, seconds: Boolean): String {
    val formatter = NSDateFormatter()
    formatter.dateStyle = NSDateFormatterNoStyle
    formatter.timeStyle = if (seconds) NSDateFormatterMediumStyle else NSDateFormatterShortStyle
    return formatter.stringFromDate(NSDate.dateWithTimeIntervalSince1970(at / 1000.0))
}

@Composable
actual fun fullDate(at: Long): String {
    val formatter = NSDateFormatter()
    formatter.dateStyle = NSDateFormatterFullStyle
    formatter.timeStyle = NSDateFormatterNoStyle
    return formatter.stringFromDate(NSDate.dateWithTimeIntervalSince1970(at / 1000.0)).replaceFirstChar { it.titlecase() }
}

/** When a moment was, as Android's home says it: "Yesterday, 18:42", "3 days ago, 09:15", "5 Oct, 09:15". */
internal fun momentDay(at: Long, now: Long): String {
    val date = NSDate.dateWithTimeIntervalSince1970(at / 1000.0)
    val days = dayOf(now) - dayOf(at)
    val day = if (days in 0..6) {
        val ago = NSDateComponents().apply { setDay(-days) }
        // "today", "yesterday", "3 days ago": the words in full, as the formatter has them unless told otherwise.
        NSRelativeDateTimeFormatter().apply { dateTimeStyle = NSRelativeDateTimeFormatterStyleNamed }
            .localizedStringFromDateComponents(ago)
    } else {
        NSDateFormatter().apply { setLocalizedDateFormatFromTemplate(if (yearOf(dayOf(at)) == yearOf(dayOf(now))) "dMMM" else "dMMMyyyy") }.stringFromDate(date)
    }
    val time = NSDateFormatter().apply {
        dateStyle = NSDateFormatterNoStyle
        timeStyle = NSDateFormatterShortStyle
    }.stringFromDate(date)
    return "$day, $time".replaceFirstChar { it.titlecase() }
}

actual fun decimal(value: Double, digits: Int, plain: Boolean): String =
    Decimals.made.getOrPut(digits * 2 + if (plain) 1 else 0) {
        NSNumberFormatter().apply {
            numberStyle = NSNumberFormatterDecimalStyle
            usesGroupingSeparator = false
            minimumFractionDigits = digits.toULong()
            maximumFractionDigits = digits.toULong()
            roundingMode = NSNumberFormatterRoundHalfUp
            if (plain) locale = NSLocale("en_US_POSIX")
        }
    }.stringFromNumber(NSNumber(value)).orEmpty()

/** One formatter for each way of writing a number, for each thread: a running time is written every frame. */
@ThreadLocal
private object Decimals {
    val made = HashMap<Int, NSNumberFormatter>()
}

// A day as its noon in UTC, read in UTC: no zone and no summer time moves it to another date.
private fun noon(date: Long) = NSDate.dateWithTimeIntervalSince1970(date * DAY_S + DAY_S / 2.0)

private fun utc() = NSTimeZone.timeZoneForSecondsFromGMT(0)

private const val DAY_S = 86_400L
