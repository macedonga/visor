package com.macedonga.visor.core.assistant

import kotlin.concurrent.Volatile
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** HTTP `/v1/audio/speech` for a documented text-to-audio model. Live and Realtime ids never come here. */
internal class OpenAiSpeech(
    private val config: SpeechConfig,
    override val model: SpeechModel,
    override val voice: SpeechVoice,
) : AnswerSpeech {
    private val cancelled = ConcurrentHashMap<String, Boolean>()

    override suspend fun preview(text: String): SpeechPcm =
        synthesize("preview", "preview", text, speechNowMs() + 20_000)

    override suspend fun synthesize(turnId: String, pieceId: String, text: String, deadlineMs: Long): SpeechPcm {
        val key = "$turnId/$pieceId"
        if (cancelled[key] == true) throw CancellationException("speech cancelled")
        cancelled.remove(key)
        val left = speechLeftMs(deadlineMs)
        if (left <= 0) throw AnswerSpeechError("no speech in time")
        val pcm = withTimeoutOrNull(left) { request(text, left.toInt()) }
            ?: throw AnswerSpeechError("no speech in time")
        if (cancelled[key] == true) throw CancellationException("speech cancelled")
        if (pcm.samples.isEmpty()) throw AnswerSpeechError("empty audio")
        return pcm
    }

    override fun cancel(turnId: String, pieceId: String) {
        cancelled["$turnId/$pieceId"] = true
    }

    private suspend fun request(text: String, waitMs: Int): SpeechPcm = withContext(Dispatchers.IO) {
        val base = config.baseUrl.trim().trimEnd('/')
        if (base.isEmpty()) throw AnswerSpeechError("no speech service is set")
        if (speechModeOf(model.id) == AnswerSpeechMode.REALTIME || speechModeOf(model.id) == AnswerSpeechMode.GPT_LIVE) {
            throw AnswerSpeechError("${model.id} is not a Speech API model")
        }
        val headers = mutableMapOf("Content-Type" to "application/json")
        if (config.apiKey.isNotBlank()) headers["Authorization"] = "Bearer ${config.apiKey.trim()}"
        val body = JSONObject()
            .put("model", model.id)
            .put("voice", voice.id)
            .put("input", text)
            .put("response_format", "wav")
            .toString()
            .encodeToByteArray()
        val reply = try {
            speechHttp(
                "$base/audio/speech", headers, body,
                connectMs = waitMs.coerceAtMost(8_000).coerceAtLeast(1),
                readMs = waitMs.coerceAtLeast(1),
                waitMs = waitMs.toLong().coerceAtLeast(1),
            )
        } catch (cancel: CancellationException) {
            throw cancel
        }
        if (reply.code in 300..399) throw AnswerSpeechError("speech redirect refused")
        if (reply.code !in 200..299) throw AnswerSpeechError("speech HTTP ${reply.code}")
        val pcm = try {
            parseWav(reply.bytes)
        } catch (_: Exception) {
            throw AnswerSpeechError("damaged audio")
        }
        if (pcm.samples.isEmpty() || pcm.rate <= 0) throw AnswerSpeechError("empty audio")
        pcm
    }
}

internal fun answerSpeechFor(config: AssistantConfig): AnswerSpeech {
    if (!config.answerSpeech) throw AnswerSpeechError("answer speech is off")
    if (!isOpenAiSpeechUrl(config.ttsBaseUrl)) throw AnswerSpeechError(SPEECH_NEED_OPENAI)
    val speech = config.speechConfig()
    if (speech.model.isBlank() || speech.voice.isBlank()) throw AnswerSpeechError(SPEECH_NEED_PAIR)
    if (speech.apiKey.isBlank()) throw AnswerSpeechError(SPEECH_NO_KEY)
    if (speechModeOf(speech.model) == AnswerSpeechMode.GPT_LIVE) throw AnswerSpeechError(SPEECH_LIVE_LIMIT)
    val model = knownSpeechModel(speech) ?: throw AnswerSpeechError("${speech.model} is not a known speech model")
    if (model.mode == AnswerSpeechMode.GPT_LIVE) throw AnswerSpeechError(SPEECH_LIVE_LIMIT)
    if (speech.voice !in openAiSpeechVoices(model.id)) {
        throw AnswerSpeechError(SPEECH_NEED_PAIR)
    }
    val voice = SpeechVoice(speech.voice)
    return when (model.mode) {
        AnswerSpeechMode.SPEECH -> OpenAiSpeech(speech, model, voice)
        AnswerSpeechMode.REALTIME -> OpenAiRealtimeSpeech(speech, model, voice)
        AnswerSpeechMode.GPT_LIVE -> throw AnswerSpeechError(SPEECH_LIVE_LIMIT)
    }
}

/** A real answer cancels a preview already under way, and a preview does not start over a real answer. */
object SpeechPreviewGate {
    private val lock = Any()
    @Volatile var answerActive: Boolean = false
        private set
    private var answerToken: Int = 0
    private var previewToken: Int = 0
    private var previewJob: Job? = null
    private var stopPreview: (() -> Unit)? = null

    fun answerStarted(): Int = synchronized(lock) {
        answerToken += 1
        answerActive = true
        val job = previewJob
        val stop = stopPreview
        previewToken += 1
        previewJob = null
        stopPreview = null
        job?.cancel()
        stop?.invoke()
        answerToken
    }

    fun answerEnded(token: Int) = synchronized(lock) {
        if (token == answerToken) answerActive = false
    }

    fun answerStopped() = synchronized(lock) {
        answerActive = false
    }

    fun bindPreview(job: Job?, stop: (() -> Unit)? = null): Int = synchronized(lock) {
        previewToken += 1
        previewJob = job
        stopPreview = stop
        previewToken
    }

    fun bindPreviewStop(token: Int, stop: () -> Unit) = synchronized(lock) {
        if (token == previewToken) stopPreview = stop
    }

    /** Starts playback only while [token] still owns the preview and no answer has taken over. */
    fun startPreviewPlayback(token: Int, start: () -> Unit): Boolean = synchronized(lock) {
        if (token != previewToken || answerActive) return false
        start()
        true
    }

    fun clearPreview(token: Int) = synchronized(lock) {
        if (token != previewToken) return
        previewJob = null
        stopPreview = null
    }

    fun cancelPreview() {
        var job: Job? = null
        var stop: (() -> Unit)? = null
        synchronized(lock) {
            previewToken += 1
            job = previewJob
            stop = stopPreview
            previewJob = null
            stopPreview = null
        }
        job?.cancel()
        stop?.invoke()
    }

    fun previewToken(): Int = synchronized(lock) { previewToken }

    fun ownsPreview(token: Int): Boolean = synchronized(lock) { token == previewToken && !answerActive }
}

internal suspend fun previewAnswerSpeech(config: AssistantConfig, text: String, token: Int = 0): SpeechPcm {
    if (SpeechPreviewGate.answerActive) throw CancellationException("answer speaking")
    val owner = if (token != 0) token else SpeechPreviewGate.bindPreview(kotlin.coroutines.coroutineContext[Job])
    try {
        if (!speechPreviewOwned(owner)) throw CancellationException("preview cancelled")
        val pcm = if (!answerSpeechActive(config)) cloudSpeech(config, text) else {
            val speech = answerSpeechFor(config)
            try {
                speech.preview(text)
            } finally {
                speech.closeTurn("preview")
            }
        }
        if (!speechPreviewOwned(owner)) throw CancellationException("preview cancelled")
        return pcm
    } catch (error: Exception) {
        SpeechPreviewGate.clearPreview(owner)
        throw error
    }
}

fun clearSpeechPreview(token: Int) = SpeechPreviewGate.clearPreview(token)

fun bindSpeechPreviewStop(token: Int, stop: () -> Unit) = SpeechPreviewGate.bindPreviewStop(token, stop)

fun speechPreviewToken(): Int = SpeechPreviewGate.previewToken()

fun startSpeechPreviewPlayback(token: Int, start: () -> Unit): Boolean = SpeechPreviewGate.startPreviewPlayback(token, start)

fun cancelSpeechPreview() = SpeechPreviewGate.cancelPreview()

fun speechPreviewOwned(token: Int): Boolean = SpeechPreviewGate.ownsPreview(token)
