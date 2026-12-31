package com.macedonga.visor.core.assistant

import com.macedonga.visor.core.protocol.ThriftWriter
import com.macedonga.visor.core.protocol.currentTimeMillis
import kotlin.concurrent.Volatile
import kotlin.uuid.Uuid
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Chosen before the microphone opens. An exclusive call cannot fall back to another provider. */
internal class LiveRoute(
    val voiceOnly: Boolean,
    val exclusive: Boolean,
    val open: (suspend (Locale, () -> Unit) -> LiveSession?)?,
)

/** What Live AI needs from the assistant around it. */
internal interface LiveAiHost {
    /** A NetEvent on the message channel. */
    suspend fun event(id: Int, body: ByteArray)

    /** One turn: the model sees the camera and hears [question] (or [audio]); the answer is spoken as [subInteraction]. */
    suspend fun answer(subInteraction: String, question: String, audio: ByteArray? = null)

    /** [subInteraction]'s answer stops being spoken. */
    fun hush(subInteraction: String)

    /** Whether [text] only tells the assistant to be quiet, in the language heard. */
    fun saysStop(text: String): Boolean

    /** Whether turns send the recorded microphone audio straight to the model. */
    fun wantAudio(): Boolean

    fun route(): LiveRoute

    /** If [ending] is set, end that interaction on the glasses rather than continuing with the main model. */
    suspend fun sayLiveModelLost(ending: String?, error: Exception?)

    /** Live AI hears the wearer now, for the first time in this session. The milliseconds of sound this plays, 0 for none. */
    fun ready(): Int

    /** Opens and closes the [LiveAiCamera]. */
    fun cameraOn()
    fun cameraOff()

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
    // The phone's hearing, when it gives one.
    private val speech: SpeechIn?,
    private val scope: CoroutineScope,
    private val host: LiveAiHost,
    private val display: () -> Boolean,
) {
    private val _phase = MutableStateFlow(LiveAiPhase.OFF)
    val phase: StateFlow<LiveAiPhase> = _phase.asStateFlow()

    /** The session id from ev289, and the Live AI interaction from START_INTERACTION. */
    @Volatile var sessionId = ""
        private set
    @Volatile var interaction = ""
        private set

    /** This session goes without the camera (#263). */
    @Volatile var voiceOnly = false
        private set

    private var pendingRoute: LiveRoute? = null
    private var clipped = false
    private var ears: Ears? = null
    private var micDecoder: MicOpusDecoder? = null
    @Volatile private var liveSession: LiveSession? = null
    private var liveStartJob: Job? = null
    @Volatile private var startingLive = false
    private val earlyPcm = ArrayDeque<ShortArray>()

    // The question heard without a live model, until its answer has been spoken.
    private val askLock = Any()
    private var asked: Asked? = null
    private var answeredAt = 0L

    private var keepalive: Job? = null
    private var heardAudio = false
    // Whether the wearer was told that Live AI hears them, once a session.
    private var told = false
    // Until when the microphone hears the sound that says so, which is nothing the wearer said.
    @Volatile
    private var deafUntil = 0L
    private val nonce = AtomicInteger(1)
    private var micChunks = 0

    val active: Boolean get() = _phase.value != LiveAiPhase.OFF

    /** ev289 with mode LIVE_AI: the glasses are switching; the camera stream is the phone's to open. */
    fun onModeLiveAi(session: String, fields: Map<Int, Any?>) {
        host.note("Live AI: session mode LIVE_AI for $session (${deep(fields)})")
        if (active && session == sessionId) return
        sessionId = session
        _phase.value = LiveAiPhase.STARTING
        val route = host.route()
        pendingRoute = route
        openCamera(route.voiceOnly)
    }

    private fun openCamera(voiceOnly: Boolean) {
        this.voiceOnly = voiceOnly
        if (voiceOnly) {
            host.note("Live AI: voice only, the camera stays off")
            host.cameraOff()
        } else {
            host.cameraOn()
        }
    }

    /** START_INTERACTION for Live AI: acknowledge it the way the server does, then listen. */
    suspend fun onStartInteraction(fields: Map<Int, Any?>, locale: Locale) {
        val id = fields[1].asText()
        host.note("Live AI: start interaction $id, use case ${fields[5]}, method ${fields[3]} (${deep(fields)})")
        if (id.isEmpty()) return
        interaction = id
        heardAudio = false
        synchronized(askLock) { told = false }
        deafUntil = 0
        micChunks = 0
        _phase.value = LiveAiPhase.STARTING
        val route = pendingRoute ?: host.route()
        pendingRoute = null
        stopAudioInputs()
        dropQuestion()
        fun failed(why: String, error: Exception? = null, dropped: Boolean = false) {
            if (!active || interaction != id) return
            if (route.exclusive) end(why) else fallbackToEars(locale, why)
            if (route.exclusive || dropped) scope.launch { host.sayLiveModelLost(id.takeIf { route.exclusive }, error) }
        }
        val open = route.open
        if (route.exclusive && open == null) return failed("Codex voice needs a sign-in and permission in Visor")
        // Some sessions start without the ev289 that opens it; an open one stays as it is.
        openCamera(route.voiceOnly || fields[VOICE_ONLY] == true)
        for ((event, body) in serverHello(id)) {
            host.event(event, body)
            delay(20)
        }
        keepAirSession("AsrStartListening", id)
        if (!active || interaction != id) return
        keepalive?.cancel()
        keepalive = scope.launch { keepAlive() }
        if (open == null) {
            startEars(locale)
            return
        }
        micDecoder = runCatching { MicOpusDecoder(checkNotNull(speech) { "none was given" }.opusDecoder()) { host.note("Live AI: $it") } }.getOrElse {
            return failed("no Opus decoder (${it.message})")
        }
        startingLive = true
        liveStartJob = scope.launch {
            val opened = try {
                open(locale) { scope.launch { failed("live audio connection dropped", dropped = true) } }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                return@launch failed("could not start live model (${e.message})", e)
            } ?: return@launch failed("no live model ready")
            val talking = synchronized(earlyPcm) {
                if (!active || interaction != id || !startingLive) {
                    opened.close()
                    return@launch
                }
                val talking = earlyPcm.takeLast(RECENT_CHUNKS).any(::isSpeech)
                opened.prime(earlyPcm, clipped)
                earlyPcm.clear()
                liveSession = opened
                startingLive = false
                talking
            }
            if (talking) synchronized(askLock) { told = true } else tellReady()
        }
    }

    /** Once the microphone's sound comes in and something listens to it. Both start on their own time. */
    private fun tellReady() {
        synchronized(askLock) {
            if (told || _phase.value != LiveAiPhase.LISTENING || (liveSession == null && ears == null)) return
            told = true
        }
        val sound = host.ready()
        if (sound > 0) deafUntil = currentTimeMillis() + sound + ECHO_MS
    }

    /** Loud enough to be the wearer, who is closer to the microphones than the room is. */
    private fun isSpeech(samples: ShortArray): Boolean =
        samples.isNotEmpty() && samples.sumOf { it.toLong() * it } / samples.size > SPEECH_LEVEL.toLong() * SPEECH_LEVEL

    private fun startEars(locale: Locale): Ears? =
        speech?.ears(locale, onUtterance = ::heard, onProblem = { host.note("Live AI: $it") }, keepAudio = host.wantAudio())?.also {
            ears = it
            it.start()
            tellReady()
        } ?: null.also { host.note("Live AI: no speech recogniser was given") }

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
        val started = startEars(locale) ?: return
        buffered.forEach(started::hearPcm)
    }

    private fun stopAudioInputs() {
        liveStartJob?.cancel()
        liveStartJob = null
        synchronized(earlyPcm) {
            startingLive = false
            earlyPcm.clear()
            clipped = false
            liveSession.also { liveSession = null }
        }?.close()
        micDecoder?.reportOdd()
        micDecoder?.close()
        micDecoder = null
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
        val deaf = currentTimeMillis() < deafUntil
        val decoder = micDecoder
        if (decoder != null) {
            decoder.decode(chunk) { heard, _ ->
                val samples = if (deaf) ShortArray(heard.size) else heard
                val session = liveSession
                if (session != null) {
                    session.hearPcm16k(samples)
                } else synchronized(earlyPcm) {
                    val live = liveSession
                    if (live != null) live.hearPcm16k(samples)
                    else if (startingLive) {
                        if (earlyPcm.size >= MAX_EARLY_CHUNKS) {
                            clipped = true
                            earlyPcm.removeFirst()
                        }
                        earlyPcm.addLast(samples)
                    }
                }
            }
        } else if (!deaf) {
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
        val now = currentTimeMillis()
        host.event(
            EV_LIVE_AI_STREAM_INITIATION_ACK,
            ThriftWriter().i32(1, type).i64(2, now).i64(3, now).str(4, id).str(5, "$SERVER_HOST:tsp_lla/assistant/sgserver").done(),
        )
        host.note("Live AI: acknowledged the first ${if (type == PAYLOAD_AUDIO) "audio" else "video"}")
        if (type == PAYLOAD_AUDIO && active && interaction == id) {
            _phase.value = LiveAiPhase.LISTENING
            tellReady()
        }
    }

    /** A question and its answer's sub-interaction. Until it is [sent], what the wearer adds after a pause joins it. */
    private class Asked(val text: String, val startMs: Long, val endMs: Long) {
        val sub = Uuid.random().toString()
        var sent = false
        lateinit var job: Job
    }

    /** An utterance the ears finished. It stops the answer to the last one. */
    private fun heard(text: String, startMs: Long, endMs: Long): Unit = synchronized(askLock) {
        if (!active) return
        host.note("Live AI: heard ${text.length} characters ($startMs to $endMs ms)")
        val last = asked
        // Only what answers can be told to stop; otherwise it may be music, which the model stops.
        if ((last != null || currentTimeMillis() - answeredAt < STOP_LATE_MS) && host.saysStop(text)) {
            dropQuestion()
            // Its audio is not the next question's.
            if (host.wantAudio()) ears?.wav(startMs, endMs)
            _phase.value = LiveAiPhase.LISTENING
            return
        }
        val held = last?.takeIf { !it.sent }
        dropQuestion()
        val question = if (held == null) Asked(text, startMs, endMs) else {
            // Ears that do not know when speech began give its end for both.
            Asked(joined(held.text, text), if (held.startMs < held.endMs) held.startMs else endMs, endMs)
        }
        asked = question
        val id = interaction
        _phase.value = LiveAiPhase.THINKING
        question.job = scope.launch {
            awaitRest()
            synchronized(askLock) {
                if (asked !== question) return@launch
                question.sent = true
            }
            answer(question)
        }
        question.job.invokeOnCompletion {
            synchronized(askLock) {
                if (asked !== question) return@synchronized
                asked = null
                answeredAt = currentTimeMillis()
                if (active && interaction == id) _phase.value = LiveAiPhase.LISTENING
            }
        }
    }

    /** A sub-interaction opens with the question's speech, then the answer follows. */
    private suspend fun answer(q: Asked) {
        val audio = if (host.wantAudio()) ears?.wav(q.startMs, q.endMs) else null
        host.event(EV_START_OF_USER_SPEECH, ThriftWriter().str(1, q.sub).i64(2, q.startMs).done())
        host.event(EV_FINAL_TRANSCRIPTION, ThriftWriter().str(1, q.text).i32(2, 0).str(4, "").bool(7, false).str(8, q.sub).i64(13, q.endMs).done())
        host.answer(q.sub, q.text, audio)
    }

    /** Waits a moment for the rest of a question the wearer paused in, and longer while they talk on. */
    private suspend fun awaitRest() {
        var left = REST_MS
        withTimeoutOrNull(REST_MAX_MS) {
            while (left > 0) {
                delay(REST_POLL_MS)
                left = if (ears?.talking == true) REST_MS else left - REST_POLL_MS
            }
        }
    }

    /** The question being answered is dropped, and its answer goes quiet. */
    private fun dropQuestion() = synchronized(askLock) {
        val q = asked ?: return@synchronized
        asked = null
        q.job.cancel()
        host.hush(q.sub)
    }

    /** FrameKeepAlive and KeepWearableAirSessionAlive, as the app keeps a session it is serving. */
    private suspend fun keepAlive() {
        while (scope.isActive && active) {
            delay(KEEPALIVE_MS)
            host.event(EV_FRAME_KEEP_ALIVE, ThriftWriter().i64(1, currentTimeMillis()).i32(2, nonce.getAndIncrement()).done())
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
        synchronized(askLock) { _phase.value = LiveAiPhase.OFF }
        keepalive?.cancel()
        keepalive = null
        stopAudioInputs()
        dropQuestion()
        pendingRoute = null
        interaction = ""
        sessionId = ""
        host.cameraOff()
    }

    private companion object {
        /** isLiveAiVoiceOnly in StartInteraction. */
        const val VOICE_ONLY = 22
        const val PAYLOAD_AUDIO = 1
        const val PAYLOAD_VIDEO = 2
        const val KEEPALIVE_MS = 5_000L
        const val AIR_SESSION_MS = 20_000
        const val MAX_EARLY_CHUNKS = 400
        const val RECENT_CHUNKS = 15
        const val ECHO_MS = 250
        const val SPEECH_LEVEL = 1_000
        const val REST_MS = 700L
        const val REST_POLL_MS = 100L
        const val REST_MAX_MS = 8_000L
        // The recogniser gives its words late: a "stop" can come just after the answer it was meant for.
        const val STOP_LATE_MS = 3_000L
    }
}

/** Two pieces of one question; Chinese, Japanese and Thai put no space between them. */
private fun joined(first: String, rest: String): String {
    val a = first.trimEnd()
    val b = rest.trimStart()
    return if (a.lastOrNull()?.unspaced() == true || b.firstOrNull()?.unspaced() == true) a + b else "$a $b"
}

private fun Char.unspaced() = this in '\u0e00'..'\u0eff' || this in '\u3000'..'\u30ff' || this in '\u3400'..'\u9fff' || this in '\uff00'..'\uffef'

/** What tells the assistant to be quiet, as whole utterances, in each language the wearer can speak. */
internal val STOP_WORDS = mapOf(
    "en" to listOf("stop", "stop it", "stop talking", "be quiet", "quiet", "shut up", "enough", "that's enough", "okay stop", "ok stop"),
    "it" to listOf("basta", "basta così", "fermati", "stop", "silenzio", "zitto", "zitta", "smettila"),
    "es" to listOf("para", "para ya", "basta", "basta ya", "detente", "stop", "silencio", "cállate", "ya basta"),
    "fr" to listOf("stop", "arrête", "arrêtez", "arrête-toi", "ça suffit", "silence", "tais-toi", "taisez-vous"),
    "de" to listOf("stopp", "stop", "halt", "hör auf", "aufhören", "ruhe", "sei still", "sei ruhig", "genug", "es reicht"),
    "pt" to listOf("para", "pare", "parar", "chega", "basta", "silêncio", "cala a boca", "stop"),
    "nl" to listOf("stop", "stop maar", "hou op", "houd op", "stil", "wees stil", "genoeg"),
    "tr" to listOf("dur", "kes", "sus", "yeter", "tamam yeter", "sessiz ol"),
    "hi" to listOf("रुको", "रुकिए", "रुक जाओ", "बस", "बस करो", "चुप", "चुप रहो", "स्टॉप"),
    "ja" to listOf("止めて", "やめて", "止まって", "ストップ", "もういい", "静かに", "静かにして", "黙って"),
    "ko" to listOf("그만", "그만해", "그만해 줘", "멈춰", "멈춰 줘", "스톱", "스탑", "조용히", "조용히 해", "됐어"),
    "zh" to listOf("停", "停下", "停止", "别说了", "別說了", "不要说了", "不要說了", "安静", "安靜", "够了", "夠了", "闭嘴", "閉嘴"),
    "vi" to listOf("dừng", "dừng lại", "ngừng", "ngừng lại", "thôi", "im lặng", "im đi", "đủ rồi"),
    "ru" to listOf("стоп", "хватит", "замолчи", "замолчите", "тихо", "тише", "остановись", "остановитесь", "достаточно", "перестань"),
    "uk" to listOf("стоп", "досить", "годі", "замовкни", "тихо", "зупинись", "зупиніться"),
    "pl" to listOf("stop", "przestań", "dość", "wystarczy", "cisza", "cicho"),
    "cs" to listOf("stop", "dost", "přestaň", "přestaňte", "ticho", "stačí"),
    "ro" to listOf("stop", "oprește-te", "opriți-vă", "ajunge", "gata", "liniște", "taci"),
    "hu" to listOf("stop", "állj", "elég", "elég volt", "csend", "hagyd abba"),
    "el" to listOf("στοπ", "σταμάτα", "σταματήστε", "φτάνει", "αρκετά", "ησυχία"),
    "sv" to listOf("stopp", "sluta", "tyst", "var tyst", "det räcker"),
    "da" to listOf("stop", "hold op", "stille", "ti stille", "det er nok"),
    "nb" to listOf("stopp", "slutt", "stille", "vær stille", "det holder", "det er nok"),
    "fi" to listOf("seis", "stop", "lopeta", "hiljaa", "ole hiljaa", "riittää"),
    "he" to listOf("עצור", "עצרי", "תפסיק", "תפסיקי", "די", "מספיק", "שקט"),
    "ar" to listOf("توقف", "توقفي", "قف", "كفى", "يكفي", "اسكت", "خلاص", "ستوب"),
    "id" to listOf("stop", "berhenti", "cukup", "sudah cukup", "diam", "hentikan"),
    "th" to listOf("หยุด", "หยุดพูด", "พอแล้ว", "พอ", "เงียบ"),
)
