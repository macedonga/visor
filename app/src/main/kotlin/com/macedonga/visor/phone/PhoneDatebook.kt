package com.macedonga.visor.phone

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.provider.CalendarContract
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Events
import com.macedonga.visor.core.assistant.Added
import com.macedonga.visor.core.assistant.Datebook
import com.macedonga.visor.core.assistant.NewEvent
import com.macedonga.visor.core.assistant.NotAdded
import com.macedonga.visor.core.assistant.PhoneCalendar
import com.macedonga.visor.log.EventLog
import com.macedonga.visor.ui.allows
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** The phone's calendars as every calendar app on it shows them. An event goes to the wearer's main one unless they chose another. */
@Singleton
class PhoneDatebook @Inject constructor(@ApplicationContext private val context: Context, private val log: EventLog) : Datebook {
    private val prefs = context.getSharedPreferences("datebook", Context.MODE_PRIVATE)
    private val lock = Mutex()

    override suspend fun calendars(): List<PhoneCalendar> = withContext(Dispatchers.IO) {
        if (allowed()) runCatching { writable() }.getOrDefault(emptyList()) else emptyList()
    }

    override fun choose(id: String) = prefs.edit().putString(CHOSEN, id).apply()

    override suspend fun add(event: NewEvent): Added = withContext(Dispatchers.IO) {
        if (!allowed()) throw NotAdded("Visor may not add to the calendar. Tell the wearer to allow Calendar in Visor, Settings > Phone access.")
        // One at a time, so the second of two calls for the same event finds the first one's.
        lock.withLock {
            try {
                val calendar = writable().firstOrNull() ?: throw NotAdded("no calendar on the phone takes new events; the wearer adds an account with a calendar in the phone's settings")
                val there = titlesAt(calendar.id, event).firstOrNull(event::isCalled)
                if (there != null) return@withLock Added(calendar.name, already = there)
                context.contentResolver.insert(Events.CONTENT_URI, values(calendar.id, event)) ?: throw NotAdded("the phone's calendar did not take it")
                log.add("Calendar: an event was added")
                Added(calendar.name)
            } catch (e: NotAdded) {
                throw e
            } catch (e: Exception) {
                log.add("Calendar: an event could not be added: ${e::class.simpleName}")
                throw NotAdded("the phone's calendar could not be written to")
            }
        }
    }

    // Finding the calendar and an event already there reads too.
    private fun allowed() = context.allows(Manifest.permission.READ_CALENDAR) && context.allows(Manifest.permission.WRITE_CALENDAR)

    /** The calendars shown on the phone that take events: the chosen one, then each account's main one, one of an account before the phone's own. */
    private fun writable(): List<PhoneCalendar> {
        val chosen = prefs.getString(CHOSEN, null)
        val found = context.contentResolver.query(
            Calendars.CONTENT_URI,
            arrayOf(Calendars._ID, Calendars.CALENDAR_DISPLAY_NAME, Calendars.ACCOUNT_NAME, Calendars.ACCOUNT_TYPE, Calendars.OWNER_ACCOUNT, Calendars.IS_PRIMARY),
            "${Calendars.CALENDAR_ACCESS_LEVEL} >= ${Calendars.CAL_ACCESS_CONTRIBUTOR} AND ${Calendars.VISIBLE} = 1 AND " +
                "(${Calendars.SYNC_EVENTS} = 1 OR ${Calendars.ACCOUNT_TYPE} = '${CalendarContract.ACCOUNT_TYPE_LOCAL}')",
            null, "${Calendars._ID} ASC",
        )?.use { c ->
            buildList {
                while (c.moveToNext()) {
                    val account = c.getString(2).orEmpty()
                    val rank = when {
                        c.getString(0) == chosen -> 0
                        c.getString(3) == CalendarContract.ACCOUNT_TYPE_LOCAL -> 3
                        c.getInt(5) == 1 || c.getString(4) == account -> 1
                        else -> 2
                    }
                    add(rank to PhoneCalendar(c.getString(0), c.getString(1)?.takeIf { it.isNotBlank() } ?: account, account))
                }
            }
        }.orEmpty()
        return found.sortedBy { it.first }.map { it.second }
    }

    private fun titlesAt(calendar: String, event: NewEvent): List<String> = context.contentResolver.query(
        Events.CONTENT_URI, arrayOf(Events.TITLE),
        "${Events.CALENDAR_ID} = ? AND ${Events.DTSTART} = ? AND ${Events.ALL_DAY} = ? AND ${Events.DELETED} = 0",
        arrayOf(calendar, start(event).toString(), if (event.allDay) "1" else "0"), null,
    )?.use { c -> buildList { while (c.moveToNext()) c.getString(0)?.let(::add) } }.orEmpty()

    private fun values(calendar: String, event: NewEvent) = ContentValues().apply {
        put(Events.CALENDAR_ID, calendar)
        put(Events.TITLE, event.title)
        if (event.place.isNotEmpty()) put(Events.EVENT_LOCATION, event.place)
        put(Events.ALL_DAY, if (event.allDay) 1 else 0)
        put(Events.DTSTART, start(event))
        put(Events.DTEND, if (event.allDay) utc(event.lastDay.plusDays(1)) else event.end)
        put(Events.EVENT_TIMEZONE, if (event.allDay) "UTC" else event.zone.ifEmpty { ZoneId.systemDefault().id })
    }

    private fun start(event: NewEvent): Long = if (event.allDay) utc(event.day) else event.start

    // An all-day event is stored from midnight to midnight in UTC, wherever the phone is.
    private fun utc(day: LocalDate): Long = day.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()

    private companion object {
        const val CHOSEN = "calendar"
    }
}
