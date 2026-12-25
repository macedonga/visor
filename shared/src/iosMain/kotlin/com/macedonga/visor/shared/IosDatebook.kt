@file:OptIn(ExperimentalForeignApi::class)

package com.macedonga.visor.shared

import com.macedonga.visor.core.assistant.Added
import com.macedonga.visor.core.assistant.Datebook
import com.macedonga.visor.core.assistant.NewEvent
import com.macedonga.visor.core.assistant.NotAdded
import com.macedonga.visor.core.assistant.PhoneCalendar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCObjectVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.value
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import platform.EventKit.EKAuthorizationStatusFullAccess
import platform.EventKit.EKCalendar
import platform.EventKit.EKEntityType
import platform.EventKit.EKEvent
import platform.EventKit.EKEventStore
import platform.EventKit.EKSpan
import platform.Foundation.NSDate
import platform.Foundation.NSError
import platform.Foundation.NSTimeZone
import platform.Foundation.NSUserDefaults
import platform.Foundation.dateWithTimeIntervalSince1970
import platform.Foundation.defaultTimeZone
import platform.Foundation.timeIntervalSince1970
import platform.Foundation.timeZoneWithName

/** The iPhone's calendars. An event goes to the one the iPhone's own Calendar settings name for new events, unless the wearer chose another. */
internal class IosDatebook(private val log: (String) -> Unit) : Datebook {
    private val defaults = NSUserDefaults.standardUserDefaults
    private val lock = Mutex()

    override suspend fun calendars(): List<PhoneCalendar> = withContext(Dispatchers.Default) {
        if (!allowed()) emptyList()
        else writable(EKEventStore()).map { PhoneCalendar(it.calendarIdentifier, it.title, it.source?.title.orEmpty()) }
    }

    override fun choose(id: String) = defaults.setObject(id, CHOSEN)

    override suspend fun add(event: NewEvent): Added = withContext(Dispatchers.Default) {
        if (!allowed()) throw NotAdded("Visor may not add to the calendar. Tell the wearer to allow Calendar in Visor, Settings > Phone access.")
        // One at a time, so the second of two calls for the same event finds the first one's.
        lock.withLock {
            val store = EKEventStore()
            val calendar = writable(store).firstOrNull() ?: throw NotAdded("no calendar on the phone takes new events; the wearer adds an account with a calendar in the phone's settings")
            val start = NSDate.dateWithTimeIntervalSince1970(event.start / 1000.0)
            val end = NSDate.dateWithTimeIntervalSince1970(event.end / 1000.0)
            val there = store.eventsMatchingPredicate(store.predicateForEventsWithStartDate(start, end, listOf(calendar)))
                .mapNotNull { it as? EKEvent }
                .filter { it.allDay == event.allDay && it.startDate?.timeIntervalSince1970?.toLong() == event.start / 1000 }
                .firstNotNullOfOrNull { e -> e.title?.takeIf(event::isCalled) }
            if (there != null) return@withLock Added(calendar.title, already = there)
            val new = EKEvent.eventWithEventStore(store).apply {
                setTitle(event.title)
                if (event.place.isNotEmpty()) setLocation(event.place)
                setStartDate(start)
                setEndDate(end)
                setAllDay(event.allDay)
                if (!event.allDay) setTimeZone(event.zone.takeIf { it.isNotEmpty() }?.let { NSTimeZone.timeZoneWithName(it) } ?: NSTimeZone.defaultTimeZone)
                setCalendar(calendar)
            }
            val problem = memScoped {
                val error = alloc<ObjCObjectVar<NSError?>>()
                if (store.saveEvent(new, EKSpan.EKSpanThisEvent, error.ptr)) null else error.value?.localizedDescription ?: "the iPhone's calendar did not take it"
            }
            if (problem != null) {
                log("Calendar: an event could not be added: $problem")
                throw NotAdded(problem)
            }
            log("Calendar: an event was added")
            Added(calendar.title)
        }
    }

    private fun allowed() = EKEventStore.authorizationStatusForEntityType(EKEntityType.EKEntityTypeEvent) == EKAuthorizationStatusFullAccess

    /** The calendars that take events: the chosen one, then the iPhone's own for new events. */
    private fun writable(store: EKEventStore): List<EKCalendar> {
        val chosen = defaults.stringForKey(CHOSEN)
        val usual = store.defaultCalendarForNewEvents?.calendarIdentifier
        return store.calendarsForEntityType(EKEntityType.EKEntityTypeEvent).mapNotNull { it as? EKCalendar }
            .filter { it.allowsContentModifications }
            .sortedBy {
                when (it.calendarIdentifier) {
                    chosen -> 0
                    usual -> 1
                    else -> 2
                }
            }
    }

    private companion object {
        const val CHOSEN = "datebook.calendar"
    }
}
