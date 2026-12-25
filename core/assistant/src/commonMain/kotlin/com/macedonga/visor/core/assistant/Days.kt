package com.macedonga.visor.core.assistant

import com.macedonga.visor.core.protocol.currentTimeMillis

// The arithmetic of days and times the model leaves to the phone.

private const val NOON = 12 * 60
private const val DAY_MS = 24 * 60 * 60_000L

internal fun today(): LocalDate = dayOf(currentTimeMillis())

/** The day [days] after [day]. Counted from noon, which no change of the clocks moves into another day. */
internal fun dayAfter(day: LocalDate, days: Int): LocalDate = dayOf(epochAt(day, NOON) + days * DAY_MS)

/** Monday 0 to Sunday 6. */
internal fun weekdayOf(day: LocalDate): Int = WEEKDAYS.indexOf(formatTime(epochAt(day, NOON), "EEEE").lowercase())

private val WEEKDAYS = listOf("monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday")

/** How the tools ask for a day, which [dayNamed] reads. */
internal const val DAY_HELP = "today, tomorrow, a weekday in English for the first one after today, +N for N days from today, " +
    "or a date as YYYY-MM-DD."

/** The day the model names with [word], as [DAY_HELP] tells it to; null for anything else. */
internal fun dayNamed(word: String): LocalDate? {
    val w = word.trim().lowercase()
    val weekday = WEEKDAYS.indexOf(w)
    return when {
        w == "today" -> today()
        w == "tomorrow" -> dayAfter(today(), 1)
        weekday >= 0 -> dayAfter(today(), (weekday - weekdayOf(today()) + 6) % 7 + 1)
        w.startsWith("+") -> w.drop(1).toIntOrNull()?.takeIf { it in 0..MAX_AHEAD }?.let { dayAfter(today(), it) }
        else -> runCatching { parseDay(w) }.getOrNull()
    }
}

private const val MAX_AHEAD = 3_660

/** "18:05" in minutes since midnight; null when it is no time of the day. */
internal fun minuteNamed(time: String): Int? {
    val (hour, minute) = TIME.matchEntire(time.trim())?.destructured?.let { (h, m) -> h.toInt() to m.toInt() } ?: return null
    return (hour * 60 + minute).takeIf { hour < 24 && minute < 60 }
}

private val TIME = Regex("""(\d{1,2}):(\d{2})(?::\d{2})?""")

/** The first day from today on with [minute] still to come after [now] that [repeat] falls on, a weekly one on [weekday]. */
internal fun firstDay(repeat: Repeat, weekday: Int, minute: Int, now: Long): LocalDate =
    (0..7).asSequence().map { dayAfter(dayOf(now), it) }.first { day ->
        epochAt(day, minute) > now && when (repeat) {
            Repeat.WEEKDAYS -> weekdayOf(day) < 5
            Repeat.WEEKLY -> weekdayOf(day) == weekday
            Repeat.ONCE, Repeat.DAILY -> true
        }
    }

/** "tomorrow, Saturday 26 December 2026", for the model to say back. */
internal fun dayWords(day: LocalDate): String {
    val date = formatTime(epochAt(day, NOON), "EEEE d MMMM yyyy")
    return when (day) {
        today() -> "today, $date"
        dayAfter(today(), 1) -> "tomorrow, $date"
        else -> date
    }
}

internal fun timeWords(at: Long): String = formatTime(at, "HH:mm")

/** [text] without its accents, capitals, marks and spaces, to tell whether two say the same. */
internal fun plainWords(text: String): String = text.nfd().filter { it.isLetterOrDigit() }.lowercase()

/** A field of a tool's input as text, empty when the model left it out or wrote null. */
internal fun JSONObject.words(name: String): String = if (isNull(name)) "" else optString(name).trim()
