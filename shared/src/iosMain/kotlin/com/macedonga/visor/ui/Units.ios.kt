package com.macedonga.visor.ui

import platform.Foundation.currentLocale
import platform.Foundation.NSDateFormatter
import platform.Foundation.NSLocale
import androidx.compose.runtime.Composable
import kotlin.math.abs
import platform.Foundation.NSCalendar
import platform.Foundation.NSMeasurementFormatterUnitOptionsProvidedUnit
import platform.Foundation.NSNumberFormatterRoundHalfUp
import platform.Foundation.NSUnitInformationStorage
import platform.Foundation.NSCalendarUnitHour
import platform.Foundation.NSDate
import platform.Foundation.NSMeasurement
import platform.Foundation.NSMeasurementFormatter
import platform.Foundation.NSUnitTemperature
import platform.Foundation.dateWithTimeIntervalSince1970

// As Android's short file size: units of 1000, the next one past 900, two decimals under 1, one under 10, else none.
@Composable
actual fun byteWords(bytes: Long): String {
    var value = abs(bytes).toDouble()
    var unit = 0
    while (value > 900 && unit < SIZE_UNITS.lastIndex) {
        value /= 1000
        unit++
    }
    val decimals = when {
        unit == 0 || value >= 10 -> 0
        value < 1 -> 2
        else -> 1
    }
    val formatter = NSMeasurementFormatter()
    formatter.unitOptions = NSMeasurementFormatterUnitOptionsProvidedUnit
    formatter.numberFormatter.maximumFractionDigits = decimals.toULong()
    formatter.numberFormatter.minimumFractionDigits = decimals.toULong()
    formatter.numberFormatter.roundingMode = NSNumberFormatterRoundHalfUp
    val words = formatter.stringFromMeasurement(NSMeasurement(value, SIZE_UNITS[unit]))
    return if (bytes < 0) "-$words" else words
}

private val SIZE_UNITS = listOf(
    NSUnitInformationStorage.bytes, NSUnitInformationStorage.kilobytes, NSUnitInformationStorage.megabytes,
    NSUnitInformationStorage.gigabytes, NSUnitInformationStorage.terabytes, NSUnitInformationStorage.petabytes,
)

// The formatter turns Celsius into the unit the iPhone is set to.
actual fun temperatureWords(celsius: Double, decimals: Int): String {
    val formatter = NSMeasurementFormatter()
    formatter.numberFormatter.maximumFractionDigits = decimals.toULong()
    formatter.numberFormatter.minimumFractionDigits = decimals.toULong()
    return formatter.stringFromMeasurement(NSMeasurement(celsius, NSUnitTemperature.celsius))
}

actual fun hourOf(millis: Long): Int =
    NSCalendar.currentCalendar.component(NSCalendarUnitHour, NSDate.dateWithTimeIntervalSince1970(millis / 1000.0)).toInt()

actual fun timeOfDay(millis: Long): String = NSDateFormatter().apply {
    dateFormat = "HH:mm:ss.SSS"
    locale = NSLocale("en_US_POSIX")
}.stringFromDate(NSDate.dateWithTimeIntervalSince1970(millis / 1000.0))

@Composable
actual fun uses24Hours(): Boolean = NSDateFormatter.dateFormatFromTemplate("j", 0u, NSLocale.currentLocale)?.contains("a") != true

// The calendar's week starts on Sunday.
@Composable
actual fun weekdayNames(): List<String> = NSCalendar.currentCalendar.shortWeekdaySymbols.filterIsInstance<String>().let { it.drop(1) + it.take(1) }
