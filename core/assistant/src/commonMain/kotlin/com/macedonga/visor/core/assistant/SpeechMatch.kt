package com.macedonga.visor.core.assistant

import com.macedonga.visor.core.protocol.nanoTime
import kotlin.coroutines.cancellation.CancellationException

/** Why chosen answer speech gave no usable audio. [message] is a local code, never a server body or key. */
class AnswerSpeechError(message: String) : Exception(message)

const val SPEECH_NOTE_PHONE = "speech_phone"
const val SPEECH_NOTE_RESERVE = "speech_reserve"
const val SPEECH_NOTE_FAILED = "speech_failed"
const val SPEECH_NOTE_DELIVERY = "speech_delivery"
const val SPEECH_NOTE_NO_PHONE = "speech_no_phone"
const val SPEECH_NOTE_NO_RESERVE = "speech_no_reserve"
const val SPEECH_NEED_PAIR = "speech_need_pair"
const val SPEECH_NO_KEY = "speech_no_key"
const val SPEECH_LIVE_LIMIT = "speech_live_limit"
const val SPEECH_NEED_OPENAI = "speech_need_openai"
const val SPEECH_WHY_MISMATCH = "mismatch"
const val SPEECH_WHY_CONFIG = "config"
const val SPEECH_WHY_TIMEOUT = "timeout"
const val SPEECH_WHY_OTHER = "other"

internal const val PHONE_SLICE_MS = 8_000L

/** Monotonic milliseconds for one answer-speech deadline. */
internal fun speechNowMs(): Long = nanoTime() / 1_000_000

internal fun speechLeftMs(deadlineMs: Long): Long = (deadlineMs - speechNowMs()).coerceAtLeast(0)

/** Model and reserve must leave [PHONE_SLICE_MS] for the phone. The slice is not given back when time is short. */
fun modelSpeechDeadlineMs(deadlineMs: Long, phoneOn: Boolean, sliceMs: Long = PHONE_SLICE_MS): Long =
    if (phoneOn) deadlineMs - sliceMs else deadlineMs

fun speechRetryAllowed(cancelled: Boolean, delivery: String): Boolean =
    !cancelled && delivery == "NOT_SENT"

/** Next speech source after a failed piece. A later reserve failure may still use the phone once. */
fun speechFallbackStep(route: String, reserveSet: Boolean, phoneOn: Boolean, delivery: String, cancelled: Boolean): String {
    if (!speechRetryAllowed(cancelled, delivery)) return "STOP"
    if (route == "CHOSEN" && reserveSet) return "RESERVE"
    if (phoneOn && route != "PHONE") return "PHONE"
    return "STOP"
}

/** A short local reason from a known speech failure, never from a coincidental substring. */
internal fun safeSpeechWhy(error: Throwable): String {
    if (error is CancellationException) return "cancelled"
    return when (error.message.orEmpty()) {
        "no speech in time", "no realtime handshake in time" -> SPEECH_WHY_TIMEOUT
        SPEECH_NEED_PAIR, SPEECH_NO_KEY, SPEECH_NEED_OPENAI, SPEECH_LIVE_LIMIT,
        "answer speech is off", "no speech service is set", "speech redirect refused",
        -> SPEECH_WHY_CONFIG
        "speech cancelled", "cancelled" -> "cancelled"
        else -> SPEECH_WHY_OTHER
    }
}

internal fun speechNoteOf(why: String, outcome: String): String = "$why:$outcome"

/** Speaks confirmed answer text with one model and voice. Preview uses the same pair. */
interface AnswerSpeech {
    val model: SpeechModel
    val voice: SpeechVoice
    suspend fun preview(text: String): SpeechPcm
    suspend fun synthesize(turnId: String, pieceId: String, text: String, deadlineMs: Long): SpeechPcm
    /** PCM as it arrives. The default path speaks the whole piece, then emits it once. */
    suspend fun speakPcm(
        turnId: String,
        pieceId: String,
        text: String,
        deadlineMs: Long,
        onPcm: suspend (ShortArray, Int) -> Unit,
    ) {
        val pcm = synthesize(turnId, pieceId, text, deadlineMs)
        if (pcm.samples.isNotEmpty()) onPcm(pcm.samples, pcm.rate)
    }
    fun cancel(turnId: String, pieceId: String)
    suspend fun prepare(deadlineMs: Long) {}
    fun closeTurn(turnId: String) {}
}
