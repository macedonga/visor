package com.macedonga.visor.phone

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.text.format.DateUtils
import com.macedonga.visor.MainActivity
import com.macedonga.visor.R
import com.macedonga.visor.core.assistant.Reminder
import com.macedonga.visor.core.assistant.ReminderBell
import com.macedonga.visor.core.assistant.Reminders
import com.macedonga.visor.log.EventLog
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/** The reminders' alarms, set for the next one due, and a notification for each that rings, which the glasses mirror. */
@Singleton
class ReminderNotices @Inject constructor(@ApplicationContext private val context: Context, private val log: EventLog) : ReminderBell {
    private val alarms = context.getSystemService(AlarmManager::class.java)
    private val manager = context.getSystemService(NotificationManager::class.java)

    override fun arm(kept: List<Reminder>) {
        val exact = due(EXACT)
        val rough = due(ROUGH)
        val next = kept.mapNotNull { it.next }.minOrNull()
        if (next == null) {
            alarms.cancel(exact)
            alarms.cancel(rough)
            return
        }
        // Rings while the phone dozes, up to an hour late, and stays when the permission for exact alarms is taken away.
        alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, rough)
        try {
            // canScheduleExactAlarms is API 31; on Android 11 exact alarms need no grant.
            if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.S || alarms.canScheduleExactAlarms()) {
                alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, exact)
                return
            }
        } catch (_: SecurityException) {
            // Taken away just now.
        }
        // The shortest wait Android grants without that permission, for a phone that is awake.
        alarms.setWindow(AlarmManager.RTC_WAKEUP, next, WINDOW_MS, exact)
    }

    override fun ring(reminder: Reminder, due: Long) {
        val late = System.currentTimeMillis() - due
        log.add("Reminder: rang" + if (late > LATE_MS) ", ${late / 60_000} min late" else "")
        createChannel()
        val open = PendingIntent.getActivity(
            context, OPEN_REQUEST,
            Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_OPEN, MainActivity.OPEN_REMINDERS).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val done = answer(reminder, ReminderReceiver.DONE)
        val title = if (late > LATE_MS) {
            val time = DateUtils.formatDateTime(context, due, DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_ABBREV_WEEKDAY or DateUtils.FORMAT_SHOW_TIME)
            context.getString(R.string.reminder_missed, time)
        } else {
            context.getString(R.string.reminder_title)
        }
        val notification = Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_visor)
            .setContentTitle(title)
            .setContentText(reminder.text)
            .setStyle(Notification.BigTextStyle().bigText(reminder.text))
            .setCategory(Notification.CATEGORY_REMINDER)
            .setWhen(due)
            .setShowWhen(true)
            .setContentIntent(open)
            .setAutoCancel(true)
            .setDeleteIntent(done)
            .addAction(Notification.Action.Builder(null, context.getString(R.string.done), done).build())
            .addAction(
                Notification.Action.Builder(
                    null, context.getString(R.string.reminder_snooze, Reminders.SNOOZE_MIN), answer(reminder, ReminderReceiver.SNOOZE),
                ).build(),
            )
            .build()
        manager.notify(reminder.id, NOTIFICATION_ID, notification)
    }

    override fun quiet(id: String) = manager.cancel(id, NOTIFICATION_ID)

    override suspend fun trouble(): String? {
        createChannel()
        return when {
            !manager.areNotificationsEnabled() ->
                "Visor may not post notifications. Tell the wearer to allow Notifications in Visor, Settings > Phone access."
            manager.getNotificationChannel(CHANNEL)?.importance == NotificationManager.IMPORTANCE_NONE ->
                "the wearer turned Visor's reminder notifications off, in the phone's settings."
            else -> null
        }
    }

    private fun createChannel() =
        manager.createNotificationChannel(NotificationChannel(CHANNEL, context.getString(R.string.reminders_title), NotificationManager.IMPORTANCE_HIGH))

    private fun due(request: Int): PendingIntent = PendingIntent.getBroadcast(
        context, request, Intent(context, ReminderReceiver::class.java).setAction(ReminderReceiver.DUE), PendingIntent.FLAG_IMMUTABLE,
    )

    private fun answer(reminder: Reminder, action: String): PendingIntent = PendingIntent.getBroadcast(
        context, 0,
        Intent(context, ReminderReceiver::class.java).setAction(action).setIdentifier(reminder.id)
            .putExtra(ReminderReceiver.ID, reminder.id).putExtra(ReminderReceiver.TEXT, reminder.text),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    companion object {
        const val CHANNEL = "reminders"
        private const val NOTIFICATION_ID = 13
        private const val OPEN_REQUEST = 13
        private const val EXACT = 1
        private const val ROUGH = 2
        private const val WINDOW_MS = 10 * 60_000L

        // Later than an alarm that may not be exact rings on a phone that is awake.
        private const val LATE_MS = 20 * 60_000L
    }
}

/** A reminder is due, or its notification was answered; the phone started, or its clock, its time zone or its exact alarms changed. */
@AndroidEntryPoint
class ReminderReceiver : BroadcastReceiver() {

    @Inject lateinit var reminders: Reminders

    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getStringExtra(ID).orEmpty()
        when (intent.action) {
            DONE -> reminders.done(id)
            SNOOZE -> reminders.snooze(id, intent.getStringExtra(TEXT).orEmpty())
            else -> reminders.check()
        }
    }

    companion object {
        const val DUE = "com.macedonga.visor.reminder.DUE"
        const val DONE = "com.macedonga.visor.reminder.DONE"
        const val SNOOZE = "com.macedonga.visor.reminder.SNOOZE"
        const val ID = "id"
        const val TEXT = "text"
    }
}
