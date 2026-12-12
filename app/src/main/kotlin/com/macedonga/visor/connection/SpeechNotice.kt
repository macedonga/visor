package com.macedonga.visor.connection

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.macedonga.visor.MainActivity
import com.macedonga.visor.R
import com.macedonga.visor.log.EventLog
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The phone's hint that it could not hear a question: online speech recognition is off and there is no offline model
 * for it. Shown once a run, so a wearer answering every question is not told every time; tapping it opens Privacy.
 */
@Singleton
class SpeechNotice @Inject constructor(
    @ApplicationContext private val context: Context,
    private val log: EventLog,
) {
    private val shown = AtomicBoolean(false)

    fun show() {
        if (!shown.compareAndSet(false, true)) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (!manager.areNotificationsEnabled()) return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, context.getString(R.string.speech_channel), NotificationManager.IMPORTANCE_DEFAULT),
        )
        if (manager.getNotificationChannel(CHANNEL)?.importance == NotificationManager.IMPORTANCE_NONE) return
        val open = PendingIntent.getActivity(
            context, 4,
            Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_OPEN, MainActivity.OPEN_PRIVACY).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val text = context.getString(R.string.speech_notice_text)
        val notification = Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_visor)
            .setContentTitle(context.getString(R.string.speech_notice_title))
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        manager.notify(NOTIFICATION_ID, notification)
        log.add("Assistant: told the phone that online speech is off and no offline model can hear")
    }

    private companion object {
        const val CHANNEL = "speech"
        const val NOTIFICATION_ID = 10
    }
}
