package com.macedonga.visor.gallery

import android.text.format.DateFormat
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

actual fun dayOf(millis: Long): Long = Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()).toLocalDate().toEpochDay()

actual fun yearOf(date: Long): Int = LocalDate.ofEpochDay(date).year

@Composable
actual fun dayWords(date: Long, skeleton: String): String {
    val locale = LocalConfiguration.current.locales[0]
    val pattern = if (skeleton == WEEKDAY) skeleton else DateFormat.getBestDateTimePattern(locale, skeleton)
    return DateTimeFormatter.ofPattern(pattern, locale).format(LocalDate.ofEpochDay(date)).replaceFirstChar { it.titlecase(locale) }
}

@Composable
actual fun clockTime(at: Long, seconds: Boolean): String {
    val pattern = when {
        DateFormat.is24HourFormat(LocalContext.current) -> if (seconds) "HH:mm:ss" else "HH:mm"
        else -> if (seconds) "h:mm:ss a" else "h:mm a"
    }
    return DateTimeFormatter.ofPattern(pattern, LocalConfiguration.current.locales[0]).format(Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()))
}

@Composable
actual fun fullDate(at: Long): String {
    val locale = LocalConfiguration.current.locales[0]
    return DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL).withLocale(locale)
        .format(Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault())).replaceFirstChar { it.titlecase(locale) }
}

actual fun decimal(value: Double, digits: Int, plain: Boolean): String =
    if (plain) String.format(Locale.ROOT, "%.${digits}f", value) else "%.${digits}f".format(value)
