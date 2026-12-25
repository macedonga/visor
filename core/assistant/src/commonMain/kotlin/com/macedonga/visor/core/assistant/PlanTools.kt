package com.macedonga.visor.core.assistant

import com.macedonga.visor.core.assistant.HandsetTools.Companion.prop
import com.macedonga.visor.core.assistant.HandsetTools.Companion.schema
import com.macedonga.visor.core.assistant.HandsetTools.Companion.text
import com.macedonga.visor.core.assistant.mcp.ToolAction
import com.macedonga.visor.core.assistant.mcp.ToolResult
import com.macedonga.visor.core.protocol.currentTimeMillis

/** What [PlanTools] did that is right only with its day and time, so the answer that says them is spoken. */
internal val SAID_BACK = setOf("set_reminder", "add_event")

/**
 * The wearer's [reminders] and new events in their [datebook] as tools for the model. It says a day and a time as the
 * wearer did; which date that is, and whether it is still to come, is worked out here and said back.
 */
internal class PlanTools(private val reminders: Reminders?, private val datebook: Datebook?) {

    val tools: List<Triple<String, String, JSONObject>> = listOfNotNull(
        reminders?.let {
            Triple(
                "set_reminder",
                "Set a reminder that rings on the wearer's phone, or change one. Give the time of day or in_minutes. When the wearer " +
                    "said no time, or it could be morning or evening, do not guess: ask, then call this. The result says the day " +
                    "and time it rings: say them back.",
                schema(
                    "text" to text("What to remind of, in the wearer's words and language, without the time."),
                    "day" to text("The day the wearer said: $DAY_HELP Leave it out when they said none."),
                    "time" to text("The time of day as HH:MM on 24 hours, only when the wearer said one."),
                    "in_minutes" to prop("integer", "In how many minutes, when the wearer said so, such as in half an hour: 30. Then no day and no time."),
                    "repeat" to text("How often: once unless the wearer asked for more. It starts at the next such time. No later start and no other way of repeating is possible.", *REPEATS),
                    "id" to text("Only to change a reminder: its id, as reminders lists it. Leave out what stays as it is."),
                ),
            )
        },
        reminders?.let { Triple("reminders", "The wearer's reminders, with the id of each and when it rings.", schema()) },
        reminders?.let {
            Triple(
                "delete_reminder",
                "Delete one of the wearer's reminders, or stop one that repeats. When several fit what the wearer said, ask which.",
                schema("id" to text("Its id, as reminders lists it."), required = listOf("id")),
            )
        },
        datebook?.let {
            Triple(
                "add_event",
                "Add a new event to the wearer's calendar. It cannot change or delete events, or add one that repeats. When the " +
                    "wearer said no day, or no time and it does not last all day, or the time could be morning or evening, do not " +
                    "guess: ask, then call this once. The result says the day and time: say them back.",
                schema(
                    "title" to text("The event's name, in the wearer's words and language."),
                    "day" to text("The day it starts: $DAY_HELP"),
                    "time" to text("When it starts, as HH:MM on 24 hours. Leave it out for an event that lasts all day."),
                    "end" to text("When it ends, as HH:MM on 24 hours, only when the wearer said it."),
                    "minutes" to prop("integer", "How long it lasts, only when the wearer said it. One hour otherwise."),
                    "all_day" to prop("boolean", "True when it lasts all day, such as a birthday or a holiday."),
                    "days" to prop("integer", "For how many days, when it lasts all day for more than one."),
                    "place" to text("Where it is, only when the wearer said it."),
                    "zone" to text("The time zone of the time, such as Europe/Rome, only when the wearer gave the time of another place."),
                    required = listOf("title", "day"),
                ),
            )
        },
    )

    val prompt = (if (reminders == null) "" else " set_reminder, reminders and delete_reminder keep the wearer's reminders.") +
        (if (datebook == null) "" else " add_event puts an event on the wearer's calendar.")

    /** Runs [name] when it is one of these tools, as [HandsetTools.run]. */
    suspend fun run(name: String, input: JSONObject): Pair<ToolResult, ToolAction?>? = when (name) {
        "set_reminder" -> reminders?.let { set(it, input) }
        "reminders" -> reminders?.let { told(listed(it)) }
        "delete_reminder" -> reminders?.let { delete(it, input.words("id")) }
        "add_event" -> datebook?.let { add(it, input) }
        else -> null
    }

    private suspend fun set(reminders: Reminders, input: JSONObject): Pair<ToolResult, ToolAction?> {
        reminders.check()
        val id = input.words("id")
        val old = reminders.list.value.firstOrNull { it.id == id }
        if (id.isNotEmpty() && old == null) return told("Nothing was changed: no reminder has the id $id. Leave id out for a new one. ${listed(reminders)}")
        val text = input.words("text").ifEmpty { old?.text.orEmpty() }
        if (text.isEmpty()) return told("Nothing was set. Ask the wearer what to remind them of.")
        val reminder = try {
            timed(input, old, Reminder(old?.id ?: Reminders.newId(), text))
        } catch (missing: NotSet) {
            return told("Nothing was set. ${missing.why}")
        }
        val kept = reminders.keep(reminder)
            ?: return told("Nothing was set: the wearer has too many reminders. Ask which one to delete.")
        val trouble = reminders.trouble()?.let { " But the wearer would not hear it: $it" }.orEmpty()
        val done = if (old == null) "Set" else "Changed"
        return ToolResult("$done, id ${kept.id}: \"${kept.text}\", ${whenWords(kept)}. Say the day and the time to the wearer.$trouble", false) to
            ToolAction("", "Reminder · ${kept.text}", true, kind = "set_reminder", subject = kept.text)
    }

    /** [new] with when it rings: what [input] says, and what [old] has where it says nothing. */
    private fun timed(input: JSONObject, old: Reminder?, new: Reminder): Reminder {
        val now = currentTimeMillis()
        val word = input.words("repeat").lowercase()
        val repeat = when (word) {
            "" -> old?.repeat ?: Repeat.ONCE
            else -> Repeat.entries.firstOrNull { it.name.lowercase() == word }
                ?: throw NotSet("A reminder repeats daily, on weekdays or weekly. Ask the wearer which of these to use.")
        }
        val dayWord = input.words("day")
        val timeWord = input.words("time")
        val soon = input.optInt("in_minutes", 0)
        if (old?.next != null && repeat == old.repeat && dayWord.isEmpty() && timeWord.isEmpty() && soon <= 0) return old.copy(text = new.text)

        if (soon > 0) {
            val at = now + soon.coerceAtMost(YEAR_MIN) * 60_000L
            if (repeat == Repeat.ONCE) return new.copy(at = at)
            val minute = checkNotNull(minuteNamed(timeWords(at)))
            return new.copy(repeat = repeat, day = firstDay(repeat, weekdayOf(dayOf(at)), minute, now), minute = minute)
        }
        val before = old?.let { it.clock ?: it.at }
        val minute = when {
            timeWord.isNotEmpty() -> minuteNamed(timeWord) ?: throw NotSet("\"$timeWord\" is no time of the day as HH:MM.")
            before != null -> checkNotNull(minuteNamed(timeWords(before)))
            else -> throw NotSet("Ask the wearer at what time.")
        }
        val named = if (dayWord.isEmpty()) before?.let(::dayOf) else dayNamed(dayWord) ?: throw NotSet("\"$dayWord\" is no day. Give $DAY_HELP")
        val day = when {
            repeat == Repeat.WEEKLY && named == null -> throw NotSet("Ask the wearer on which day of the week.")
            repeat != Repeat.ONCE -> firstDay(repeat, weekdayOf(named ?: today()), minute, now)
            else -> named ?: firstDay(Repeat.ONCE, 0, minute, now)
        }
        if (epochAt(day, minute) <= now) throw NotSet("${dayWords(day).capital()} at ${timeWords(epochAt(day, minute))} is past. Ask the wearer when they mean.")
        return new.copy(repeat = repeat, day = day, minute = minute)
    }

    private fun delete(reminders: Reminders, id: String): Pair<ToolResult, ToolAction?> {
        val gone = reminders.remove(id) ?: return told("Nothing was deleted: no reminder has the id \"$id\". ${listed(reminders)}")
        return ToolResult("Deleted: \"${gone.text}\".", false) to
            ToolAction("", "Reminder deleted · ${gone.text}", true, kind = "delete_reminder", subject = gone.text)
    }

    private fun listed(reminders: Reminders): String {
        reminders.check()
        val all = reminders.list.value.sortedBy { it.next ?: 0 }
        if (all.isEmpty()) return "The wearer has no reminders."
        return "The wearer's reminders:\n" + all.joinToString("\n") { "id ${it.id}: \"${it.text}\", ${whenWords(it)}" }
    }

    private fun whenWords(r: Reminder): String {
        val next = r.next ?: return "it rang ${moment(r.rang)}"
        val time = timeWords(r.clock ?: next)
        return when (r.repeat) {
            Repeat.ONCE -> moment(next)
            Repeat.DAILY -> "every day at $time, next ${moment(next)}"
            Repeat.WEEKDAYS -> "Monday to Friday at $time, next ${moment(next)}"
            Repeat.WEEKLY -> "every week at $time, next ${moment(next)}"
        }
    }

    private suspend fun add(datebook: Datebook, input: JSONObject): Pair<ToolResult, ToolAction?> {
        val title = input.words("title")
        if (title.isEmpty()) return told("Nothing was added. Ask the wearer what the event is.")
        val event = try {
            event(input, title)
        } catch (missing: NotSet) {
            return told("Nothing was added. ${missing.why}")
        }
        val added = try {
            datebook.add(event)
        } catch (e: NotAdded) {
            return ToolResult("The event was not added: ${e.why}", true) to ToolAction("", "Event · $title", false, kind = "add_event", subject = title)
        }
        val there = if (event.zone.isEmpty()) "" else " by the wearer's own clock"
        if (added.already != null) {
            val start = if (event.allDay) dayWords(event.day) else moment(event.start)
            return told("Nothing was added: \"${added.already}\" is already on the calendar ${added.calendar}, $start$there.")
        }
        val span = when {
            event.allDay && event.day == event.lastDay -> "${dayWords(event.day)}, all day"
            event.allDay -> "from ${dayWords(event.day)} to ${dayWords(event.lastDay)}, all day"
            else -> "${moment(event.start)} to ${if (dayOf(event.end) == dayOf(event.start)) timeWords(event.end) else moment(event.end)}"
        }
        return ToolResult("Added to the calendar ${added.calendar}: \"$title\", $span$there. Say the day and the time to the wearer.", false) to
            ToolAction("", "Event · $title", true, kind = "add_event", subject = title)
    }

    private fun event(input: JSONObject, title: String): NewEvent {
        val dayWord = input.words("day")
        if (dayWord.isEmpty()) throw NotSet("Ask the wearer on which day.")
        val day = dayNamed(dayWord) ?: throw NotSet("\"$dayWord\" is no day. Give $DAY_HELP")
        val place = input.words("place")
        if (input.optBoolean("all_day")) {
            val last = dayAfter(day, input.optInt("days", 1).coerceIn(1, 366) - 1)
            if (epochAt(last, LAST_MINUTE) < currentTimeMillis()) throw NotSet("${dayWords(day).capital()} is past. Ask the wearer when they mean.")
            return NewEvent(title, place, epochAt(day, 0), epochAt(last, LAST_MINUTE), "", true, day, last)
        }
        val timeWord = input.words("time")
        if (timeWord.isEmpty()) throw NotSet("Ask the wearer at what time, or whether it lasts all day.")
        val minute = minuteNamed(timeWord) ?: throw NotSet("\"$timeWord\" is no time of the day as HH:MM.")
        val zone = input.words("zone")
        val start = runCatching { epochAt(day, minute, zone) }.getOrNull() ?: throw NotSet("\"$zone\" is no time zone. Give a name such as Europe/Rome.")
        if (start <= currentTimeMillis()) throw NotSet("${moment(start).capital()} is past. Ask the wearer when they mean.")
        val endWord = input.words("end")
        val end = if (endWord.isEmpty()) {
            start + input.optInt("minutes", 0).let { if (it > 0) it.coerceAtMost(YEAR_MIN) else 60 } * 60_000L
        } else {
            val until = minuteNamed(endWord) ?: throw NotSet("\"$endWord\" is no time of the day as HH:MM.")
            epochAt(if (until > minute) day else dayAfter(day, 1), until, zone)
        }
        return NewEvent(title, place, start, end, zone, false, day, day)
    }

    /** What is missing before anything can be set, in words for the model. */
    private class NotSet(val why: String) : Exception(why)

    /** Nothing was done: what the model is told instead, and no line in the diary. */
    private fun told(text: String): Pair<ToolResult, ToolAction?> = ToolResult(text, false) to null

    private fun moment(at: Long): String = "${dayWords(dayOf(at))} at ${timeWords(at)}"

    private fun String.capital(): String = replaceFirstChar(Char::uppercaseChar)

    private companion object {
        val REPEATS = Repeat.entries.map { it.name.lowercase() }.toTypedArray()
        const val YEAR_MIN = 366 * 24 * 60
        const val LAST_MINUTE = 23 * 60 + 59
    }
}
