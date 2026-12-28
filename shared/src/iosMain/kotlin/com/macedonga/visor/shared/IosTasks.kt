package com.macedonga.visor.shared

import com.macedonga.visor.core.assistant.ErrandNotices
import com.macedonga.visor.core.assistant.agents.AgentMessage
import com.macedonga.visor.core.assistant.agents.Approval
import com.macedonga.visor.core.assistant.mcp.ToolAction
import com.macedonga.visor.res.Res
import com.macedonga.visor.res.agent_notice
import com.macedonga.visor.res.meta_ai_action_done
import com.macedonga.visor.res.meta_ai_action_failed
import com.macedonga.visor.res.meta_ai_action_stopped
import com.macedonga.visor.res.meta_ai_action_unsure
import com.macedonga.visor.res.meta_ai_title
import com.macedonga.visor.ui.getString
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import platform.UIKit.UIApplication
import platform.UIKit.UIBackgroundTaskIdentifier
import platform.UIKit.UIBackgroundTaskInvalid

/**
 * The notifications for tools that end after their answer. iOS may suspend Visor or end it before they do, so one is
 * left with iOS from the start, for [tellsLostMs] on, saying that the end is not known; the real one takes its place.
 */
internal class IosTaskNotices(scope: CoroutineScope) : ErrandNotices {
    // One step after the other: an end must not be overtaken by what was left for it.
    private val steps = Channel<suspend () -> Unit>(Channel.UNLIMITED)

    // Used on the main thread only.
    private val open = HashSet<String>()
    private var task: UIBackgroundTaskIdentifier = UIBackgroundTaskInvalid

    // Longer than a tool may run and its sentence may wait.
    override val tellsLostMs = 15 * 60_000L

    init {
        scope.launch(Dispatchers.Main) { for (step in steps) step() }
    }

    override suspend fun trouble(): String? = if (notices.allowed()) null else "Visor may not post notifications on this iPhone."

    override fun expect(lost: ToolAction) {
        steps.trySend {
            open += lost.errand
            if (task == UIBackgroundTaskInvalid) {
                task = UIApplication.sharedApplication.beginBackgroundTaskWithName("Visor tool") { release() }
            }
            post(lost, null, tellsLostMs)
        }
    }

    override fun tell(ended: ToolAction, said: String?) {
        steps.trySend {
            post(ended, said, 0)
            over(ended.errand)
        }
    }

    override fun approve(approval: Approval) {
        steps.trySend { say(approval.id, approval.agent, getString(Res.string.agent_notice, approval.agent)) }
    }

    override fun message(message: AgentMessage) {
        steps.trySend { say(message.id, message.agent, message.text) }
    }

    private suspend fun say(id: String, title: String, text: String) =
        notices.post(PREFIX + id, title, text, link = null, sound = true, place = PLACE_META_AI, afterMs = 0)

    override fun drop(id: String) {
        steps.trySend {
            notices.remove(PREFIX + id)
            over(id)
        }
    }

    private suspend fun post(action: ToolAction, said: String?, afterMs: Long) {
        val words = when {
            action.ok -> Res.string.meta_ai_action_done
            action.cut -> Res.string.meta_ai_action_unsure
            action.stopped -> Res.string.meta_ai_action_stopped
            else -> Res.string.meta_ai_action_failed
        }
        val text = said ?: getString(words, action.server, action.what)
        notices.post(PREFIX + action.errand, getString(Res.string.meta_ai_title), text, link = null, sound = true, place = PLACE_META_AI, afterMs = afterMs)
    }

    private fun over(id: String) {
        open -= id
        if (open.isEmpty()) release()
    }

    private fun release() {
        if (task == UIBackgroundTaskInvalid) return
        UIApplication.sharedApplication.endBackgroundTask(task)
        task = UIBackgroundTaskInvalid
    }

    private companion object {
        const val PREFIX = "task/"
    }
}
