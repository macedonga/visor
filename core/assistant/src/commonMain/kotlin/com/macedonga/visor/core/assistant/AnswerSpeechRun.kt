package com.macedonga.visor.core.assistant

import kotlin.concurrent.Volatile
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

internal enum class SpeechDelivery { NOT_SENT, SENT, UNKNOWN }

private enum class SpeechRoute { CHOSEN, RESERVE, PHONE }

/** One ordinary answer's chosen speech, sticky reserve and optional phone fallback. */
internal class AnswerSpeechRun(
    private val config: AssistantConfig,
    val turnId: String,
    private val askedNano: Long,
    val deadlineMs: Long,
    private val note: (String) -> Unit,
) {
    private val speech: AnswerSpeech? = runCatching { answerSpeechFor(config) }.getOrElse {
        note("Speech: ${safeSpeechWhy(it)}")
        null
    }
    private val delivery = ConcurrentHashMap<String, SpeechDelivery>()
    private var piece = 0
    private var route = SpeechRoute.CHOSEN
    private var prepareJob: Job? = null
    private val pieceWhy = ConcurrentHashMap<String, String>()
    private val pieceOutcome = ConcurrentHashMap<String, String>()
    private var lastWhy = SPEECH_WHY_OTHER
    var problem: String = speechProblem(config)
        private set
    var speechNote: String = ""
        private set
    private var loggedFirstAudio = false
    private var prepText = ""
    private var prepJob: Job? = null
    private val prepPackets = Channel<List<OpusPacket>>(Channel.UNLIMITED)
    @Volatile private var prepError: Exception? = null
    @Volatile private var prepClosed = false
    private var prepTaken = false
    @Volatile private var stopped = false
    private val sendLock = Any()
    private val sendingPieces = HashSet<String>()
    private val emitSeq = ConcurrentHashMap<String, Int>()
    private val dropThrough = ConcurrentHashMap<String, Int>()

    val ready: Boolean get() = speech != null && problem.isEmpty()

    fun attachPrepare(job: Job) {
        prepareJob = job
    }

    suspend fun prepare() {
        val started = speechNowMs()
        try {
            speech?.prepare(modelDeadline())
            note("SpeechLatency: handshakeMs=${speechNowMs() - started} turn=$turnId")
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Exception) {
            note("Speech: handshake failed (${safeSpeechWhy(error)})")
        }
    }

    /** Starts preparing the first confirmed 3p piece. Audio stays off the glasses until [voice]. */
    fun offerFirst(text: String): Boolean {
        if (route != SpeechRoute.CHOSEN || prepTaken || prepText.isNotEmpty() || text.isBlank()) return false
        prepText = text
        return true
    }

    fun attachPrep(job: Job) {
        prepJob = job
    }

    suspend fun prepareFirst(voice: SpeechOut, text: String) {
        if (prepText != text) return
        try {
            streamChosen(voice, text, "prep") { packets ->
                if (!prepClosed && prepText == text) prepPackets.send(packets)
            }
            prepClosed = true
            prepPackets.close()
        } catch (cancel: CancellationException) {
            prepError = cancel
            prepClosed = true
            prepPackets.close(cancel)
            throw cancel
        } catch (error: Exception) {
            prepError = error
            prepClosed = true
            prepPackets.close(error)
        }
    }

    suspend fun voice(
        voice: SpeechOut,
        text: String,
        locale: Locale,
        cancelled: () -> Boolean,
        emit: suspend (String, List<OpusPacket>) -> Unit,
    ): String {
        piece += 1
        val pieceId = piece.toString()
        delivery[pieceId] = SpeechDelivery.NOT_SENT
        if (cancelled() || stopped) throw CancellationException("speech cancelled")
        val started = speechNowMs()
        var emitted = false
        try {
            val prepared = prepText
            if (prepared.isNotEmpty() && prepared != text) discardPrep()
            if (prepared == text && prepJob != null && route == SpeechRoute.CHOSEN && !prepTaken) {
                prepTaken = true
                var got = false
                for (packets in prepPackets) {
                    if (stopped || cancelled()) throw CancellationException("speech cancelled")
                    if (packets.isEmpty()) continue
                    got = true
                    emitted = true
                    emit(pieceId, packets)
                }
                if (stopped || cancelled()) throw CancellationException("speech cancelled")
                prepError?.let { throw it }
                if (!got) throw AnswerSpeechError("empty audio")
                prepText = ""
                prepJob = null
            } else {
                when (route) {
                    SpeechRoute.CHOSEN -> streamChosen(voice, text, pieceId) { packets ->
                        if (packets.isNotEmpty()) {
                            emitted = true
                            emit(pieceId, packets)
                        }
                    }
                    SpeechRoute.RESERVE -> {
                        val packets = speakReserve(voice, text)
                        if (packets.isEmpty()) throw AnswerSpeechError("empty audio")
                        emitted = true
                        emit(pieceId, packets)
                    }
                    SpeechRoute.PHONE -> {
                        val packets = speakPhone(voice, text, locale)
                        if (packets.isEmpty()) throw AnswerSpeechError("empty audio")
                        emitted = true
                        emit(pieceId, packets)
                    }
                }
            }
            note("SpeechLatency: pcmMs=${speechNowMs() - started} sinceAskMs=${(com.macedonga.visor.core.protocol.nanoTime() - askedNano) / 1_000_000} piece=$pieceId")
            return pieceId
        } catch (cancel: CancellationException) {
            speech?.cancel(turnId, pieceId)
            throw cancel
        } catch (error: Exception) {
            if (cancelled() || stopped) throw CancellationException("speech cancelled")
            val state = delivery[pieceId] ?: SpeechDelivery.NOT_SENT
            if (state == SpeechDelivery.SENT) {
                rememberFailure(pieceId, pieceOutcome[pieceId] ?: "delivery")
                note("Speech: stopped after send")
                throw error
            }
            if (state == SpeechDelivery.UNKNOWN || !tryAbandonUnsent(pieceId)) {
                if (state != SpeechDelivery.SENT) markUnknown(pieceId)
                note("Speech: delivery unknown")
                throw error
            }
            lastWhy = safeSpeechWhy(error).let { if (it == "cancelled") SPEECH_WHY_OTHER else it }
            pieceWhy[pieceId] = lastWhy
            return fallback(voice, text, locale, pieceId, error, cancelled, emit)
        }
    }

    private fun discardPrep() {
        prepJob?.cancel()
        prepJob = null
        prepText = ""
        prepClosed = true
        prepPackets.close()
        speech?.cancel(turnId, "prep")
    }

    fun deliveryOf(pieceId: String): SpeechDelivery = delivery[pieceId] ?: SpeechDelivery.NOT_SENT

    fun queuedSeq(pieceId: String): Int = emitSeq[pieceId] ?: 1

    fun shouldDrop(pieceId: String, seq: Int): Boolean {
        if (pieceId.isEmpty()) return false
        val drop = dropThrough[pieceId] ?: return false
        return seq <= drop
    }

    /** True when this piece may start mux send. Abandoned queued packets stay unsent. */
    fun beginSend(pieceId: String, seq: Int = queuedSeq(pieceId)): Boolean = synchronized(sendLock) {
        if (pieceId.isEmpty()) return true
        if (shouldDrop(pieceId, seq)) return false
        sendingPieces.add(pieceId)
        true
    }

    private fun tryAbandonUnsent(pieceId: String): Boolean = synchronized(sendLock) {
        val state = delivery[pieceId] ?: SpeechDelivery.NOT_SENT
        if (state != SpeechDelivery.NOT_SENT) return false
        if (pieceId in sendingPieces) return false
        val current = emitSeq[pieceId] ?: 1
        dropThrough[pieceId] = current
        emitSeq[pieceId] = current + 1
        true
    }

    fun markSent(pieceId: String) {
        if (pieceId.isEmpty()) return
        if (delivery[pieceId] == SpeechDelivery.UNKNOWN) return
        synchronized(sendLock) {
            if (dropThrough.containsKey(pieceId) && pieceId !in sendingPieces) return
        }
        delivery[pieceId] = SpeechDelivery.SENT
        publishPiece(pieceId)
    }

    /** First words only from packets that actually started mux send. */
    fun noteHeard(pieceIds: Collection<String>) {
        val id = pieceIds.firstOrNull { it.isNotEmpty() } ?: return
        noteFirstAudio(id)
    }

    fun markUnknown(pieceId: String) {
        if (pieceId.isEmpty()) return
        if (delivery[pieceId] == SpeechDelivery.SENT) return
        delivery[pieceId] = SpeechDelivery.UNKNOWN
        rememberFailure(pieceId, "unknown")
    }

    private fun publishPiece(pieceId: String) {
        val outcome = pieceOutcome[pieceId] ?: return
        val why = pieceWhy[pieceId] ?: lastWhy
        speechNote = speechNoteOf(why, outcome)
    }

    private fun rememberFailure(pieceId: String, outcome: String) {
        val why = pieceWhy[pieceId] ?: lastWhy
        pieceWhy[pieceId] = why
        pieceOutcome[pieceId] = outcome
        speechNote = speechNoteOf(why, outcome)
    }

    fun noteFirstAudio(pieceId: String) {
        markSent(pieceId)
        if (deliveryOf(pieceId) != SpeechDelivery.SENT) return
        if (loggedFirstAudio) return
        loggedFirstAudio = true
        note("SpeechLatency: firstAudioMs=${(com.macedonga.visor.core.protocol.nanoTime() - askedNano) / 1_000_000} turn=$turnId")
    }

    fun cancel() {
        stopped = true
        prepareJob?.cancel()
        prepareJob = null
        discardPrep()
        speech?.cancel(turnId, piece.toString())
        speech?.closeTurn(turnId)
    }

    fun close() {
        speech?.closeTurn(turnId)
        note("SpeechLatency: turnMs=${(com.macedonga.visor.core.protocol.nanoTime() - askedNano) / 1_000_000} turn=$turnId")
    }

    private fun modelDeadline(): Long = modelSpeechDeadlineMs(deadlineMs, config.answerSpeechPhone)

    private suspend fun streamChosen(
        voice: SpeechOut,
        text: String,
        pieceId: String,
        emit: suspend (List<OpusPacket>) -> Unit,
    ) {
        val chosen = speech ?: throw AnswerSpeechError(problem.ifEmpty { SPEECH_WHY_CONFIG })
        val left = speechLeftMs(modelDeadline())
        if (left <= 0) throw AnswerSpeechError("no speech in time")
        var encoder: OpusEncoder? = null
        var heard = false
        var packed = false
        try {
            chosen.speakPcm(turnId, pieceId, text, modelDeadline()) { samples, rate ->
                if (samples.isEmpty()) return@speakPcm
                heard = true
                val active = encoder ?: voice.encoder(rate).also { encoder = it }
                val packets = active.encode(samples)
                if (packets.isNotEmpty()) {
                    packed = true
                    emit(packets)
                }
            }
            val tail = encoder?.finish().orEmpty()
            if (tail.isNotEmpty()) {
                packed = true
                emit(tail)
            }
            if (!heard || !packed) throw AnswerSpeechError("empty audio")
        } finally {
            encoder?.close()
        }
    }

    private suspend fun speakReserve(voice: SpeechOut, text: String): List<OpusPacket> {
        val left = speechLeftMs(modelDeadline())
        if (left <= 0) throw AnswerSpeechError("no speech in time")
        val reserve = config.copy(
            tts = TtsPath.CLOUD,
            ttsModel = config.answerSpeechReserveModel,
            ttsVoice = config.answerSpeechReserveVoice,
        )
        val pcm = cloudSpeech(reserve, text, left)
        if (pcm.samples.isEmpty()) throw AnswerSpeechError("empty audio")
        val encodeLeft = speechLeftMs(modelDeadline())
        if (encodeLeft <= 0) throw AnswerSpeechError("no speech in time")
        return speechBounded(encodeLeft) { runBlocking { voice.encode(pcm) } }
    }

    private suspend fun speakPhone(voice: SpeechOut, text: String, locale: Locale): List<OpusPacket> {
        val left = speechLeftMs(deadlineMs)
        if (left <= 0) throw AnswerSpeechError("no speech in time")
        val packets = withTimeoutOrNull(left) { voice.speak(text, locale) } ?: throw AnswerSpeechError("no speech in time")
        if (packets.isEmpty()) throw AnswerSpeechError("empty audio")
        return packets
    }

    private suspend fun fallback(
        voice: SpeechOut,
        text: String,
        locale: Locale,
        pieceId: String,
        first: Exception,
        cancelled: () -> Boolean,
        emit: suspend (String, List<OpusPacket>) -> Unit,
    ): String {
        if (cancelled() || stopped) throw CancellationException("speech cancelled")
        val reserveSet = config.answerSpeechReserveModel.isNotBlank() && config.answerSpeechReserveVoice.isNotBlank()
        val state = (delivery[pieceId] ?: SpeechDelivery.NOT_SENT).name
        val next = speechFallbackStep(route.name, reserveSet, config.answerSpeechPhone, state, cancelled() || stopped)
        if (next == "STOP") {
            rememberFailure(pieceId, if (!speechRetryAllowed(cancelled(), state)) "delivery" else if (!reserveSet && route == SpeechRoute.CHOSEN) "no_reserve" else if (!config.answerSpeechPhone) "no_phone" else "failed")
            throw AnswerSpeechError(speechNote)
        }
        if (next == "RESERVE") {
            try {
                val packets = speakReserve(voice, text)
                route = SpeechRoute.RESERVE
                pieceOutcome[pieceId] = "reserve"
                note("Speech: reserve spoke after ${pieceWhy[pieceId] ?: lastWhy}")
                emit(pieceId, packets)
                return pieceId
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                if (cancelled()) throw CancellationException("speech cancelled")
                if (!speechRetryAllowed(false, (delivery[pieceId] ?: SpeechDelivery.NOT_SENT).name)) {
                    rememberFailure(pieceId, "delivery")
                    throw error
                }
                note("Speech: reserve failed (${safeSpeechWhy(error)})")
            }
        } else if (route == SpeechRoute.CHOSEN) {
            note("Speech: reserve is off")
        }
        if (next == "PHONE" || speechFallbackStep(if (next == "RESERVE") "RESERVE" else route.name, reserveSet, config.answerSpeechPhone, (delivery[pieceId] ?: SpeechDelivery.NOT_SENT).name, cancelled()) == "PHONE") {
            if (cancelled()) throw CancellationException("speech cancelled")
            try {
                val packets = speakPhone(voice, text, locale)
                route = SpeechRoute.PHONE
                pieceOutcome[pieceId] = "phone"
                note("Speech: phone spoke after ${pieceWhy[pieceId] ?: lastWhy}")
                emit(pieceId, packets)
                return pieceId
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                rememberFailure(pieceId, "failed")
                note("Speech: phone failed (${safeSpeechWhy(error)})")
                throw error
            }
        }
        rememberFailure(pieceId, if (!reserveSet && route == SpeechRoute.CHOSEN) "no_reserve" else if (!config.answerSpeechPhone) "no_phone" else "failed")
        throw AnswerSpeechError(speechNote)
    }
}

fun speechProblem(config: AssistantConfig): String {
    if (!answerSpeechActive(config)) return ""
    if (config.answerSpeechModel.isBlank() || config.answerSpeechVoice.isBlank()) return SPEECH_NEED_PAIR
    if (speechModeOf(config.answerSpeechModel) == AnswerSpeechMode.GPT_LIVE) return SPEECH_LIVE_LIMIT
    if (config.speechKeyFor(config.ttsBaseUrl).isBlank()) return SPEECH_NO_KEY
    if (!speechPairAllowed(config, config.answerSpeechModel, config.answerSpeechVoice)) return SPEECH_NEED_PAIR
    return ""
}
