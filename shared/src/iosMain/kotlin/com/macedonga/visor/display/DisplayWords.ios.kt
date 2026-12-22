package com.macedonga.visor.display

import platform.Foundation.NSCalendar
import platform.Foundation.NSDate
import platform.Foundation.NSDateFormatter
import platform.Foundation.NSDateFormatterMediumStyle
import platform.Foundation.NSDateFormatterNoStyle
import platform.Foundation.NSDateFormatterShortStyle
import platform.Foundation.NSLocale
import platform.Foundation.NSNumber
import platform.Foundation.NSNumberFormatter
import platform.Foundation.NSNumberFormatterDecimalStyle
import platform.Foundation.currentLocale
import platform.Foundation.dateWithTimeIntervalSince1970
import platform.Foundation.localizedStringForLanguageCode

internal actual fun numberWords(value: Double, decimals: Int): String {
    val formatter = NSNumberFormatter()
    formatter.numberStyle = NSNumberFormatterDecimalStyle
    formatter.maximumFractionDigits = decimals.toULong()
    return formatter.stringFromNumber(NSNumber(value)) ?: value.toString()
}

internal actual fun sameDayTimeWords(then: Long, now: Long): String {
    val date = NSDate.dateWithTimeIntervalSince1970(then / 1000.0)
    val sameDay = NSCalendar.currentCalendar.isDate(date, inSameDayAsDate = NSDate.dateWithTimeIntervalSince1970(now / 1000.0))
    val formatter = NSDateFormatter()
    formatter.dateStyle = if (sameDay) NSDateFormatterNoStyle else NSDateFormatterMediumStyle
    formatter.timeStyle = if (sameDay) NSDateFormatterShortStyle else NSDateFormatterNoStyle
    return formatter.stringFromDate(date)
}

internal actual fun clockWords(millis: Long): String {
    val formatter = NSDateFormatter()
    formatter.dateFormat = "HH:mm"
    return formatter.stringFromDate(NSDate.dateWithTimeIntervalSince1970(millis / 1000.0))
}

internal actual fun languageName(code: String): String =
    (NSLocale.currentLocale.localizedStringForLanguageCode(code) ?: code).replaceFirstChar { it.titlecase() }
