package com.macedonga.visor.phone

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.macedonga.visor.MainActivity
import com.macedonga.visor.R
import com.macedonga.visor.connection.GlassesService
import com.macedonga.visor.core.assistant.ErrandNotices
import com.macedonga.visor.core.assistant.agents.AgentMessage
import com.macedonga.visor.core.assistant.agents.Approval
import com.macedonga.visor.core.assistant.mcp.ToolAction
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/** A notification for each tool that ended after its answer, which the glasses mirror. A tap opens the diary. */
@Singleton
class TaskNotices @Inject constructor(@ApplicationContext private val context: Context) : ErrandNotices {
    private val manager = context.getSystemService(NotificationManager::class.java)

    override val tellsLostMs = 60 * 60_000L

    override suspend fun trouble(): String? {
        createChannel()
        return when {
            !manager.areNotificationsEnabled() || manager.getNotificationChannel(CHANNEL)?.importance == NotificationManager.IMPORTANCE_NONE ->
                "the wearer has these notifications of Visor's turned off."
            !GlassesService.isRunning -> "Visor is not kept running now, and the phone may stop it."
            else -> null
        }
    }

    // Visor's own service keeps it running; a stop is told of at the next start.
    override fun expect(lost: ToolAction) = Unit

    override fun tell(ended: ToolAction, said: String?) {
        post(ended.errand, said ?: context.getString(words(ended), ended.server, ended.what), context.getString(R.string.meta_ai_title))
    }

    override fun approve(approval: Approval) = post(approval.id, context.getString(R.string.agent_notice, approval.agent), approval.agent)

    override fun message(message: AgentMessage) = post(message.id, message.text, message.agent)

    private fun words(ended: ToolAction): Int = when {
        ended.ok -> R.string.meta_ai_action_done
        ended.cut -> R.string.meta_ai_action_unsure
        ended.stopped -> R.string.meta_ai_action_stopped
        else -> R.string.meta_ai_action_failed
    }

    private fun post(id: String, text: String, title: String) {
        createChannel()
        val open = PendingIntent.getActivity(
            context, NOTIFICATION_ID,
            Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_OPEN, MainActivity.OPEN_META_AI).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_visor)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setCategory(Notification.CATEGORY_STATUS)
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        manager.notify(id, NOTIFICATION_ID, notification)
    }

    override fun drop(id: String) = manager.cancel(id, NOTIFICATION_ID)

    private fun createChannel() =
        manager.createNotificationChannel(NotificationChannel(CHANNEL, context.getString(R.string.meta_ai_tasks), NotificationManager.IMPORTANCE_HIGH))

    companion object {
        const val CHANNEL = "tasks"
        private const val NOTIFICATION_ID = 14
    }
}
