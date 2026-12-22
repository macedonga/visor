package com.macedonga.visor.metaai

import androidx.compose.runtime.Composable
import com.macedonga.visor.core.assistant.LocalDate
import com.macedonga.visor.res.Res
import com.macedonga.visor.res.gallery_today
import com.macedonga.visor.res.gallery_yesterday
import com.macedonga.visor.ui.stringResource
import platform.Foundation.NSCalendar
import platform.Foundation.NSDate
import platform.Foundation.NSDateComponents
import platform.Foundation.NSDateFormatter
import platform.Foundation.NSDateFormatterNoStyle
import platform.Foundation.NSDateFormatterShortStyle
import platform.Foundation.NSLocale
import platform.Foundation.currentLocale
import platform.Foundation.dateWithTimeIntervalSince1970

// The phone's own words for days and times, from Foundation in the region the phone is set to.

private fun noonOf(date: LocalDate): NSDate {
    val (year, month, day) = date.ymd()
    val parts = NSDateComponents().apply {
        this.year = year.toLong()
        this.month = month.toLong()
        this.day = day.toLong()
        hour = 12
    }
    return NSCalendar.currentCalendar.dateFromComponents(parts) ?: NSDate()
}

private fun formatted(date: NSDate, template: String, exact: Boolean = false): String {
    val formatter = NSDateFormatter()
    formatter.locale = NSLocale.currentLocale
    formatter.dateFormat = if (exact) template else NSDateFormatter.dateFormatFromTemplate(template, 0u, NSLocale.currentLocale) ?: template
    return formatter.stringFromDate(date)
}

private fun String.capitalised(): String = replaceFirstChar { it.titlecase() }

@Composable
internal actual fun dayTitle(date: LocalDate): String {
    val now = today()
    val days = epochDays(date)
    val todays = epochDays(now)
    return when {
        days == todays -> stringResource(Res.string.gallery_today)
        days == todays - 1 -> stringResource(Res.string.gallery_yesterday)
        days > todays - 7 -> formatted(noonOf(date), "EEEE", exact = true)
        date.ymd().year == now.ymd().year -> formatted(noonOf(date), "EEEEdMMMM")
        else -> formatted(noonOf(date), "dMMMMyyyy")
    }.capitalised()
}

@Composable
internal actual fun clockTime(at: Long): String {
    val formatter = NSDateFormatter()
    formatter.dateStyle = NSDateFormatterNoStyle
    formatter.timeStyle = NSDateFormatterShortStyle
    return formatter.stringFromDate(NSDate.dateWithTimeIntervalSince1970(at / 1000.0))
}

@Composable
internal actual fun fullDay(date: LocalDate): String = formatted(noonOf(date), "EEEEdMMMM").capitalised()

@Composable
internal actual fun monthTitle(month: YearMonth): String = formatted(noonOf(month.atDay(1)), "LLLLyyyy").capitalised()

// Foundation counts Sunday 1 to Saturday 7.
@Composable
internal actual fun firstWeekday(): Int = ((NSCalendar.currentCalendar.firstWeekday.toInt() + 5) % 7) + 1

@Composable
internal actual fun weekdayLetter(day: Int): String {
    val formatter = NSDateFormatter()
    formatter.locale = NSLocale.currentLocale
    return formatter.veryShortStandaloneWeekdaySymbols.getOrNull(day % 7) as? String ?: ""
}
