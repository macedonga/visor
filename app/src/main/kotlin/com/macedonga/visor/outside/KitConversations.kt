@file:OptIn(KitInternal::class)

package com.macedonga.visor.outside

import com.macedonga.visor.core.assistant.Assistant
import com.macedonga.visor.core.assistant.Diary
import com.macedonga.visor.core.assistant.LiveAiPhase
import com.macedonga.visor.core.assistant.MicrophoneStart
import com.macedonga.visor.core.assistant.OpenMicrophone
import com.macedonga.visor.core.assistant.TurnRecord
import com.macedonga.visor.kit.KitException
import com.macedonga.visor.kit.protocol.AssistantTurn
import com.macedonga.visor.kit.protocol.ErrorCode
import com.macedonga.visor.kit.protocol.HistoryQuery
import com.macedonga.visor.kit.protocol.KitInternal
import com.macedonga.visor.kit.protocol.Listening
import com.macedonga.visor.kit.protocol.ListeningStart
import com.macedonga.visor.kit.protocol.ToolUse
import com.macedonga.visor.kit.protocol.TurnSource
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeoutOrNull
import com.macedonga.visor.core.assistant.TurnSource as DiarySource

/** The assistant's turns for VDK apps, from the diary Visor keeps on the phone; never the wearer's voice notes. */
@Singleton
class KitConversations @Inject constructor(private val diary: Diary, private val assistant: Assistant) {
    fun history(query: HistoryQuery): List<AssistantTurn> {
        if (query.limit !in 1..HistoryQuery.MAX_LIMIT) {
            throw KitException(ErrorCode.INVALID_PARAMS, "The limit must be 1 to ${HistoryQuery.MAX_LIMIT}.")
        }
        val since = query.since
        return diary.turns.value.asReversed().asSequence()
            .filter { it.note == null }
            .filter { since == null || it.at > since }
            .take(query.limit)
            .map(::kitTurn)
            .toList()
    }

    /** Each turn once it is answered or failed, and again when a new answer replaces it. */
    fun turns(): Flow<AssistantTurn> = flow {
        var before: Map<String, Pair<String, String>>? = null
        diary.turns.collect { all ->
            val list = all.filter { it.note == null }
            val now = list.associate { it.interactionId to (it.answer to it.problem) }
            before?.let { old ->
                for (turn in list) {
                    val outcome = now.getValue(turn.interactionId)
                    if ((outcome.first.isNotEmpty() || outcome.second.isNotEmpty()) && old[turn.interactionId] != outcome) emit(kitTurn(turn))
                }
            }
            before = now
        }
    }

    /** The glasses' microphone opening and closing for the assistant; nothing of what it hears. */
    fun listening(): Flow<Listening> = flow {
        var open: Listening? = null
        // The glasses can leave Live AI without ending its microphone stream.
        combine(assistant.microphone, assistant.liveAiPhase) { mic, phase ->
            mic?.takeUnless { it.start == MicrophoneStart.LIVE_AI && phase == LiveAiPhase.OFF }
        }.collect { now ->
            if (now?.id == open?.id) return@collect
            open?.let { emit(Listening(it.id, open = false, it.start, System.currentTimeMillis())) }
            open = now?.let {
                val time = System.currentTimeMillis()
                Listening(it.id, open = true, kitStart(it), time).also { opened -> emit(opened) }
            }
        }
    }

    /** What opened [mic]. The glasses say it apart, a moment before or after. */
    private suspend fun kitStart(mic: OpenMicrophone): ListeningStart {
        val start = mic.start ?: withTimeoutOrNull(START_WAIT_MS) {
            assistant.microphone.first { it?.id != mic.id || it.start != null }?.takeIf { it.id == mic.id }?.start
        }
        return when (start) {
            MicrophoneStart.WAKE_WORD -> ListeningStart.WAKE_WORD
            MicrophoneStart.FOLLOW_UP -> ListeningStart.FOLLOW_UP
            MicrophoneStart.LIVE_AI -> ListeningStart.LIVE_AI
            MicrophoneStart.OTHER, null -> ListeningStart.OTHER
        }
    }

    private fun kitTurn(t: TurnRecord) = AssistantTurn(
        id = t.interactionId,
        time = t.at,
        question = t.question,
        answer = t.answer,
        failure = t.problem,
        source = when (t.source) {
            DiarySource.GLASSES -> TurnSource.GLASSES
            DiarySource.PHONE -> TurnSource.PHONE
            DiarySource.LIVE_AI -> TurnSource.LIVE_AI
        },
        conversation = t.conversation,
        photo = t.image.isNotEmpty(),
        tools = t.actions.filterNot { it.running }.map { ToolUse(it.server, it.what, it.ok) },
    )

    private companion object {
        const val START_WAIT_MS = 200L
    }
}
