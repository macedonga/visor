package com.macedonga.visor.core.assistant

/** A calendar on the phone that takes new events, and the [account] it is of. */
data class PhoneCalendar(val id: String, val name: String, val account: String)

/**
 * An event to add, from [start] to [end], its times told in [zone] (empty for the phone's). One that is [allDay] runs
 * from the day of [start] to [lastDay].
 */
class NewEvent(
    val title: String, val place: String, val start: Long, val end: Long, val zone: String,
    val allDay: Boolean, val day: LocalDate, val lastDay: LocalDate,
) {
    /** Whether an event called [other] that starts with this one is this one: a question asked twice may word it a little differently. */
    fun isCalled(other: String): Boolean {
        val a = plainWords(title)
        val b = plainWords(other)
        return a == b || a.isNotEmpty() && b.isNotEmpty() && (a in b || b in a)
    }
}

/** What came of adding an event: the calendar it is on, and the name of one that was [already] there instead. */
class Added(val calendar: String, val already: String? = null)

/** Why an event could not be added, in words for the model. */
class NotAdded(val why: String) : Exception(why)

/** The phone's calendars, for new events only: it changes and deletes none. */
interface Datebook {
    /** The calendars that take new events, the one they go to first; empty when Visor may not see them. */
    suspend fun calendars(): List<PhoneCalendar>

    /** New events go to the calendar [id] from now on. */
    fun choose(id: String)

    /** Adds [event], unless it is there already. Throws [NotAdded] when it cannot. */
    suspend fun add(event: NewEvent): Added
}
