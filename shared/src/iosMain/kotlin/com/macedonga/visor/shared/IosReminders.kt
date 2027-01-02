package com.macedonga.visor.shared

import com.macedonga.visor.core.assistant.Reminder
import com.macedonga.visor.core.assistant.ReminderBell
import com.macedonga.visor.core.assistant.Reminders
import com.macedonga.visor.core.assistant.Repeat
import com.macedonga.visor.core.assistant.UserDefaultsPrefs
import com.macedonga.visor.metaai.weekdayOf
import com.macedonga.visor.res.Res
import com.macedonga.visor.res.done
import com.macedonga.visor.res.reminder_snooze
import com.macedonga.visor.res.reminder_title
import com.macedonga.visor.ui.getString
import com.macedonga.visor.ui.nowMillis
import kotlin.coroutines.resume
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import platform.Foundation.NSCalendar
import platform.Foundation.NSCalendarUnitDay
import platform.Foundation.NSCalendarUnitEra
import platform.Foundation.NSCalendarUnitHour
import platform.Foundation.NSCalendarUnitMinute
import platform.Foundation.NSCalendarUnitMonth
import platform.Foundation.NSCalendarUnitYear
import platform.Foundation.NSDate
import platform.Foundation.NSDateComponents
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.Foundation.dateWithTimeIntervalSince1970
import platform.UIKit.UIApplicationDidBecomeActiveNotification
import platform.UserNotifications.UNCalendarNotificationTrigger
import platform.UserNotifications.UNMutableNotificationContent
import platform.UserNotifications.UNNotification
import platform.UserNotifications.UNNotificationAction
import platform.UserNotifications.UNNotificationActionOptionNone
import platform.UserNotifications.UNNotificationCategory
import platform.UserNotifications.UNNotificationCategoryOptionCustomDismissAction
import platform.UserNotifications.UNNotificationRequest
import platform.UserNotifications.UNNotificationSound
import platform.UserNotifications.UNNotificationTrigger
import platform.UserNotifications.UNTimeIntervalNotificationTrigger
import platform.UserNotifications.UNUserNotificationCenter

/** The wearer's reminders on this iPhone, brought up to date each time one is due and each time Visor comes to the front. */
internal fun remindersOnIphone(scope: CoroutineScope, log: (String) -> Unit): Reminders {
    val bell = IosReminderBell(scope, log)
    val reminders = Reminders(UserDefaultsPrefs("reminders"), bell)
    notices.onReminder = { id, action, text, done ->
        // iOS may have rung it with Visor closed: that it rang comes first.
        reminders.check()
        if (action == SNOOZE) reminders.snooze(id, text) else reminders.done(id)
        bell.afterwards(done)
    }
    NSNotificationCenter.defaultCenter.addObserverForName(UIApplicationDidBecomeActiveNotification, null, NSOperationQueue.mainQueue) { _ -> reminders.check() }
    scope.launch {
        reminders.check()
        reminders.list.collectLatest { list ->
            val next = list.mapNotNull { it.next }.minOrNull() ?: return@collectLatest
            // iOS rings it first.
            delay((next - nowMillis()).coerceAtLeast(0) + AFTER_MS)
            reminders.check()
        }
    }
    return reminders
}

/**
 * The reminders as notifications iOS keeps and shows itself, with Visor running or not, after a restart, and by the
 * clock wherever the iPhone is. What is waiting is set right after each change, one step after the other.
 */
private class IosReminderBell(scope: CoroutineScope, private val log: (String) -> Unit) : ReminderBell {
    private val center get() = UNUserNotificationCenter.currentNotificationCenter()
    private val steps = Channel<suspend () -> Unit>(Channel.UNLIMITED)

    init {
        scope.launch {
            // Read before the calls: an identifier already turned into an NSString is freed when getString suspends.
            val doneTitle = getString(Res.string.done)
            val snoozeTitle = getString(Res.string.reminder_snooze, Reminders.SNOOZE_MIN)
            val done = UNNotificationAction.actionWithIdentifier(DONE, doneTitle, UNNotificationActionOptionNone)
            val snooze = UNNotificationAction.actionWithIdentifier(SNOOZE, snoozeTitle, UNNotificationActionOptionNone)
            center.setNotificationCategories(
                setOf(UNNotificationCategory.categoryWithIdentifier(CATEGORY, listOf(done, snooze), emptyList<String>(), UNNotificationCategoryOptionCustomDismissAction)),
            )
            for (step in steps) step()
        }
    }

    /** Runs [then] on the main thread once everything asked before it is with iOS. */
    fun afterwards(then: () -> Unit) {
        steps.trySend { withContext(Dispatchers.Main) { then() } }
    }

    override fun arm(kept: List<Reminder>) {
        steps.trySend {
            val now = nowMillis()
            val wanted = kept.flatMap { triggers(it, now) }.associateBy { it.id }
            val waiting = pending().filter { it.startsWith(PREFIX) }.toSet()
            center.removePendingNotificationRequestsWithIdentifiers((waiting - wanted.keys).toList())
            for (t in wanted.values) if (t.id !in waiting) add(t.id, t.reminder, t.trigger())
        }
    }

    // iOS rang it at its time. Only one still waiting past it, such as after the clock was set forward, is shown here.
    override fun ring(reminder: Reminder, due: Long) {
        steps.trySend {
            val missed = pending().filter {
                it.startsWith("$PREFIX${reminder.id}/$AT") && reminder.at == null || it.startsWith("$PREFIX${reminder.id}/$ON") && reminder.day == null
            }
            if (missed.isNotEmpty()) {
                center.removePendingNotificationRequestsWithIdentifiers(missed)
                add("$PREFIX${reminder.id}/late", reminder, null)
                log("Reminder: rang late")
            }
        }
    }

    override fun quiet(id: String) {
        steps.trySend {
            val shown = suspendCancellableCoroutine { found ->
                center.getDeliveredNotificationsWithCompletionHandler { list -> found.resume(list.orEmpty().mapNotNull { (it as? UNNotification)?.request?.identifier }) }
            }
            center.removeDeliveredNotificationsWithIdentifiers(shown.filter { it.startsWith("$PREFIX$id/") })
        }
    }

    override suspend fun trouble(): String? =
        if (notices.allowed()) null else "Visor may not post notifications. Tell the wearer to allow Notifications in Visor, Settings > Phone access."

    private suspend fun pending(): List<String> = suspendCancellableCoroutine { found ->
        center.getPendingNotificationRequestsWithCompletionHandler { list -> found.resume(list.orEmpty().mapNotNull { (it as? UNNotificationRequest)?.identifier }) }
    }

    private suspend fun add(id: String, reminder: Reminder, trigger: UNNotificationTrigger?) {
        val content = UNMutableNotificationContent().apply {
            setTitle(getString(Res.string.reminder_title))
            setBody(reminder.text)
            setSound(UNNotificationSound.defaultSound)
            setCategoryIdentifier(CATEGORY)
            setUserInfo(mapOf<Any?, Any>(PLACE to PLACE_REMINDERS, REMINDER to reminder.id))
        }
        val problem = suspendCancellableCoroutine { added ->
            center.addNotificationRequest(UNNotificationRequest.requestWithIdentifier(id, content, trigger)) { error -> added.resume(error?.localizedDescription) }
        }
        if (problem != null) log("Reminder: iOS did not take it: $problem")
    }

    /** One notification to wait for its time: [id] says when and what, so a changed reminder is another one. */
    private class Waiting(val id: String, val reminder: Reminder, val trigger: () -> UNNotificationTrigger)

    private fun triggers(r: Reminder, now: Long): List<Waiting> {
        fun waiting(at: String, trigger: () -> UNNotificationTrigger) = Waiting("$PREFIX${r.id}/$at/${r.text.hashCode()}", r, trigger)
        val moment = r.at?.takeIf { it > now }?.let { at ->
            waiting("$AT$at") { UNTimeIntervalNotificationTrigger.triggerWithTimeInterval(((at - nowMillis()) / 1000.0).coerceAtLeast(1.0), false) }
        }
        val day = r.day
        val clock = r.clock
        if (day == null || clock == null || clock <= now) return listOfNotNull(moment)
        return listOfNotNull(moment) + when (r.repeat) {
            Repeat.ONCE -> listOf(waiting("$ON$day-${r.minute}") { by(partsOf(clock), repeats = false) })
            Repeat.DAILY -> listOf(waiting("daily-${r.minute}") { by(parts(r.minute), repeats = true) })
            Repeat.WEEKDAYS -> (1..5).map { d -> waiting("$d-${r.minute}") { by(parts(r.minute, weekday = d), repeats = true) } }
            Repeat.WEEKLY -> weekdayOf(day).let { d -> listOf(waiting("$d-${r.minute}") { by(parts(r.minute, weekday = d), repeats = true) }) }
        }
    }

    private fun by(parts: NSDateComponents, repeats: Boolean) = UNCalendarNotificationTrigger.triggerWithDateMatchingComponents(parts, repeats)

    /** The day and the minute of [at] in the iPhone's own calendar, which iOS reads them in: the Buddhist one counts other years. */
    private fun partsOf(at: Long): NSDateComponents = NSCalendar.currentCalendar.components(
        NSCalendarUnitEra or NSCalendarUnitYear or NSCalendarUnitMonth or NSCalendarUnitDay or NSCalendarUnitHour or NSCalendarUnitMinute,
        NSDate.dateWithTimeIntervalSince1970(at / 1000.0),
    )

    /** [minute] of every day, or of each [weekday], Monday 1 to Sunday 7, which iOS counts from Sunday. */
    private fun parts(minute: Int, weekday: Int = 0) = NSDateComponents().apply {
        hour = minute / 60L
        this.minute = minute % 60L
        if (weekday > 0) this.weekday = weekday % 7 + 1L
    }

    private companion object {
        const val PREFIX = "reminder/"
        const val AT = "at"
        const val ON = "on"
    }
}

private const val CATEGORY = "reminder"
private const val DONE = "reminder.done"
private const val SNOOZE = "reminder.snooze"
private const val AFTER_MS = 3_000L
