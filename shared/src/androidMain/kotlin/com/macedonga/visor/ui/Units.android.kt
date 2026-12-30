package com.macedonga.visor.ui

import java.time.format.TextStyle
import java.time.DayOfWeek
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.runtime.remember
import android.text.format.DateFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import android.content.Context
import android.text.format.Formatter
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.core.text.util.LocalePreferences
import androidx.core.text.util.LocalePreferences.TemperatureUnit
import java.util.Calendar

/**
 * The phone's own locale, set when the app starts. Units, the week and the country go by it: the language chosen for
 * Visor alone is the default locale too, and it names no region, so plain "en" would mean the United States.
 */
var phoneLocale: () -> Locale = Locale::getDefault

/** [bytes] in the phone's language: "14 MB", "1.2 GB". */
fun sizeWords(context: Context, bytes: Long): String = Formatter.formatShortFileSize(context, bytes)

@Composable
actual fun byteWords(bytes: Long): String = sizeWords(LocalContext.current, bytes)

/** [celsius] in the phone's temperature unit: its regional preference, else what its region uses. */
actual fun temperatureWords(celsius: Double, decimals: Int): String {
    val pattern = "%.${decimals}f"
    return when (LocalePreferences.getTemperatureUnit(phoneLocale())) {
        TemperatureUnit.FAHRENHEIT -> pattern.format(celsius * 9 / 5 + 32) + "°F"
        TemperatureUnit.KELVIN -> pattern.format(celsius + 273.15) + " K"
        else -> pattern.format(celsius) + "°C"
    }
}

actual fun hourOf(millis: Long): Int = Calendar.getInstance().apply { timeInMillis = millis }.get(Calendar.HOUR_OF_DAY)

actual fun timeOfDay(millis: Long): String = SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date(millis))

@Composable
actual fun uses24Hours(): Boolean = DateFormat.is24HourFormat(LocalContext.current)

@Composable
actual fun weekdayNames(): List<String> {
    val locale = LocalConfiguration.current.locales[0]
    return remember(locale) { DayOfWeek.entries.map { it.getDisplayName(TextStyle.SHORT, locale) } }
}
