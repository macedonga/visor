package com.macedonga.visor.metaai

import androidx.compose.runtime.Composable
import com.macedonga.visor.core.assistant.LocalDate
import com.macedonga.visor.core.assistant.dayOf
import com.macedonga.visor.core.assistant.parseDay
import com.macedonga.visor.ui.nowMillis

// The diary's days by their text ("2026-12-21"), counted in days since 1970-01-01 by the Gregorian calendar.

/** A day's year, month (1 to 12) and day of the month. */
internal data class Ymd(val year: Int, val month: Int, val day: Int)

internal fun LocalDate.ymd(): Ymd = toString().split('-').let { Ymd(it[0].toInt(), it[1].toInt(), it[2].toInt()) }

internal fun today(): LocalDate = dayOf(nowMillis())

internal fun epochDays(date: LocalDate): Long = date.ymd().let { epochDays(it.year, it.month, it.day) }

// Howard Hinnant's days_from_civil.
private fun epochDays(year: Int, month: Int, day: Int): Long {
    val y = (if (month <= 2) year - 1 else year).toLong()
    val era = (if (y >= 0) y else y - 399) / 400
    val yoe = y - era * 400
    val mp = (month + 9) % 12
    val doy = (153 * mp + 2) / 5 + day - 1
    val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
    return era * 146097 + doe - 719468
}

/** The day [days] after 1970-01-01. */
internal fun dayAt(days: Long): LocalDate {
    val z = days + 719468
    val era = (if (z >= 0) z else z - 146096) / 146097
    val doe = z - era * 146097
    val yoe = (doe - doe / 1460 + doe / 36524 - doe / 146096) / 365
    val doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
    val mp = (5 * doy + 2) / 153
    val d = (doy - (153 * mp + 2) / 5 + 1).toInt()
    val m = (if (mp < 10) mp + 3 else mp - 9).toInt()
    val y = (yoe + era * 400 + if (m <= 2) 1 else 0).toInt()
    return dateOf(y, m, d)
}

internal fun dateOf(year: Int, month: Int, day: Int): LocalDate =
    parseDay("${year.toString().padStart(4, '0')}-${month.toString().padStart(2, '0')}-${day.toString().padStart(2, '0')}")

/** Monday 1 to Sunday 7. */
internal fun weekdayOf(date: LocalDate): Int = ((epochDays(date) + 3).mod(7)) + 1

/** A month of a year. */
internal data class YearMonth(val year: Int, val month: Int) : Comparable<YearMonth> {
    val length: Int
        get() = when (month) {
            2 -> if (year % 4 == 0 && (year % 100 != 0 || year % 400 == 0)) 29 else 28
            4, 6, 9, 11 -> 30
            else -> 31
        }

    fun atDay(day: Int): LocalDate = dateOf(year, month, day)

    fun plus(months: Int): YearMonth {
        val n = year * 12 + (month - 1) + months
        return YearMonth(n.floorDiv(12), n.mod(12) + 1)
    }

    override fun compareTo(other: YearMonth): Int = compareValuesBy(this, other, { it.year }, { it.month })

    companion object {
        fun of(date: LocalDate): YearMonth = date.ymd().let { YearMonth(it.year, it.month) }
    }
}

/** "Today", "Yesterday", a weekday within the week, a date within the year, a full date before it. */
@Composable
internal expect fun dayTitle(date: LocalDate): String

/** The time of day, in the phone's 12 or 24 hours. */
@Composable
internal expect fun clockTime(at: Long): String

/** The weekday with its date, "Monday 21 December", in the phone's own order. */
@Composable
internal expect fun fullDay(date: LocalDate): String

/** "December 2026". */
@Composable
internal expect fun monthTitle(month: YearMonth): String

/** The day a week starts on where the phone is, Monday 1 to Sunday 7. */
@Composable
internal expect fun firstWeekday(): Int

/** A weekday's narrowest name, Monday 1 to Sunday 7. */
@Composable
internal expect fun weekdayLetter(day: Int): String
