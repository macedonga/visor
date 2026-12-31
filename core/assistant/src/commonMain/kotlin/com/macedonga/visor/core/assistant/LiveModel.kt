package com.macedonga.visor.core.assistant

import com.macedonga.visor.core.assistant.mcp.ToolAction

/** A live audio-to-audio model's session: the microphone in, the model's voice out through a [LivePlayout]. */
internal interface LiveSession {
    /** Opens the session and waits for its handshake. Throws when none comes. */
    suspend fun start()

    /** Audio heard while connecting, before new microphone packets can overtake it. */
    fun prime(buffered: List<ShortArray>, clipped: Boolean) = buffered.forEach(::hearPcm16k)

    /** 16 kHz mono PCM from the glasses' microphone. */
    fun hearPcm16k(samples: ShortArray)
    fun close()
}

/** Audio stopped before its end: the model's id for the item it belongs to, and how much of it the glasses were sent. */
internal class CutAudio(val item: String, val heardMs: Long)

/** Playout and diary sink for a [LiveSession]. */
internal interface LivePlayout {
    fun recordTurn(
        turnId: String,
        startedAt: Long,
        question: String,
        answer: String,
        photo: ByteArray?,
        remembered: List<String>,
        actions: List<ToolAction>,
    )

    /** [item] is the model's id for what is said, when it gives one. */
    fun pushAudio(turnId: String, samples: ShortArray, rate: Int, question: String, answer: String, item: String = "")

    fun finishAudio(turnId: String)

    suspend fun awaitAudioIdle()

    val isSpeaking: Boolean

    /** Everything pushed goes silent, whichever turn it is of. */
    fun interrupt(): List<CutAudio>

    fun note(text: String)
}

internal enum class LiveProtocol { GEMINI, OPENAI_GPT_LIVE, OPENAI_REALTIME }

internal fun liveProtocolFor(provider: Provider, model: String): LiveProtocol = when {
    provider == Provider.GEMINI -> LiveProtocol.GEMINI
    model.trim().lowercase().startsWith("gpt-live") -> LiveProtocol.OPENAI_GPT_LIVE
    else -> LiveProtocol.OPENAI_REALTIME
}
