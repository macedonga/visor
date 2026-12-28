package com.macedonga.visor.metaai

import com.macedonga.visor.core.assistant.Assistant
import com.macedonga.visor.core.assistant.AssistantConfig
import com.macedonga.visor.core.assistant.AssistantPhase
import com.macedonga.visor.core.assistant.DayLines
import com.macedonga.visor.core.assistant.LiveAiPhase
import com.macedonga.visor.core.assistant.LocalDate
import com.macedonga.visor.core.assistant.Memory
import com.macedonga.visor.core.assistant.Reminder
import com.macedonga.visor.core.assistant.Reminders
import com.macedonga.visor.core.assistant.TurnRecord
import com.macedonga.visor.core.assistant.TurnSource
import com.macedonga.visor.core.assistant.date
import com.macedonga.visor.core.connection.GlassesState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** One conversation as a day shows it: its turns of that day, in order. [startedOn] is set when it began on an earlier day. */
data class DiaryConversation(val id: String, val turns: List<TurnRecord>, val live: Boolean, val startedOn: LocalDate?) {
    /** The voice note it is, when it is one rather than questions. */
    val note: TurnRecord? get() = turns.first().takeIf { it.note != null }
}

/** One day: its lines, and its conversations, newest first. */
data class DiaryDay(val date: LocalDate, val lines: DayLines?, val conversations: List<DiaryConversation>) {
    val questions: Int get() = conversations.sumOf { c -> c.turns.count { it.note == null } }
    val notes: Int get() = conversations.count { it.note != null }

    /** The photos the glasses took for its questions, in order; Live AI's frames stay in its block. */
    val photos: List<TurnRecord> get() = conversations.filterNot { it.live }.flatMap { it.turns }.filter { it.image.isNotEmpty() }.sortedBy { it.at }
}

/**
 * The Meta AI pages over the assistant, its diary and the wearer's [kept] reminders. A deletion or a forgotten memory
 * can be undone for [UNDO_MS]; [spoken] keeps the glasses' pace of speech.
 */
class MetaAiDiary(
    private val assistant: Assistant,
    private val kept: Reminders,
    override val glasses: StateFlow<GlassesState>,
    override val config: StateFlow<AssistantConfig>,
    private val scope: CoroutineScope,
    private val spoken: SpokenPace,
) : MetaAi {

    /** Where the pace is kept: each phone has its own. */
    interface SpokenPace {
        fun read(): Float
        fun keep(cps: Float)
    }

    private val diary = assistant.diary
    override val agents = assistant.agents
    override val turns: StateFlow<List<TurnRecord>> = diary.turns
    override val memories: StateFlow<List<Memory>> = diary.memories
    override val reminders: StateFlow<List<Reminder>> = kept.list
    override val phase: StateFlow<AssistantPhase> = assistant.phase
    override val livePhase: StateFlow<LiveAiPhase> = assistant.liveAiPhase

    // Built only for the screen that reads it.
    override val days: StateFlow<List<DiaryDay>> by lazy {
        combine(diary.turns, diary.lines, ::daysOf)
            .flowOn(Dispatchers.Default)
            .stateIn(scope, SharingStarted.Eagerly, daysOf(diary.turns.value, diary.lines.value))
    }

    private val _deleted = MutableStateFlow<List<TurnRecord>>(emptyList())
    override val deleted: StateFlow<List<TurnRecord>> = _deleted.asStateFlow()
    private var finishing: Job? = null

    private val _forgotten = MutableStateFlow<Memory?>(null)
    override val forgotten: StateFlow<Memory?> = _forgotten.asStateFlow()
    private var forgetting: Job? = null

    private val _dropped = MutableStateFlow<Reminder?>(null)
    override val droppedReminder: StateFlow<Reminder?> = _dropped.asStateFlow()
    private var dropping: Job? = null

    private val _asking = MutableStateFlow<Set<String>>(emptySet())
    override val asking: StateFlow<Set<String>> = _asking.asStateFlow()

    override var spokenPace: Float
        get() = spoken.read()
        set(value) = spoken.keep(value)

    override fun openConversation(): String? = assistant.openConversation()

    // A Display asks it as its own turn; other glasses, or none, leave it to the app.
    override fun ask(question: String, conversation: String?) {
        assistant.askOnDisplay(question, conversation) ?: assistant.askFromPhone(question, conversation)
    }

    override fun askAgain(id: String) {
        _asking.value += id
        assistant.askAgain(id)
    }

    override fun writeLines(date: LocalDate) = assistant.writeLines(date)

    override fun delete(ids: Set<String>) {
        finishDelete()
        val gone = diary.delete(ids)
        if (gone.isEmpty()) return
        _deleted.value = gone
        finishing = scope.launch {
            delay(UNDO_MS)
            finishDelete()
        }
    }

    override fun undoDelete() {
        finishing?.cancel()
        diary.restore(_deleted.value)
        _deleted.value = emptyList()
        assistant.voiceNotes.settle()
    }

    /** The deletion stands: its photos go, and the days it touched are written again. */
    fun finishDelete() {
        finishing?.cancel()
        val gone = _deleted.value
        if (gone.isEmpty()) return
        _deleted.value = emptyList()
        diary.forgetPhotos(gone)
        gone.map { it.date }.toSet().forEach(assistant::writeLines)
    }

    override fun remember(text: String) {
        if (text.isNotBlank()) diary.remember(text)
    }

    override fun forget(memory: Memory) {
        diary.forget(memory.id) ?: return
        _dropped.value = null
        _forgotten.value = memory
        forgetting?.cancel()
        forgetting = scope.launch {
            delay(UNDO_MS)
            _forgotten.value = null
        }
    }

    override fun unforget() {
        forgetting?.cancel()
        _forgotten.value?.let(diary::restoreMemory)
        _forgotten.value = null
    }

    override fun dropReminder(reminder: Reminder) {
        val gone = kept.remove(reminder.id) ?: return
        _forgotten.value = null
        _dropped.value = gone
        dropping?.cancel()
        dropping = scope.launch {
            delay(UNDO_MS)
            _dropped.value = null
        }
    }

    override fun restoreReminder() {
        dropping?.cancel()
        _dropped.value?.let(kept::keep)
        _dropped.value = null
    }

    companion object {
        const val UNDO_MS = 5_000L

        fun daysOf(turns: List<TurnRecord>, lines: Map<LocalDate, DayLines>): List<DiaryDay> {
            val firstDay = HashMap<String, LocalDate>()
            for (t in turns) if (t.conversation !in firstDay) firstDay[t.conversation] = t.date
            return turns.groupBy { it.date }.entries.sortedByDescending { epochDays(it.key) }.map { (date, list) ->
                val conversations = list.groupBy { it.conversation.ifEmpty { it.interactionId } }
                    .map { (id, ts) -> DiaryConversation(id, ts, ts.first().source == TurnSource.LIVE_AI, firstDay[id]?.takeIf { it != date }) }
                    .sortedByDescending { it.turns.last().at }
                DiaryDay(date, lines[date], conversations)
            }
        }
    }
}
