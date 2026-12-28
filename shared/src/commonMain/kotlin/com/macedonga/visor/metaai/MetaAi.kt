package com.macedonga.visor.metaai

import com.macedonga.visor.core.assistant.agents.AgentHub
import com.macedonga.visor.core.assistant.AssistantConfig
import com.macedonga.visor.core.assistant.AssistantPhase
import com.macedonga.visor.core.assistant.LiveAiPhase
import com.macedonga.visor.core.assistant.LocalDate
import com.macedonga.visor.core.assistant.Memory
import com.macedonga.visor.core.assistant.Reminder
import com.macedonga.visor.core.assistant.TurnRecord
import com.macedonga.visor.core.connection.GlassesState
import kotlinx.coroutines.flow.StateFlow

/** What the Meta AI pages read and do: the diary of questions by day, the memories, the reminders, and asking from the phone. */
interface MetaAi {
    val turns: StateFlow<List<TurnRecord>>
    val days: StateFlow<List<DiaryDay>>
    val memories: StateFlow<List<Memory>>
    val reminders: StateFlow<List<Reminder>>

    /** What was just deleted, while it can still be brought back. */
    val deleted: StateFlow<List<TurnRecord>>
    val forgotten: StateFlow<Memory?>
    val droppedReminder: StateFlow<Reminder?>

    /** Turns asked again from this page, waiting for their new answer however old they are. */
    val asking: StateFlow<Set<String>>
    val config: StateFlow<AssistantConfig>
    val agents: AgentHub
    val glasses: StateFlow<GlassesState>
    val phase: StateFlow<AssistantPhase>
    val livePhase: StateFlow<LiveAiPhase>

    /** How fast the glasses spoke the last answers, in characters a second, kept for the next one; 0 before the first. */
    var spokenPace: Float

    /** The conversation a question asked now goes on, while one is still open. */
    fun openConversation(): String?
    fun ask(question: String, conversation: String?)
    fun askAgain(id: String)
    fun writeLines(date: LocalDate)
    fun delete(ids: Set<String>)
    fun undoDelete()
    fun remember(text: String)
    fun forget(memory: Memory)
    fun unforget()
    fun dropReminder(reminder: Reminder)
    fun restoreReminder()
}
