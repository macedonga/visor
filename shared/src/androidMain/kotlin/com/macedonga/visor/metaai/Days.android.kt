package com.macedonga.visor.metaai

import android.text.format.DateFormat
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import com.macedonga.visor.core.assistant.LocalDate
import com.macedonga.visor.res.Res
import com.macedonga.visor.res.gallery_today
import com.macedonga.visor.res.gallery_yesterday
import com.macedonga.visor.ui.phoneLocale
import com.macedonga.visor.ui.stringResource
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.time.temporal.WeekFields

@Composable
internal actual fun dayTitle(date: LocalDate): String {
    val locale = LocalConfiguration.current.locales[0]
    val today = LocalDate.now()
    val text = when {
        date == today -> stringResource(Res.string.gallery_today)
        date == today.minusDays(1) -> stringResource(Res.string.gallery_yesterday)
        date.isAfter(today.minusDays(7)) -> DateTimeFormatter.ofPattern("EEEE", locale).format(date)
        date.year == today.year -> DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale, "EEEEdMMMM"), locale).format(date)
        else -> DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale, "dMMMMyyyy"), locale).format(date)
    }
    return text.replaceFirstChar { it.titlecase(locale) }
}

@Composable
internal actual fun clockTime(at: Long): String {
    val pattern = if (DateFormat.is24HourFormat(LocalContext.current)) "HH:mm" else "h:mm a"
    return DateTimeFormatter.ofPattern(pattern, LocalConfiguration.current.locales[0]).format(Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()))
}

@Composable
internal actual fun fullDay(date: LocalDate): String {
    val locale = LocalConfiguration.current.locales[0]
    return DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale, "EEEEdMMMM"), locale).format(date).replaceFirstChar { it.titlecase(locale) }
}

@Composable
internal actual fun monthTitle(month: YearMonth): String {
    val locale = LocalConfiguration.current.locales[0]
    return DateTimeFormatter.ofPattern("LLLL yyyy", locale).format(java.time.YearMonth.of(month.year, month.month)).replaceFirstChar { it.titlecase(locale) }
}

@Composable
internal actual fun firstWeekday(): Int = WeekFields.of(phoneLocale()).firstDayOfWeek.value

@Composable
internal actual fun weekdayLetter(day: Int): String = DayOfWeek.of(day).getDisplayName(TextStyle.NARROW, LocalConfiguration.current.locales[0])
