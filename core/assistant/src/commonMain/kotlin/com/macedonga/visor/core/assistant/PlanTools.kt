package com.macedonga.visor.core.assistant

import com.macedonga.visor.core.assistant.HandsetTools.Companion.prop
import com.macedonga.visor.core.assistant.HandsetTools.Companion.schema
import com.macedonga.visor.core.assistant.HandsetTools.Companion.text
import com.macedonga.visor.core.assistant.mcp.ToolAction
import com.macedonga.visor.core.assistant.mcp.ToolResult
import com.macedonga.visor.core.protocol.currentTimeMillis

/** What [PlanTools] did that is right only with its day and time, so the answer that says them is spoken. */
internal val SAID_BACK = setOf("set_reminder")

/**
 * The wearer's [reminders] as tools for the model. It says a day and a time as the wearer did; which date that is, and
 * whether it is still to come, is worked out here and said back.
 */
internal class PlanTools(private val reminders: Reminders?) {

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
    )

    val prompt = if (reminders == null) "" else " set_reminder, reminders and delete_reminder keep the wearer's reminders."

    /** Runs [name] when it is one of these tools, as [HandsetTools.run]. */
    suspend fun run(name: String, input: JSONObject): Pair<ToolResult, ToolAction?>? = when (name) {
        "set_reminder" -> reminders?.let { set(it, input) }
        "reminders" -> reminders?.let { told(listed(it)) }
        "delete_reminder" -> reminders?.let { delete(it, input.words("id")) }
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

    /** What is missing before anything can be set, in words for the model. */
    private class NotSet(val why: String) : Exception(why)

    /** Nothing was done: what the model is told instead, and no line in the diary. */
    private fun told(text: String): Pair<ToolResult, ToolAction?> = ToolResult(text, false) to null

    private fun moment(at: Long): String = "${dayWords(dayOf(at))} at ${timeWords(at)}"

    private fun String.capital(): String = replaceFirstChar(Char::uppercaseChar)

    private companion object {
        val REPEATS = Repeat.entries.map { it.name.lowercase() }.toTypedArray()
        const val YEAR_MIN = 366 * 24 * 60
    }
}
