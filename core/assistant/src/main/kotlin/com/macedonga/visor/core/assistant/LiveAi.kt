package com.macedonga.visor.core.assistant

import android.content.Context
import com.macedonga.visor.core.protocol.ThriftWriter
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** What Live AI needs from the assistant around it. */
internal interface LiveAiHost {
    /** A NetEvent on the message channel. */
    suspend fun event(id: Int, body: ByteArray)

    /** One turn: the model sees the camera and hears [question] (or [audio]); the answer is spoken as [subInteraction]. */
    suspend fun answer(subInteraction: String, question: String, audio: ByteArray? = null)

    /** Whether turns send the recorded microphone audio straight to the model. */
    fun wantAudio(): Boolean

    /** Whether the phone's usual speech recogniser may hear, or only its on-device model, read at each listen. */
    fun onlineSpeech(): Boolean

    /** True when Live AI is configured to connect to a live audio-to-audio model. */
    val useLiveModel: Boolean

    /** Opens and shakes hands with the configured live audio model, or throws / returns null if unavailable. */
    suspend fun openLiveSession(locale: Locale, onFailed: () -> Unit): LiveModelSession?

    /** Opens and closes the [LiveAiCamera]. */
    fun cameraOn()
    fun cameraOff()

    /** A note for the log, which the wearer does not hear. */
    fun note(text: String)
}

/** The camera stream Live AI sees through, on 51350 as the glasses' MMAI_LIVE app. */
interface LiveAiCamera {
    fun on()
    fun off()

    /** True once frames come. */
    val frames: Flow<Boolean>
}

/** Where a Live AI session has got to. */
enum class LiveAiPhase { OFF, STARTING, LISTENING, THINKING }

/**
 * Meta's Live AI with Visor as both the phone app and the server. The glasses switch their session to LIVE_AI
 * (ev289, mode 2), open an interaction for it (START_INTERACTION), start their MMAI_LIVE camera app and stream
 * the microphone on s0 with their own speech recognition unloaded. The server acknowledges the interaction, then
 * either bridges s0 audio and camera frames directly to a live audio-to-audio model or listens with the phone's
 * speech recognition and answers each utterance as a sub-interaction.
 */
internal class LiveAi(
    private val context: Context,
    private val scope: CoroutineScope,
    private val host: LiveAiHost,
    private val display: () -> Boolean,
    /** A question needed the phone's ears and the Privacy switch refused them. */
    private val onSpeechRefused: () -> Unit,
) {
    private val _phase = MutableStateFlow(LiveAiPhase.OFF)
    val phase: StateFlow<LiveAiPhase> = _phase.asStateFlow()

    /** The session id from ev289, and the Live AI interaction from START_INTERACTION. */
    @Volatile var sessionId = ""
        private set
    @Volatile var interaction = ""
        private set

    private var ears: GlassesEars? = null
    private var micDecoder: MicOpusDecoder? = null
    @Volatile private var liveSession: LiveModelSession? = null
    private var liveStartJob: Job? = null
    @Volatile private var startingLive = false
    private val earlyPcm = ArrayDeque<ShortArray>()

    private var keepalive: Job? = null
    private var heardAudio = false
    private val nonce = AtomicInteger(1)
    private var micChunks = 0

    val active: Boolean get() = _phase.value != LiveAiPhase.OFF

    /** ev289 with mode LIVE_AI: the glasses are switching; the camera stream is the phone's to open. */
    fun onModeLiveAi(session: String, fields: Map<Int, Any?>) {
        host.note("Live AI: session mode LIVE_AI for $session (${deep(fields)})")
        if (active && session == sessionId) return
        sessionId = session
        _phase.value = LiveAiPhase.STARTING
        host.cameraOn()
    }

    /** START_INTERACTION for Live AI: acknowledge it the way the server does, then listen. */
    suspend fun onStartInteraction(fields: Map<Int, Any?>, locale: Locale) {
        val id = fields[1].asText()
        host.note("Live AI: start interaction $id, use case ${fields[5]}, method ${fields[3]} (${deep(fields)})")
        if (id.isEmpty()) return
        interaction = id
        heardAudio = false
        micChunks = 0
        _phase.value = LiveAiPhase.STARTING
        for ((event, body) in serverHello(id)) {
            host.event(event, body)
            delay(20)
        }
        keepAirSession("AsrStartListening", id)
        stopAudioInputs()
        if (host.useLiveModel) {
            val decoder = runCatching { MicOpusDecoder { host.note("Live AI: $it") } }.getOrElse {
                host.note("Live AI: no Opus decoder (${it.message}); falling back to speech recognition")
                startEars(locale)
                keepalive?.cancel()
                keepalive = scope.launch { keepAlive() }
                return
            }
            micDecoder = decoder
            startingLive = true
            liveStartJob = scope.launch {
                val opened = try {
                    host.openLiveSession(locale) {
                        if (active && interaction == id) {
                            scope.launch { fallbackToEars(locale, "live audio connection dropped") }
                        }
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (active && interaction == id) fallbackToEars(locale, "could not start live model (${e.message})")
                    return@launch
                }
                if (!active || interaction != id) {
                    opened?.close()
                    return@launch
                }
                if (opened == null) {
                    fallbackToEars(locale, "no live model ready")
                    return@launch
                }
                val buffered = synchronized(earlyPcm) {
                    liveSession = opened
                    startingLive = false
                    earlyPcm.toList().also { earlyPcm.clear() }
                }
                buffered.forEach(opened::hearPcm16k)
            }
        } else {
            startEars(locale)
        }
        keepalive?.cancel()
        keepalive = scope.launch { keepAlive() }
    }

    private fun startEars(locale: Locale): GlassesEars =
        GlassesEars(
            context, locale, host::onlineSpeech,
            onUtterance = ::heard,
            onProblem = { host.note("Live AI: $it") },
            onRefused = onSpeechRefused,
            keepAudio = host.wantAudio(),
        ).also {
            ears = it
            it.start()
        }

    private fun fallbackToEars(locale: Locale, why: String) {
        if (!active || ears != null) return
        host.note("Live AI: $why; using speech recognition instead")
        liveSession?.close()
        liveSession = null
        micDecoder?.close()
        micDecoder = null
        val buffered = synchronized(earlyPcm) {
            startingLive = false
            earlyPcm.toList().also { earlyPcm.clear() }
        }
        val started = startEars(locale)
        buffered.forEach(started::hearPcm)
    }

    private fun stopAudioInputs() {
        liveStartJob?.cancel()
        liveStartJob = null
        startingLive = false
        liveSession?.close()
        liveSession = null
        micDecoder?.reportOdd()
        micDecoder?.close()
        micDecoder = null
        synchronized(earlyPcm) { earlyPcm.clear() }
        ears?.stop()
        ears = null
    }

    /** The glasses' own header for their microphone stream. */
    fun onMicHeader(fields: String) = host.note("Live AI: microphone stream $fields")

    /** A chunk of the microphone. The first one is the audio payload the server acknowledges as received. */
    fun onMic(chunk: ByteArray) {
        if (!active) return
        if (micChunks++ < 3) host.note("Live AI: microphone chunk ${chunk.size} bytes ${chunk.toHexString(0, minOf(24, chunk.size))}")
        if (!heardAudio && interaction.isNotEmpty()) {
            heardAudio = true
            scope.launch { firstPayload(PAYLOAD_AUDIO) }
        }
        val decoder = micDecoder
        if (decoder != null) {
            decoder.decode(chunk) { samples, _ ->
                val session = liveSession
                if (session != null) {
                    session.hearPcm16k(samples)
                } else if (startingLive) {
                    synchronized(earlyPcm) {
                        val live = liveSession
                        if (live != null) {
                            live.hearPcm16k(samples)
                        } else if (startingLive) {
                            if (earlyPcm.size >= MAX_EARLY_CHUNKS) earlyPcm.removeFirst()
                            earlyPcm.addLast(samples)
                        }
                    }
                }
            }
        } else {
            ears?.hear(chunk)
        }
    }

    /** The camera's first frame, acknowledged as the video payload. */
    fun onFirstFrame() {
        if (active && interaction.isNotEmpty()) scope.launch { firstPayload(PAYLOAD_VIDEO) }
    }

    private suspend fun firstPayload(type: Int) {
        val id = interaction
        host.event(EV_LIVE_AI_CLIENT_RECEIVED_FIRST_FRAME, ThriftWriter().str(1, id).i32(2, type).i32(3, 0).done())
        delay(20)
        val now = System.currentTimeMillis()
        host.event(
            EV_LIVE_AI_STREAM_INITIATION_ACK,
            ThriftWriter().i32(1, type).i64(2, now).i64(3, now).str(4, id).str(5, "$SERVER_HOST:tsp_lla/assistant/sgserver").done(),
        )
        host.note("Live AI: acknowledged the first ${if (type == PAYLOAD_AUDIO) "audio" else "video"}")
        if (type == PAYLOAD_AUDIO && active && interaction == id) _phase.value = LiveAiPhase.LISTENING
    }

    /** An utterance the ears finished: a sub-interaction opens with its speech, then the answer follows. */
    private fun heard(text: String, startMs: Long, endMs: Long) {
        if (!active) return
        val sub = UUID.randomUUID().toString()
        val audio = if (host.wantAudio()) ears?.wav(startMs, endMs) else null
        host.note("Live AI: heard \"$text\" ($startMs to $endMs ms)")
        val id = interaction
        scope.launch {
            host.event(EV_START_OF_USER_SPEECH, ThriftWriter().str(1, sub).i64(2, startMs).done())
            host.event(EV_FINAL_TRANSCRIPTION, ThriftWriter().str(1, text).i32(2, 0).str(4, "").bool(7, false).str(8, sub).i64(13, endMs).done())
            // Ended while those went out: the session stays off.
            if (!active || interaction != id) return@launch
            _phase.value = LiveAiPhase.THINKING
            try {
                host.answer(sub, text, audio)
            } finally {
                if (active && interaction == id) _phase.value = LiveAiPhase.LISTENING
            }
        }
    }

    /** FrameKeepAlive and KeepWearableAirSessionAlive, as the app keeps a session it is serving. */
    private suspend fun keepAlive() {
        while (scope.isActive && active) {
            delay(KEEPALIVE_MS)
            host.event(EV_FRAME_KEEP_ALIVE, ThriftWriter().i64(1, System.currentTimeMillis()).i32(2, nonce.getAndIncrement()).done())
            keepAirSession("LiveAiSession", interaction)
        }
    }

    /** KeepWearableAirSessionAlive; a Display also gets the interaction it belongs to. */
    private suspend fun keepAirSession(reason: String, id: String) {
        val keep = ThriftWriter().str(1, reason).i32(2, AIR_SESSION_MS).i32(3, nonce.getAndIncrement())
        if (display()) keep.str(4, id)
        host.event(EV_KEEP_AIR_SESSION_ALIVE, keep.done())
    }

    /** The glasses ended it, or the link went: stop listening and close the camera. */
    fun end(why: String) {
        if (!active) return
        host.note("Live AI: ended ($why)")
        _phase.value = LiveAiPhase.OFF
        keepalive?.cancel()
        keepalive = null
        stopAudioInputs()
        interaction = ""
        sessionId = ""
        host.cameraOff()
    }

    private companion object {
        const val PAYLOAD_AUDIO = 1
        const val PAYLOAD_VIDEO = 2
        const val KEEPALIVE_MS = 5_000L
        const val AIR_SESSION_MS = 20_000
        const val MAX_EARLY_CHUNKS = 400
    }
}
