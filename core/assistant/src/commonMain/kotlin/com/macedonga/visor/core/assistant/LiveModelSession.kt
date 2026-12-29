@file:OptIn(ExperimentalAtomicApi::class)

package com.macedonga.visor.core.assistant

import com.macedonga.visor.core.assistant.mcp.ToolAction
import com.macedonga.visor.core.protocol.currentTimeMillis
import com.macedonga.visor.core.protocol.nanoTime
import kotlin.concurrent.Volatile
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.decrementAndFetch
import kotlin.concurrent.atomics.incrementAndFetch
import kotlin.io.encoding.Base64
import kotlin.math.abs
import kotlin.uuid.Uuid
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

internal fun toWsBase(httpBase: String): String {
    val s = httpBase.trim().trimEnd('/')
    return when {
        s.startsWith("wss://", ignoreCase = true) || s.startsWith("ws://", ignoreCase = true) -> s
        s.startsWith("https://", ignoreCase = true) -> "wss://" + s.substring(8)
        s.startsWith("http://", ignoreCase = true) -> "ws://" + s.substring(7)
        else -> "wss://$s"
    }
}

/**
 * Whether the wearer talks, from the microphone's level against the noise around them. It errs towards talking: that
 * costs a few pictures, where a missed word costs an answer about an old view.
 */
private class VoiceLevel {
    private var noise = QUIET / 2.0
    @Volatile
    private var loudAt = nanoTime() / 1_000_000

    /** From the first loud sound until a moment after the last. */
    val talking: Boolean get() = nanoTime() / 1_000_000 - loudAt < HANG_MS

    /** Takes in 16 kHz audio; true when speech begins with it. */
    fun hear(samples: ShortArray): Boolean {
        val level = samples.sumOf { abs(it.toInt()) }.toDouble() / samples.size
        // Down at once in a pause, and up slowly, so that a long sentence does not count as noise.
        noise = if (level < noise) (noise + level) / 2 else noise * (1 + samples.size * RISE_A_SAMPLE)
        noise = noise.coerceAtLeast(FLOOR)
        if (level < maxOf(QUIET, noise * 1.5)) return false
        val began = !talking
        loudAt = nanoTime() / 1_000_000
        return began
    }

    private companion object {
        const val QUIET = 100.0
        const val FLOOR = 10.0
        const val HANG_MS = 2_000L
        // A tenth more each second.
        const val RISE_A_SAMPLE = 0.1 / 16_000
    }
}

/**
 * A bidirectional WebSocket audio-to-audio session for Live AI across Gemini Live (`BidiGenerateContent`),
 * OpenAI GPT-Live (`/v1/live/sessions`), and OpenAI / Grok / compatible Realtime (`/v1/realtime`).
 */
internal class LiveModelSession(
    parentScope: CoroutineScope,
    private val config: AssistantConfig,
    private val locale: Locale,
    private val toolset: LiveToolset,
    private val playout: LivePlayout,
    private val frameProvider: suspend () -> ByteArray?,
    private val onSessionFailed: (String) -> Unit = {},
    private val wsUrlOverride: String? = null,
) : LiveSession {
    private val provider = checkNotNull(config.liveProvider) { "no live provider set" }
    private val model = config.effectiveLiveModel
    private val voice = config.effectiveLiveVoice
    private val key = config.effectiveLiveKey
    private val api = config.effectiveLiveApi
    private val protocol = liveProtocolFor(provider, model)
    private val takesPictures = provider != Provider.GROK
    private val vision = config.vision && takesPictures
    private val webSearch = config.liveWebSearch && provider in Provider.liveSearchers

    private val scope = CoroutineScope(parentScope.coroutineContext + SupervisorJob(parentScope.coroutineContext[Job]))
    private val inputRate = if (protocol == LiveProtocol.GEMINI) 16_000 else 24_000
    private val micResampler = PcmResampler(16_000, inputRate)

    // Coalesce microphone audio to ~40 ms frames and hold early speech while the handshake finishes.
    private val micLock = Any()
    private val minSendBytes = inputRate / 25 * 2
    private var micStaging = ByteArray(0)
    private val earlyAudio = ArrayDeque<ByteArray>()
    private var earlyBytes = 0

    @Volatile
    private var ws: WebSocket? = null
    @Volatile
    private var readyDeferred = CompletableDeferred<Unit>()
    @Volatile
    private var ready = false
    // The tries to get a dropped Gemini session back, counted from the last connection that held.
    private var reconnects = 0
    private var readyAtMs = 0L
    private val closed = AtomicBoolean(false)
    private var videoJob: Job? = null
    private var idleTurnJob: Job? = null
    @Volatile
    private var lastAudioDeltaMs = 0L
    private val activeToolCalls = AtomicInt(0)

    @Volatile
    private var resumptionHandle: String? = null
    @Volatile
    private var latestFrame: ByteArray? = null
    private var legacyRealtimeRetried = false
    private var carryByte = -1
    @Volatile
    private var lastVisionSentMs = 0L
    private val mic = VoiceLevel()
    // Speech began, or Gemini is ready again: it wants to see the view now.
    private val wantsFrame = Channel<Unit>(Channel.CONFLATED)

    private class TurnState(
        val id: String = Uuid.random().toString(),
        val startedAt: Long = currentTimeMillis(),
        var photo: ByteArray? = null,
    ) {
        val question = StringBuilder()
        val answer = StringBuilder()
        val remembered = ArrayList<String>()
        val actions = ArrayList<ToolAction>()
        var lastItemId = ""
        var itemStart = 0
        var audioSent = false
        var done = false
    }

    private data class CallSpec(val id: String, val name: String, val arguments: String)

    // Of OpenAI Realtime and those like it: the response being generated, and those the wearer talked over, whose late
    // events are not a new answer's.
    @Volatile
    private var response = ""
    private val cutResponses = HashSet<String>()
    // The wearer talks, and the server answers once they stop.
    @Volatile
    private var talkedOver = false

    // When Gemini said its reply was interrupted, until that reply's own turnComplete; 0 for none.
    private var cutAt = 0L

    private data class Pushed(val turnId: String, val samples: ShortArray, val question: String, val answer: String)

    private val stateLock = Any()
    private var currentTurn: TurnState? = null
    private val pendingCalls = LinkedHashMap<String, CallSpec>()
    private val handledCallIds: MutableSet<String> = concurrentSet()
    private val geminiToolJobs = HashMap<String, Job>()

    /** Opens the WebSocket and waits for the session handshake (`setupComplete`, `session.started`, or `session.updated`). */
    override suspend fun start() {
        connect()
        // A plain error, not a cancellation: the caller falls back to speech recognition on it.
        withTimeoutOrNull(HANDSHAKE_TIMEOUT_MS) { readyDeferred.await() }
            ?: throw LiveModelSilent("no handshake in ${HANDSHAKE_TIMEOUT_MS / 1000} s")
        if (vision) {
            videoJob = scope.launch { refreshFrames() }
        }
    }

    /** 16 kHz mono PCM from the glasses' s0 Opus microphone stream. */
    override fun hearPcm16k(samples: ShortArray) {
        if (closed.load() || samples.isEmpty()) return
        val bytes = synchronized(micLock) {
            if (mic.hear(samples)) wantsFrame.trySend(Unit)
            val resampled = micResampler.push(samples)
            if (resampled.isEmpty()) return
            micStaging += pcmToBytes(resampled)
            if (micStaging.size < minSendBytes) return
            val chunk = micStaging
            micStaging = ByteArray(0)
            if (!ready) {
                while (earlyBytes + chunk.size > MAX_EARLY_BYTES && earlyAudio.isNotEmpty()) {
                    earlyBytes -= earlyAudio.removeFirst().size
                }
                earlyAudio.addLast(chunk)
                earlyBytes += chunk.size
                return
            }
            chunk
        }
        sendAudioChunk(bytes)
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        ready = false
        videoJob?.cancel()
        idleTurnJob?.cancel()
        val socket = ws
        ws = null
        if (socket != null) {
            if (protocol == LiveProtocol.OPENAI_GPT_LIVE) {
                runCatching { socket.send(JSONObject().put("type", "session.close").toString()) }
            }
            runCatching { socket.close(1000, null) }
        }
        synchronized(stateLock) { geminiToolJobs.clear() }
        playout.interrupt()
        scope.cancel()
    }

    private fun connect() {
        if (closed.load()) return
        ready = false
        readyDeferred = CompletableDeferred()
        val url = wsUrlOverride ?: when (protocol) {
            LiveProtocol.GEMINI -> GEMINI_WS_URL
            LiveProtocol.OPENAI_GPT_LIVE -> "${toWsBase(api)}/live/sessions"
            LiveProtocol.OPENAI_REALTIME -> "${toWsBase(api)}/realtime?model=" + urlEncode(model)
        }
        val headers = when {
            key.isBlank() -> emptyMap()
            protocol == LiveProtocol.GEMINI -> mapOf("x-goog-api-key" to key)
            else -> mapOf("Authorization" to "Bearer $key")
        }
        playout.note("Live AI: connecting to ${provider.title.ifEmpty { "server" }} ($model)")
        val socket = openWebSocket(url, headers, Listener())
        ws = socket
        // Closed meanwhile: nothing holds this socket any more.
        if (closed.load()) socket.close(1000, null)
    }

    /** A session that had started lost its connection. Gemini takes it up again on a new one; any other is over. */
    private fun dropped(detail: String) {
        ws = null
        ready = false
        cutAt = 0
        // What the reply had so far is still spoken, and its stream then ends.
        finishModelTurn()
        if (protocol != LiveProtocol.GEMINI) {
            playout.note("Live AI: the live connection is gone ($detail)")
            onSessionFailed(detail)
            return
        }
        if (nanoTime() / 1_000_000 - readyAtMs > HELD_MS) reconnects = 0
        playout.note("Live AI: reconnecting to Gemini ($detail)")
        scope.launch { reconnect(detail) }
    }

    private suspend fun reconnect(why: String) {
        var detail = why
        val since = nanoTime() / 1_000_000
        while (reconnects < RECONNECT_WAITS_MS.size && nanoTime() / 1_000_000 - since < RECONNECT_MS) {
            delay(RECONNECT_WAITS_MS[reconnects++])
            try {
                connect()
                if (withTimeoutOrNull(HANDSHAKE_TIMEOUT_MS) { readyDeferred.await() } != null) return
                detail = "no handshake"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                detail = e.message ?: e::class.simpleName.orEmpty()
            }
            val failed = ws
            ws = null
            ready = false
            failed?.close(1000, null)
            playout.note("Live AI: could not reconnect ($detail)")
        }
        onSessionFailed(detail)
    }

    /** The server turned a handshake down, maybe for its handle: the next try starts a new conversation. */
    private fun refused(why: String, cause: Throwable? = null) {
        resumptionHandle = null
        readyDeferred.completeExceptionally(IllegalStateException(why, cause))
    }

    private inner class Listener : WebSocketListener {
        private var updateSent = false

        override fun onOpen(webSocket: WebSocket) {
            if (closed.load()) return
            when (protocol) {
                LiveProtocol.GEMINI -> sendGeminiSetup(webSocket)
                LiveProtocol.OPENAI_GPT_LIVE -> sendGptLiveStart(webSocket)
                LiveProtocol.OPENAI_REALTIME -> {
                    // OpenAI and Grok send session.created first; if a compatible server stays quiet, send session.update anyway.
                    scope.launch {
                        delay(700)
                        if (!closed.load() && ws === webSocket && !updateSent) {
                            updateSent = true
                            sendRealtimeUpdate(webSocket, legacy = false)
                        }
                    }
                }
            }
        }

        // Gemini BidiGenerateContent delivers UTF-8 JSON inside binary WebSocket frames.
        override fun onMessage(webSocket: WebSocket, text: String) = handleMessage(webSocket, text) { updateSent = true }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            // Not with their code: some, such as 1005, may not be sent, and an unanswered close never ends.
            webSocket.close(1000, null)
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            if (closed.load() || ws !== webSocket) return
            val detail = reason.ifBlank { "code $code" }
            if (ready) dropped(detail) else refused("connection closed ($detail)")
        }

        override fun onFailure(webSocket: WebSocket, error: Throwable, status: Int?) {
            if (closed.load() || ws !== webSocket) return
            val detail = status?.let { "HTTP $it" } ?: (error.message ?: error::class.simpleName.orEmpty())
            when {
                ready -> dropped(detail)
                status != null && status in 400..499 && status != 429 -> refused(detail, error)
                else -> readyDeferred.completeExceptionally(IllegalStateException(detail, error))
            }
        }
    }

    private fun markReady() {
        if (closed.load()) return
        val pending = synchronized(micLock) {
            ready = true
            val copy = earlyAudio.toList()
            earlyAudio.clear()
            earlyBytes = 0
            copy
        }
        readyAtMs = nanoTime() / 1_000_000
        readyDeferred.complete(Unit)
        playout.note("Live AI: $model is listening")
        for (chunk in pending) sendAudioChunk(chunk)
        wantsFrame.trySend(Unit)
    }

    private fun sendAudioChunk(pcmBytes: ByteArray) {
        val socket = ws ?: return
        if (!ready || closed.load() || pcmBytes.isEmpty()) return
        val b64 = Base64.encode(pcmBytes)
        val msg = when (protocol) {
            LiveProtocol.GEMINI -> JSONObject().put(
                "realtimeInput",
                JSONObject().put("audio", JSONObject().put("mimeType", "audio/pcm;rate=16000").put("data", b64)),
            )
            LiveProtocol.OPENAI_GPT_LIVE -> JSONObject().put("type", "session.input_audio.append").put("audio", b64)
            LiveProtocol.OPENAI_REALTIME -> JSONObject().put("type", "input_audio_buffer.append").put("audio", b64)
        }
        socket.send(msg.toString())
    }

    /** Keeps [latestFrame] fresh. Gemini is sent each: one a second while the wearer talks, fewer in silence, the next at once as they start. */
    private suspend fun refreshFrames() {
        while (scope.isActive && !closed.load()) {
            val jpeg = runCatching { frameProvider() }.getOrNull()
            if (jpeg != null) {
                latestFrame = jpeg
                val socket = ws
                if (protocol == LiveProtocol.GEMINI && ready && socket != null) {
                    val b64 = Base64.encode(jpeg)
                    val msg = JSONObject().put(
                        "realtimeInput",
                        JSONObject().put("video", JSONObject().put("mimeType", "image/jpeg").put("data", b64)),
                    )
                    socket.send(msg.toString())
                }
            }
            delay(FRAME_MS)
            if (protocol == LiveProtocol.GEMINI && !mic.talking) withTimeoutOrNull(SILENT_FRAME_MS) { wantsFrame.receive() }
        }
    }

    // --- Handshakes ----------------------------------------------------------

    private fun sendGeminiSetup(socket: WebSocket) {
        val modelId = "models/" + model.removePrefix("models/")
        val genConfig = JSONObject().put("responseModalities", JSONArray().put("AUDIO"))
        if (voice.isNotBlank()) {
            genConfig.put(
                "speechConfig",
                JSONObject().put("voiceConfig", JSONObject().put("prebuiltVoiceConfig", JSONObject().put("voiceName", voice))),
            )
        }
        // Only thinking variants accept thinkingConfig; plain gemini-3.8-live rejects it.
        if ("thinking" in modelId.lowercase()) {
            genConfig.put("thinkingConfig", JSONObject().put("thinkingLevel", "low"))
        }
        val tools = JSONArray()
        if (webSearch) tools.put(JSONObject().put("googleSearch", JSONObject()))
        if (toolset.geminiDeclarations.length() > 0) {
            tools.put(JSONObject().put("functionDeclarations", toolset.geminiDeclarations))
        }
        val setup = JSONObject()
            .put("model", modelId)
            .put("generationConfig", genConfig)
            .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", toolset.instructions))))
            .put("inputAudioTranscription", JSONObject())
            .put("outputAudioTranscription", JSONObject())
            .put("contextWindowCompression", JSONObject().put("slidingWindow", JSONObject()))
            .put("sessionResumption", JSONObject().apply { resumptionHandle?.let { put("handle", it) } })
        if (tools.length() > 0) setup.put("tools", tools)
        socket.send(JSONObject().put("setup", setup).toString())
    }

    private fun sendGptLiveStart(socket: WebSocket) {
        val voicePrompt = "You are the voice of Visor in a pair of Meta smart glasses. Speak naturally and concisely in " +
            "${locale.getDisplayLanguage(ENGLISH)}, matching the language the wearer speaks. No lists, markdown, emoji or URLs. " +
            "Rely on your responses backend whenever tools, memories, web search or the camera view are needed."
        val audio = JSONObject().put("format", JSONObject().put("type", "audio/pcm").put("rate", 24_000))
        if (voice.isNotBlank()) audio.put("output", JSONObject().put("voice", voice))
        val delegationModel = config.model.takeIf { config.provider == Provider.OPENAI && it.isNotBlank() && !isLiveModelId(it) }
            ?: DEFAULT_GPT_LIVE_BACKEND
        val responsesTools = JSONArray()
        if (webSearch) responsesTools.put(JSONObject().put("type", "web_search"))
        for (i in 0 until toolset.openAiTools.length()) responsesTools.put(toolset.openAiTools.get(i))
        val responses = JSONObject()
            .put("model", delegationModel)
            .put("instructions", toolset.instructions)
        if (responsesTools.length() > 0) responses.put("tools", responsesTools).put("tool_choice", "auto")
        val session = JSONObject()
            .put("model", model)
            .put("instructions", voicePrompt)
            .put("audio", audio)
            .put("delegation", JSONObject().put("type", "responses").put("responses", responses))
        socket.send(JSONObject().put("type", "session.start").put("session", session).toString())
    }

    private fun sendRealtimeUpdate(socket: WebSocket, legacy: Boolean) {
        val session = when {
            provider == Provider.GROK -> {
                val tools = JSONArray()
                if (webSearch) tools.put(JSONObject().put("type", "web_search"))
                for (i in 0 until toolset.openAiTools.length()) tools.put(toolset.openAiTools.get(i))
                JSONObject()
                    .put("instructions", toolset.instructions)
                    .put("turn_detection", JSONObject().put("type", "server_vad"))
                    .put(
                        "audio",
                        JSONObject()
                            .put("input", JSONObject().put("format", JSONObject().put("type", "audio/pcm").put("rate", 24_000)))
                            .put("output", JSONObject().put("format", JSONObject().put("type", "audio/pcm").put("rate", 24_000))),
                    )
                    .apply {
                        if (voice.isNotBlank()) put("voice", voice)
                        if (tools.length() > 0) put("tools", tools)
                    }
            }
            legacy -> {
                JSONObject()
                    .put("modalities", JSONArray().put("text").put("audio"))
                    .put("instructions", toolset.instructions)
                    .put("input_audio_format", "pcm16")
                    .put("output_audio_format", "pcm16")
                    .put("turn_detection", JSONObject().put("type", "server_vad"))
                    .apply {
                        if (voice.isNotBlank()) put("voice", voice)
                        if (toolset.openAiTools.length() > 0) put("tools", toolset.openAiTools).put("tool_choice", "auto")
                    }
            }
            else -> {
                val inputAudio = JSONObject()
                    .put("format", JSONObject().put("type", "audio/pcm").put("rate", 24_000))
                    .put("turn_detection", JSONObject().put("type", "semantic_vad"))
                if (provider == Provider.OPENAI) {
                    inputAudio.put("transcription", JSONObject().put("model", "gpt-4o-mini-transcribe"))
                }
                val outputAudio = JSONObject().put("format", JSONObject().put("type", "audio/pcm").put("rate", 24_000))
                if (voice.isNotBlank()) outputAudio.put("voice", voice)
                JSONObject()
                    .put("type", "realtime")
                    .put("output_modalities", JSONArray().put("audio"))
                    .put("instructions", toolset.instructions)
                    .put("audio", JSONObject().put("input", inputAudio).put("output", outputAudio))
                    .apply {
                        if (toolset.openAiTools.length() > 0) put("tools", toolset.openAiTools).put("tool_choice", "auto")
                    }
            }
        }
        socket.send(JSONObject().put("type", "session.update").put("session", session).toString())
    }

    // --- Incoming events -----------------------------------------------------

    private fun handleMessage(socket: WebSocket, raw: String, markUpdateSent: () -> Unit) {
        if (closed.load() || socket !== ws || raw.isBlank()) return
        val json = runCatching { JSONObject(raw) }.getOrNull() ?: return
        when (protocol) {
            LiveProtocol.GEMINI -> handleGemini(socket, json)
            LiveProtocol.OPENAI_GPT_LIVE -> handleGptLive(socket, json)
            LiveProtocol.OPENAI_REALTIME -> handleRealtime(socket, json, markUpdateSent)
        }
    }

    private fun handleGemini(socket: WebSocket, json: JSONObject) {
        if (json.has("setupComplete")) {
            markReady()
            return
        }
        json.optJSONObject("error")?.let { err ->
            val msg = err.optString("message").ifEmpty { err.toString() }
            if (!readyDeferred.isCompleted) refused(msg) else playout.note("Live AI: Gemini error: $msg")
            return
        }
        json.optJSONObject("sessionResumptionUpdate")?.let { upd ->
            upd.optString("newHandle").takeIf { it.isNotEmpty() }?.let { resumptionHandle = it }
        }
        json.optJSONObject("goAway")?.let {
            // Between questions the move costs nothing. During one, the server's own close brings it.
            val busy = synchronized(stateLock) { currentTurn?.done == false } || activeToolCalls.load() > 0 || playout.isSpeaking || mic.talking
            if (resumptionHandle != null && !busy) {
                dropped("the server closes this connection soon")
                socket.close(1000, null)
                return
            }
        }
        json.optJSONObject("serverContent")?.let { sc ->
            if (sc.optBoolean("interrupted")) {
                interruptTurn()
                cutAt = nanoTime() / 1_000_000
            }
            sc.optJSONObject("inputTranscription")?.optString("text")?.takeIf { it.isNotEmpty() }?.let { delta ->
                // Speech too quiet for the level.
                if (!mic.talking) wantsFrame.trySend(Unit)
                appendUserTranscript(delta, replace = false)
            }
            // An interrupted reply still ends with a turnComplete of its own; what comes of it before that is dropped.
            val late = cutAt != 0L && nanoTime() / 1_000_000 - cutAt < LATE_MS
            if (!late) {
                sc.optJSONObject("outputTranscription")?.optString("text")?.takeIf { it.isNotEmpty() }?.let { delta ->
                    cutAt = 0
                    appendAssistantTranscript(delta, replace = false)
                }
                sc.optJSONObject("modelTurn")?.optJSONArray("parts")?.objects()?.forEach { part ->
                    val inline = part.optJSONObject("inlineData") ?: return@forEach
                    if (inline.optString("mimeType").startsWith("audio/pcm")) {
                        val b64 = inline.optString("data")
                        cutAt = 0
                        if (b64.isNotEmpty()) emitPcmBytes(DECODE.decode(b64), 24_000)
                    }
                }
            }
            if (sc.optBoolean("turnComplete")) {
                if (cutAt == 0L) finishModelTurn()
                cutAt = 0
            }
        }
        json.optJSONObject("toolCallCancellation")?.optJSONArray("ids")?.let { ids ->
            for (i in 0 until ids.length()) {
                val id = ids.getString(i)
                handledCallIds += id
                synchronized(stateLock) { geminiToolJobs.remove(id) }?.cancel()
            }
        }
        json.optJSONObject("toolCall")?.optJSONArray("functionCalls")?.objects()?.takeIf { it.isNotEmpty() }?.let { calls ->
            activeToolCalls.incrementAndFetch()
            val callIds = calls.mapNotNull { it.optString("id").takeIf(String::isNotEmpty) }
            val job = scope.launch {
                try {
                    val responses = JSONArray()
                    for (call in calls) {
                        val name = call.optString("name")
                        val id = call.optString("id")
                        // Gemini took it back: the wearer talked over it.
                        if (id in handledCallIds) continue
                        val args = call.optJSONObject("args") ?: JSONObject()
                        val outcome = runToolAndRecord(name, args)
                        if (id in handledCallIds) continue
                        if (!outcome.result.isError) {
                            for (pic in outcome.result.pictures) {
                                val mediaMsg = JSONObject().put(
                                    "realtimeInput",
                                    JSONObject().put("video", JSONObject().put("mimeType", "image/jpeg").put("data", Base64.encode(pic))),
                                )
                                if (socket === ws) socket.send(mediaMsg.toString())
                            }
                        }
                        val text = outcome.result.text
                        val res = JSONObject()
                            .put("name", name)
                            .put("response", JSONObject().put(if (outcome.result.isError) "error" else "result", text))
                        if (id.isNotEmpty()) res.put("id", id)
                        responses.put(res)
                    }
                    // On another connection the session knows nothing of these calls.
                    if (responses.length() > 0 && socket === ws) {
                        socket.send(JSONObject().put("toolResponse", JSONObject().put("functionResponses", responses)).toString())
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    playout.note("Live AI: tool execution failed: ${e.message}")
                } finally {
                    synchronized(stateLock) { callIds.forEach { geminiToolJobs.remove(it) } }
                    activeToolCalls.decrementAndFetch()
                }
            }
            synchronized(stateLock) {
                for (id in callIds) {
                    if (id in handledCallIds) job.cancel() else geminiToolJobs[id] = job
                }
            }
        }
    }

    private fun handleGptLive(socket: WebSocket, json: JSONObject) {
        when (json.optString("type")) {
            "session.started" -> markReady()
            "session.input_transcript.delta" -> {
                val delta = json.optString("delta")
                if (delta.isNotEmpty()) {
                    val wasNew = isFreshUserTurn()
                    if (wasNew && playout.isSpeaking) interruptTurn()
                    appendUserTranscript(delta, replace = false)
                    if (wasNew && vision) sendVisionFrame(socket, "response.item.create")
                }
            }
            "session.output_transcript.delta" -> {
                val delta = json.optString("delta")
                if (delta.isNotEmpty()) appendAssistantTranscript(delta, replace = false)
            }
            "session.output_audio.delta" -> {
                val b64 = json.optString("audio").ifEmpty { json.optString("delta") }
                if (b64.isNotEmpty()) {
                    emitPcmBytes(DECODE.decode(b64), 24_000)
                    scheduleGptLiveTurnEnd()
                }
            }
            "response.event" -> {
                val ev = json.optJSONObject("event") ?: return
                when (ev.optString("type")) {
                    "response.output_item.done" -> collectFunctionCall(ev.optJSONObject("item"))
                    "response.done" -> {
                        ev.optJSONObject("response")?.optJSONArray("output")?.objects()?.forEach(::collectFunctionCall)
                        val calls = drainPendingCalls()
                        if (calls.isNotEmpty()) {
                            runOpenAiToolCalls(socket, calls, itemCreateType = "response.item.create")
                        }
                    }
                }
            }
            "error" -> {
                val msg = json.optJSONObject("error")?.optString("message").orEmpty().ifEmpty { json.toString() }
                if (!readyDeferred.isCompleted) readyDeferred.completeExceptionally(IllegalStateException(msg))
                else playout.note("Live AI: $msg")
            }
        }
    }

    private fun handleRealtime(socket: WebSocket, json: JSONObject, markUpdateSent: () -> Unit) {
        val type = json.optString("type")
        if (type.startsWith("response.") && ofCutResponse(type, json)) return
        when (type) {
            "session.created" -> {
                markUpdateSent()
                sendRealtimeUpdate(socket, legacy = false)
                // Minimal compatible servers may not emit session.updated; mark ready shortly if no error came.
                scope.launch {
                    delay(1_200)
                    if (!closed.load() && ws === socket && !readyDeferred.isCompleted) markReady()
                }
            }
            "session.updated" -> markReady()
            "input_audio_buffer.speech_started" -> {
                val answering = playout.isSpeaking || response.isNotEmpty()
                val cut = interruptTurn()
                if (answering) socket.send(JSONObject().put("type", "response.cancel").toString())
                if (response.isNotEmpty()) {
                    cutResponses += response
                    response = ""
                    synchronized(stateLock) { pendingCalls.clear() }
                }
                talkedOver = true
                // The model takes what was not heard as said, unless it is told. Only OpenAI's servers are known to take this.
                if (provider == Provider.OPENAI) cut.filter { it.item.isNotEmpty() }.forEach { sendTruncate(socket, it) }
                startNewUserTurn()
                if (vision) sendVisionFrame(socket, "conversation.item.create")
            }
            "conversation.item.input_audio_transcription.delta" -> {
                val delta = json.optString("delta")
                if (delta.isNotEmpty()) appendUserTranscript(delta, replace = false, itemId = json.optString("item_id"))
            }
            "conversation.item.input_audio_transcription.completed" -> {
                val text = json.optString("transcript").trim()
                if (text.isNotEmpty()) appendUserTranscript(text, replace = true, itemId = json.optString("item_id"))
            }
            "response.output_audio_transcript.delta", "response.audio_transcript.delta" -> {
                val delta = json.optString("delta")
                if (delta.isNotEmpty()) appendAssistantTranscript(delta, replace = false)
            }
            "response.output_audio_transcript.done", "response.audio_transcript.done" -> {
                val text = json.optString("transcript").trim()
                if (text.isNotEmpty()) appendAssistantTranscript(text, replace = true)
            }
            "response.output_audio.delta", "response.audio.delta" -> {
                val b64 = json.optString("delta")
                if (b64.isNotEmpty()) emitPcmBytes(DECODE.decode(b64), 24_000, json.optString("item_id"))
            }
            "response.output_audio.done", "response.audio.done" -> {
                synchronized(stateLock) { currentTurn?.id }?.let(playout::finishAudio)
            }
            "response.output_item.done" -> collectFunctionCall(json.optJSONObject("item"))
            "response.function_call_arguments.done" -> {
                val callId = json.optString("call_id")
                val name = json.optString("name")
                if (callId.isNotEmpty() && name.isNotEmpty()) {
                    synchronized(stateLock) {
                        if (callId !in handledCallIds) pendingCalls[callId] = CallSpec(callId, name, json.optString("arguments"))
                    }
                }
            }
            "response.done" -> {
                json.optJSONObject("response")?.optJSONArray("output")?.objects()?.forEach(::collectFunctionCall)
                val calls = drainPendingCalls()
                if (calls.isNotEmpty()) {
                    runOpenAiToolCalls(socket, calls, itemCreateType = "conversation.item.create")
                } else {
                    finishModelTurn()
                }
            }
            "error" -> {
                val msg = json.optJSONObject("error")?.optString("message").orEmpty().ifEmpty { json.toString() }
                if (!ready && !legacyRealtimeRetried && provider != Provider.GROK &&
                    ("session.type" in msg || "output_modalities" in msg || "unknown_parameter" in msg.lowercase())
                ) {
                    legacyRealtimeRetried = true
                    sendRealtimeUpdate(socket, legacy = true)
                    return
                }
                if (!readyDeferred.isCompleted) readyDeferred.completeExceptionally(IllegalStateException(msg))
                else if ("cancellation failed" !in msg.lowercase() && "no active response" !in msg.lowercase()) {
                    playout.note("Live AI: $msg")
                }
            }
        }
    }

    /** Whether a response.* event is of a response the wearer talked over. Of any other, it says which is being generated. */
    private fun ofCutResponse(type: String, json: JSONObject): Boolean {
        val body = json.optJSONObject("response")
        val id = json.optString("response_id").ifEmpty { body?.optString("id").orEmpty() }
        val done = type == "response.done"
        if (id in cutResponses) {
            if (done) cutResponses -= id
            return true
        }
        response = if (done) "" else id
        // Cancelled, and so interrupted, even when the server gives no ids.
        if (done && body?.optString("status") == "cancelled") return true
        talkedOver = false
        return false
    }

    private fun sendTruncate(socket: WebSocket, cut: CutAudio) {
        socket.send(
            JSONObject().put("type", "conversation.item.truncate").put("item_id", cut.item).put("content_index", 0)
                .put("audio_end_ms", cut.heardMs).toString(),
        )
    }

    // --- Turn, vision & tool helpers -----------------------------------------

    private fun collectFunctionCall(item: JSONObject?) {
        if (item == null || item.optString("type") != "function_call") return
        val callId = item.optString("call_id").ifEmpty { item.optString("id") }
        val name = item.optString("name")
        if (callId.isEmpty() || name.isEmpty()) return
        synchronized(stateLock) {
            if (callId !in handledCallIds) {
                pendingCalls[callId] = CallSpec(callId, name, item.optString("arguments"))
            }
        }
    }

    private fun drainPendingCalls(): List<CallSpec> = synchronized(stateLock) {
        if (pendingCalls.isEmpty()) return emptyList()
        val list = pendingCalls.values.toList()
        pendingCalls.clear()
        list.forEach { handledCallIds += it.id }
        list
    }

    private fun runOpenAiToolCalls(socket: WebSocket, calls: List<CallSpec>, itemCreateType: String) {
        activeToolCalls.incrementAndFetch()
        scope.launch {
            try {
                val pictures = ArrayList<Pair<String, ByteArray>>()
                for (call in calls) {
                    val args = runCatching { JSONObject(call.arguments) }.getOrDefault(JSONObject())
                    val outcome = runToolAndRecord(call.name, args)
                    val result = outcome.result
                    if (takesPictures) result.pictures.mapTo(pictures) { (if (outcome.photo != null) CURRENT_VIEW else "What ${call.name} returned.") to it }
                    val outItem = JSONObject()
                        .put("type", "function_call_output")
                        .put("call_id", call.id)
                        .put("output", if (takesPictures || result.pictures.isEmpty()) result.text else "${result.text}\n[Visor: $UNSEEN]")
                    socket.send(JSONObject().put("type", itemCreateType).put("item", outItem).toString())
                }
                for ((label, picture) in pictures) sendImageItem(socket, itemCreateType, picture, label)
                playout.awaitAudioIdle()
                // Another answer can be under way since, after an interruption: the server makes one at a time.
                withTimeoutOrNull(OTHER_ANSWER_MS) { while (response.isNotEmpty()) delay(100) }
                playout.awaitAudioIdle()
                // While the wearer talks the server answers them next, with this result at hand.
                if (!talkedOver) socket.send(JSONObject().put("type", "response.create").toString())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                playout.note("Live AI: tool execution failed: ${e.message}")
            } finally {
                activeToolCalls.decrementAndFetch()
            }
        }
    }

    private suspend fun runToolAndRecord(name: String, args: JSONObject): LiveToolOutcome {
        val latest = if (vision) runCatching { frameProvider() }.getOrNull()?.also { latestFrame = it } ?: latestFrame else null
        // The question it is for: the wearer may ask another, or end the session, before the tool has ended.
        val turn = synchronized(stateLock) { ensureTurnLocked() }
        val did = Deeds()
        try {
            val outcome = toolset.call(name, args, latest, did)
            if (outcome.photo != null) synchronized(stateLock) { turn.photo = outcome.photo }
            return outcome
        } finally {
            synchronized(stateLock) {
                turn.remembered += did.remembered
                // The same call asked again while it runs has its line already.
                turn.actions.removeAll { old -> old.errand.isNotEmpty() && did.actions.any { it.errand == old.errand } }
                turn.actions += did.actions
                syncTurnLocked(turn)
            }
        }
    }

    private fun sendVisionFrame(socket: WebSocket, itemCreateType: String) {
        val now = currentTimeMillis()
        if (now - lastVisionSentMs < MIN_VISION_GAP_MS) return
        lastVisionSentMs = now
        scope.launch {
            val jpeg = runCatching { frameProvider() }.getOrNull()?.also { latestFrame = it } ?: latestFrame ?: return@launch
            synchronized(stateLock) {
                val turn = ensureTurnLocked()
                if (turn.photo == null) turn.photo = jpeg
                syncTurnLocked(turn)
            }
            sendImageItem(socket, itemCreateType, jpeg)
        }
    }

    private fun sendImageItem(socket: WebSocket, itemCreateType: String, jpeg: ByteArray, label: String = CURRENT_VIEW) {
        val dataUrl = "data:image/jpeg;base64," + Base64.encode(jpeg)
        val content = JSONArray()
            .put(JSONObject().put("type", "input_text").put("text", label))
            .put(JSONObject().put("type", "input_image").put("image_url", dataUrl))
        val item = JSONObject().put("type", "message").put("role", "user").put("content", content)
        socket.send(JSONObject().put("type", itemCreateType).put("item", item).toString())
    }

    private fun scheduleGptLiveTurnEnd() {
        lastAudioDeltaMs = nanoTime() / 1_000_000
        if (idleTurnJob?.isActive == true) return
        idleTurnJob = scope.launch {
            while (isActive && !closed.load()) {
                delay(150)
                val idleMs = nanoTime() / 1_000_000 - lastAudioDeltaMs
                if (idleMs >= GPT_LIVE_AUDIO_IDLE_MS && activeToolCalls.load() == 0) {
                    finishModelTurn()
                    return@launch
                }
            }
        }
    }

    private fun isFreshUserTurn(): Boolean = synchronized(stateLock) {
        val t = currentTurn
        t == null || t.done || t.audioSent
    }

    private fun startNewUserTurn() = synchronized(stateLock) {
        carryByte = -1
        val cur = currentTurn
        if (cur == null || cur.done || cur.audioSent || cur.answer.isNotEmpty() || cur.actions.isNotEmpty()) {
            currentTurn = TurnState(photo = if (vision) latestFrame else null)
        }
    }

    private fun appendUserTranscript(text: String, replace: Boolean, itemId: String = "") = synchronized(stateLock) {
        val cur = currentTurn
        val turn = when {
            cur == null -> TurnState(photo = if (vision) latestFrame else null).also { currentTurn = it }
            // An async completed transcript arriving right after a fast answer fills that turn's question.
            replace && cur.question.isEmpty() -> cur
            cur.done -> TurnState(photo = if (vision) latestFrame else null).also { currentTurn = it }
            else -> cur
        }
        if (itemId.isNotEmpty() && itemId != turn.lastItemId) {
            if (turn.question.isNotEmpty() && !turn.question.endsWith(' ')) turn.question.append(' ')
            turn.lastItemId = itemId
            turn.itemStart = turn.question.length
        }
        if (replace) {
            turn.question.setLength(turn.itemStart)
            turn.question.append(text)
        } else {
            turn.question.append(text)
        }
        syncTurnLocked(turn)
    }

    private fun appendAssistantTranscript(text: String, replace: Boolean) = synchronized(stateLock) {
        val cur = currentTurn
        val turn = if (cur == null || cur.done) {
            TurnState(photo = if (vision) latestFrame else null).also { currentTurn = it }
        } else cur
        if (replace) {
            if (turn.answer.isEmpty()) turn.answer.append(text)
        } else {
            turn.answer.append(text)
        }
        syncTurnLocked(turn)
    }

    private fun emitPcmBytes(raw: ByteArray, rate: Int, item: String = "") {
        if (raw.isEmpty() || closed.load()) return
        val (turnId, samples, q, a) = synchronized(stateLock) {
            val combined = if (carryByte >= 0) {
                ByteArray(raw.size + 1).also {
                    it[0] = carryByte.toByte()
                    raw.copyInto(it, 1)
                }
            } else raw
            val even = combined.size and 1.inv()
            carryByte = if (combined.size > even) combined[even].toInt() and 0xFF else -1
            if (even == 0) return
            val samples = bytesToPcm(combined, even)
            val turn = if (currentTurn == null || currentTurn!!.done) {
                TurnState(photo = if (vision) latestFrame else null).also { currentTurn = it }
            } else currentTurn!!
            turn.audioSent = true
            syncTurnLocked(turn)
            Pushed(turn.id, samples, turn.question.toString().trim(), turn.answer.toString().trim())
        }
        playout.pushAudio(turnId, samples, rate, q, a, item)
    }

    private fun finishModelTurn() {
        val turnId = synchronized(stateLock) {
            carryByte = -1
            val turn = currentTurn ?: return
            turn.done = true
            syncTurnLocked(turn)
            turn.id
        }
        playout.finishAudio(turnId)
    }

    private fun interruptTurn(): List<CutAudio> {
        idleTurnJob?.cancel()
        synchronized(stateLock) {
            carryByte = -1
            val cur = currentTurn
            if (cur != null && (cur.audioSent || cur.answer.isNotEmpty() || cur.actions.isNotEmpty())) {
                cur.done = true
            }
        }
        return playout.interrupt()
    }

    private fun ensureTurnLocked(): TurnState {
        val cur = currentTurn
        if (cur != null && !cur.done) return cur
        return TurnState(photo = if (vision) latestFrame else null).also { currentTurn = it }
    }

    private fun syncTurnLocked(turn: TurnState) {
        val q = turn.question.toString().trim()
        val a = turn.answer.toString().trim()
        if (q.isEmpty() && a.isEmpty() && turn.actions.isEmpty() && !turn.audioSent) return
        playout.recordTurn(
            turnId = turn.id,
            startedAt = turn.startedAt,
            question = q.ifEmpty { "…" },
            answer = a,
            photo = turn.photo,
            remembered = turn.remembered.toList(),
            actions = turn.actions.toList(),
        )
    }

    private companion object {
        const val CURRENT_VIEW = "Current view from the wearer's glasses."
        const val GEMINI_WS_URL =
            "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
        const val DEFAULT_GPT_LIVE_BACKEND = "gpt-6-luna"
        const val HANDSHAKE_TIMEOUT_MS = 12_000L
        // About a quarter of a minute without a network, such as a lift or the change from Wi-Fi to mobile data.
        val RECONNECT_WAITS_MS = longArrayOf(0, 1_000, 2_000, 4_000, 8_000)
        // On a network that answers nothing each try takes its whole handshake wait; no new one starts after this.
        const val RECONNECT_MS = 25_000L
        const val HELD_MS = 60_000L
        // The view once a second, the most Gemini takes; in silence this much later.
        const val FRAME_MS = 1_000L
        const val SILENT_FRAME_MS = 2_000L
        const val GPT_LIVE_AUDIO_IDLE_MS = 650L
        const val MIN_VISION_GAP_MS = 2_500L
        // An interrupted reply's audio already on its way comes within this; a new reply takes longer than that.
        const val LATE_MS = 2_000L
        // The longest a tool's result waits for another answer to be made.
        const val OTHER_ANSWER_MS = 20_000L
        // ~8 seconds of 24 kHz 16-bit mono PCM held while the WebSocket shakes hands.
        const val MAX_EARLY_BYTES = 24_000 * 2 * 8

        // As Java's decoder: the padding may be left out.
        val DECODE = Base64.withPadding(Base64.PaddingOption.PRESENT_OPTIONAL)
    }
}

/** The server took the connection, or not even that, and never answered. */
internal class LiveModelSilent(message: String) : IllegalStateException(message)
