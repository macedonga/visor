package com.macedonga.visor.core.assistant

import com.macedonga.visor.core.protocol.currentTimeMillis
import kotlin.math.abs
import kotlin.uuid.Uuid
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** How often a [Reminder] comes back; [WEEKDAYS] is Monday to Friday. */
enum class Repeat { ONCE, DAILY, WEEKDAYS, WEEKLY }

/**
 * Something the wearer asked to be reminded of. It rings at [minute] of [day] by the clock wherever the phone is, and at
 * the fixed moment [at] for "in 20 minutes" and after a snooze. With neither it rang at [rang] and waits to be done with.
 */
data class Reminder(
    val id: String,
    val text: String,
    val repeat: Repeat = Repeat.ONCE,
    val day: LocalDate? = null,
    val minute: Int = 0,
    val at: Long? = null,
    val rang: Long = 0,
) {
    /** When it rings next; null when it has rung. */
    val next: Long? get() = listOfNotNull(at, clock).minOrNull()

    /** When its own day and time come, without a snooze. */
    val clock: Long? get() = day?.let { epochAt(it, minute) }
}

/** The phone's alarms and notifications, which [Reminders] ring through. */
interface ReminderBell {
    /** Sets the phone to ring each of [kept] at its [Reminder.next], and nothing else. */
    fun arm(kept: List<Reminder>)

    /** [reminder] was due at [due], now or while the phone was off. */
    fun ring(reminder: Reminder, due: Long)

    /** Takes the notification of the reminder [id] away. */
    fun quiet(id: String)

    /** Why the wearer would not hear a reminder, in words for the model; null when they would. */
    suspend fun trouble(): String?
}

/** The wearer's reminders, kept in [prefs] and rung through [bell]. */
class Reminders(private val prefs: Prefs, private val bell: ReminderBell) {
    private val lock = Any()
    private val _list = MutableStateFlow(load())
    val list: StateFlow<List<Reminder>> = _list.asStateFlow()

    /**
     * Rings what is due and sets the phone's alarms for the rest: when an alarm goes off, as Visor starts, and when the
     * phone's clock or time zone changes.
     */
    fun check() = change { list ->
        val now = currentTimeMillis()
        list.mapNotNull { r ->
            val due = r.next
            when {
                due == null -> r.takeIf { now - r.rang < KEPT_MS }
                due <= now -> rung(r, now).also { bell.ring(it, due) }
                // It rang by a clock that ran ahead and has been put right: its next day counts from today again.
                r.day != null && r.repeat != Repeat.ONCE && r.rang - now > AHEAD_MS ->
                    r.copy(day = firstDay(r.repeat, weekdayOf(r.day), r.minute, now), rang = 0)
                else -> r
            }
        }
    }

    /**
     * Keeps [reminder] in place of the one with its id, or of the same words due at the same time, which a question
     * asked twice would add again. The one kept; null when there are too many.
     */
    fun keep(reminder: Reminder): Reminder? {
        var kept: Reminder? = null
        change { list ->
            val old = list.firstOrNull { it.id == reminder.id } ?: list.firstOrNull { same(it, reminder) }
            if (old == null && list.size >= MAX) return@change list
            val new = reminder.copy(id = old?.id ?: reminder.id).also { kept = it }
            if (old != null && old.next == null) bell.quiet(old.id)
            list.filterNot { it.id == new.id } + new
        }
        return kept
    }

    fun remove(id: String): Reminder? {
        val gone = _list.value.firstOrNull { it.id == id } ?: return null
        change { list -> list.filterNot { it.id == id } }
        bell.quiet(id)
        return gone
    }

    /** The wearer saw it: one that does not ring again is gone. */
    fun done(id: String) {
        change { list -> list.filterNot { it.id == id && it.next == null } }
        bell.quiet(id)
    }

    /** Rings [id] again in [SNOOZE_MIN] minutes, with the [text] its notification showed should it be gone from the list. */
    fun snooze(id: String, text: String) {
        val at = currentTimeMillis() + SNOOZE_MIN * 60_000L
        change { list ->
            val old = list.firstOrNull { it.id == id } ?: Reminder(id, text)
            list.filterNot { it.id == id } + old.copy(at = at)
        }
        bell.quiet(id)
    }

    /** Why the wearer would not hear a reminder; null when they would. */
    suspend fun trouble(): String? = bell.trouble()

    private fun rung(r: Reminder, now: Long): Reminder {
        val clock = r.clock
        return r.copy(
            at = r.at?.takeIf { it > now },
            day = if (r.day == null || clock == null || clock > now) r.day
            else if (r.repeat == Repeat.ONCE) null
            else firstDay(r.repeat, weekdayOf(r.day), r.minute, now),
            rang = now,
        )
    }

    private fun same(a: Reminder, b: Reminder): Boolean {
        val one = a.next ?: return false
        val other = b.next ?: return false
        return a.repeat == b.repeat && plainWords(a.text) == plainWords(b.text) && abs(one - other) < SAME_MS
    }

    private fun change(edit: (List<Reminder>) -> List<Reminder>) = synchronized(lock) {
        val next = edit(_list.value)
        if (next != _list.value) {
            _list.value = next
            save(next)
        }
        bell.arm(next)
    }

    private fun save(list: List<Reminder>) {
        val all = JSONArray()
        for (r in list) {
            all.put(
                JSONObject().put("id", r.id).put("text", r.text).put("repeat", r.repeat.name).put("day", r.day?.toString().orEmpty())
                    .put("minute", r.minute).put("at", r.at ?: 0L).put("rang", r.rang),
            )
        }
        prefs.edit().putString(KEY, all.toString()).apply()
    }

    private fun load(): List<Reminder> = runCatching { JSONArray(prefs.getString(KEY, null) ?: "[]").objects() }.getOrDefault(emptyList())
        .mapNotNull { o ->
            runCatching {
                Reminder(
                    o.getString("id"), o.getString("text"), Repeat.valueOf(o.getString("repeat")),
                    o.optString("day").takeIf { it.isNotEmpty() }?.let(::parseDay), o.optInt("minute"),
                    o.optLong("at").takeIf { it > 0 }, o.optLong("rang"),
                )
            }.getOrNull()
        }

    companion object {
        const val SNOOZE_MIN = 10

        /** What a new reminder is called. */
        fun newId(): String = "r" + Uuid.random().toString().take(6)

        private const val KEY = "list"
        private const val MAX = 50
        // One that rang stays this long for the wearer to say what to do with it.
        private const val KEPT_MS = 24 * 60 * 60_000L
        private const val AHEAD_MS = 60 * 60_000L
        private const val SAME_MS = 2 * 60_000L
    }
}
