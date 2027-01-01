package com.macedonga.visor.core.assistant

import com.macedonga.visor.core.assistant.agents.Approval
import com.macedonga.visor.core.assistant.muse.MetaLoginEnded
import com.macedonga.visor.core.assistant.mcp.ToolAction
import com.macedonga.visor.core.assistant.mcp.ToolResult
import com.macedonga.visor.core.connection.GlassesConnection
import com.macedonga.visor.core.connection.GlassesLink
import com.macedonga.visor.core.connection.SVC_STATUS
import com.macedonga.visor.core.connection.SnApp
import com.macedonga.visor.core.protocol.PhoneOs
import com.macedonga.visor.core.protocol.Thrift
import com.macedonga.visor.core.protocol.ThriftWriter
import com.macedonga.visor.core.protocol.Wire
import com.macedonga.visor.core.protocol.currentTimeMillis
import com.macedonga.visor.core.session.DataXConnection
import com.macedonga.visor.core.session.DataXMessage
import com.macedonga.visor.core.session.LinkState
import com.macedonga.visor.core.session.Responder
import kotlin.concurrent.Volatile
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.uuid.Uuid
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.consumeAsFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.update as updateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

enum class AssistantPhase { OFF, WAITING, REGISTERING, LISTENING, THINKING, SPEAKING }

/** "Hey Meta" answered by this phone: svc15 registration on each link, then every turn answered with the user's model. */
class Assistant(
    private val connection: GlassesConnection,
    /** The phone's hearing and its voice. Without them the glasses' own do the work. */
    private val speech: SpeechIn?,
    private val voice: SpeechOut?,
    private val brain: Brain,
    private val store: AssistantConfigStore,
    /** Every turn, kept by day, with the photos the answers were given. */
    val diary: Diary,
    /** The Live view's Wi-Fi session while there is one: "Hey Meta" keeps working on it. */
    liveSession: Flow<DataXConnection?>,
    /** The Live view's picture now, when one runs: the image for every question asked meanwhile. */
    private val liveFrame: suspend () -> ByteArray?,
    /** The camera stream for Live AI: on, off, and whether frames are coming. */
    private val camera: LiveAiCamera,
    /** The photos the glasses take for questions, on svc53. */
    private val glassesPhotos: GlassesPhotos,
    /** The voice the glasses speak in (assistant_voice_id), for answers in their own voice. */
    private val glassesVoice: () -> String?,
    /** The wearer asked the glasses for detailed Live AI answers (detailed_responses_live_ai_enabled). */
    private val liveAiDetailed: () -> Boolean,
    /** Live AI without the camera (live_ai_voice_only). */
    private val liveAiVoiceOnly: () -> Boolean,
    /** "Respond without Hey Meta" on the glasses (assistant_follow_up_enabled): they listen again after an answer. */
    private val followUps: () -> Boolean,
    /** Conversation focus, which the phone starts when the wearer asks for it by voice. */
    private val hearing: Hearing,
    /** How long the glasses wait for an answer (assistant_on_sn.default_processing_timeout_s), when known. */
    private val processingTimeoutS: () -> Long?,
    /** The phone's player, for pausing, resuming and skipping by voice; without one the model answers those too. */
    private val phone: Phone?,
    /** The connected glasses have a display: each answer then comes with a card for it. */
    private val display: () -> Boolean,
    private val cameraAction: suspend (CameraAction) -> Boolean,
    /** Apps that answer the questions naming them, through the VDK. */
    private val apps: AppVoices,
    /** Where the glasses' last language is kept, so the speech model can be fetched at launch, before they connect. */
    private val speechPrefs: Prefs,
    /** The language the app is shown in. */
    private val appLocale: () -> Locale,
    /** The phone keeps the app off the local network: Android 17 without the permission. */
    private val lanBlocked: () -> Boolean,
    /** Whatever the glasses sent for a photo, as a JPEG a model takes; null when it holds no image. */
    private val modelJpeg: (ByteArray) -> ByteArray?,
    /** Which phone the glasses are told they are paired with. */
    private val os: PhoneOs,
    /** The phone's own svc15 start, sent in place of the paired-device message as soon as the message channel is answered. */
    private val start: PhoneStart? = null,
    /** The time to answer a press with the app in the background: from the microphone's opening to the answer's ev392. */
    private val pressTime: PressTime = PressTime.NONE,
) : Responder {

    // A send on a channel the glasses closed, or after the link went, throws: it is logged, not a crash.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, e -> say("Failed: $e") })

    private val _phase = MutableStateFlow(AssistantPhase.WAITING)
    val phase: StateFlow<AssistantPhase> = _phase.asStateFlow()

    /** When the glasses last began a turn, a question or Live AI. */
    @Volatile
    var turnAt = 0L
        private set

    private val _hears = MutableStateFlow(false)

    /** Whether the glasses stream their microphone here now. */
    val hears: StateFlow<Boolean> = _hears.asStateFlow()

    private val _microphone = MutableStateFlow<OpenMicrophone?>(null)

    /** The glasses' microphone while it is open for the assistant. */
    val microphone: StateFlow<OpenMicrophone?> = _microphone.asStateFlow()

    // How the newest interaction started (1023 field 3), which can come before or after its microphone opens.
    @Volatile
    private var started: Pair<String, MicrophoneStart>? = null

    /** Every turn, oldest first. */
    val turns: StateFlow<List<TurnRecord>> = diary.turns
    private val photos: File get() = diary.photos
    private val audioDir: File get() = diary.audio

    // Days whose lines are being written, and the last turn each failed for, so a failure is not retried until there is more.
    private val writing: MutableSet<LocalDate> = concurrentSet()
    private val linesFailed = ConcurrentHashMap<LocalDate, Long>()

    private val _notes = MutableSharedFlow<String>(extraBufferCapacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val notes: SharedFlow<String> = _notes.asSharedFlow()

    /** The wearer's own wake phrase, enrolled on the glasses: the phone hears it and leaves it out like "Hey Meta". */
    @Volatile
    var customWakePhrase: String? = null
        set(value) {
            val phrase = value?.trim()?.ifBlank { null }
            field = phrase
            val words = phrase?.split(Regex("[^\\p{L}\\p{N}]+"))?.filter { it.isNotEmpty() }.orEmpty()
            val pattern = words.joinToString("[\\s,.!?-]*") { Regex.escape(it) }.ifEmpty { null }
            customStart = pattern?.let { Regex("^$it[\\s,.!?]+", RegexOption.IGNORE_CASE) }
            customOnly = pattern?.let { Regex("^$it[\\s,.!?]*$", RegexOption.IGNORE_CASE) }
            brain.wakePhrase = phrase
        }

    @Volatile
    private var customStart: Regex? = null

    @Volatile
    private var customOnly: Regex? = null

    private fun isWakeWordOnly(text: String): Boolean = WAKE_WORD_ONLY.matches(text) || customOnly?.matches(text) == true

    /** [text] without the wearer's own wake phrase at its start. */
    private fun withoutCustomWake(text: String): String =
        customStart?.let { text.trim().replace(it, "").trim().ifEmpty { null } } ?: text

    /** The glasses' custom wake word enrolment, over this session. */
    val wakeWord = CustomWakeWord(
        send = { id, body ->
            // Its takes come on the stream channel, which a start alone does not open.
            val l = link?.takeIf { it.answers }
            val m0 = l?.m0
            if (l == null || m0 == null) false
            else runCatching { sendNetEvent(l, m0, netEvent(id, body)) }
                .onFailure { say("Custom wake word: event $id did not go: ${it.message}") }
                .isSuccess
        },
        headset = { ms, note, peak ->
            speech?.headsetTake((connection.state.value.target?.link as? GlassesLink.Bluetooth)?.address, ms, note, peak)
        },
        decoder = { checkNotNull(speech) { "none was given" }.opusDecoder() },
    )

    /** The glasses' voice notes: they open one on svc201 and stream it on this session. */
    val voiceNotes = VoiceNotes(diary, speech, brain, store, { link?.let(::spoken) ?: locale }, scope, ::say)

    /**
     * A NetEvent onto the session, at [type]. As the Meta app sends them: over 1 KB, to glasses of assistant protocol 1
     * or later, as a segmented message, a header (1002) {1 type, 2 size, 3 id} then pieces (1003) {1 bytes, 2 id, 3 last}.
     */
    private suspend fun sendNetEvent(l: Link, m0: Int, event: ByteArray, type: Int = MT_NET_EVENT) {
        if (event.size <= SEGMENT_BYTES || l.protocol == 0) return l.mux.send(m0, event, messageType = type)
        val id = Uuid.random().toString().encodeToByteArray()
        val inner = if (type == MT_TAR_SYNC) type else MT_NET_EVENT
        l.mux.send(m0, Wire.fieldVarint(1, inner.toLong()) + Wire.fieldVarint(2, event.size.toLong()) + Wire.fieldBytes(3, id), messageType = MT_SEGMENTED_HEADER)
        var at = 0
        while (at < event.size) {
            val end = minOf(event.size, at + SEGMENT_BYTES)
            val piece = Wire.fieldBytes(1, event.copyOfRange(at, end)) + Wire.fieldBytes(2, id) + Wire.fieldVarint(3, if (end == event.size) 1 else 0)
            l.mux.send(m0, piece, messageType = MT_SEGMENTED_BUFFER)
            at = end
        }
    }

    /** Has the glasses say who rings on the phone's line, for the call they know as [id]. False when it could not be sent. */
    suspend fun announceCall(id: String, name: String, number: String, known: Boolean): Boolean {
        val l = link ?: return false
        val m0 = l.m0 ?: return false
        return runCatching { sendNetEvent(l, m0, netEvent(EV_PREDEFINED_INTENT_REQUEST, incomingCall(id, name, number, known))) }.isSuccess
    }

    /** Sends the glasses' assistant every new list of [timers], once it is registered: it rings from that list. */
    fun takeTimersFrom(timers: Timers) {
        scope.launch {
            timers.lists.filterNotNull().collect { list ->
                phase.first { it >= AssistantPhase.LISTENING }
                val l = link ?: return@collect
                val m0 = l.m0 ?: return@collect
                runCatching { sendNetEvent(l, m0, list, MT_TAR_SYNC) }
                    .onSuccess { say("The timer list went to the glasses' assistant (${list.size} bytes)") }
                    .onFailure { say("The timer list did not go: ${it.message}") }
            }
        }
    }

    private val liveAi = LiveAi(speech, scope, object : LiveAiHost {
        override suspend fun event(id: Int, body: ByteArray) {
            val l = link ?: return
            val m0 = l.m0 ?: return
            sendNetEvent(l, m0, netEvent(id, body))
        }

        override suspend fun answer(subInteraction: String, question: String, audio: ByteArray?) {
            link?.let { liveAnswer(it, subInteraction, question, audio) }
        }

        override fun hush(subInteraction: String) {
            link?.let { if (it.voiced == subInteraction) it.voiced = "" }
        }

        override fun saysStop(text: String): Boolean {
            val words = plain(withoutWakeWord(text))
            val stops = STOP_WORDS.getValue("en") + STOP_WORDS[link?.let(::spoken)?.toLanguageTag()?.substringBefore('-')].orEmpty()
            // Said twice counts too.
            return words.isNotEmpty() && stops.any { words.replace(plain(it), "").isEmpty() }
        }

        // The model has a tool for it in any words; these need none.
        override fun saysEnd(text: String): Boolean {
            val words = plain(withoutWakeWord(text))
            val rest = words.replace(LIVE_AI_SAID, "")
            val ends = LIVE_AI_ENDS + STOP_WORDS.getValue("en") + STOP_WORDS[link?.let(::spoken)?.toLanguageTag()?.substringBefore('-')].orEmpty()
            return rest != words && ends.any { plain(it) == rest }
        }

        override suspend fun endSession(): Boolean = endLiveAi()

        override fun wantAudio(): Boolean = this@Assistant.wantAudio()

        override val useLiveModel: Boolean
            get() = store.config.value.let { it.hasLiveModel && it.liveService?.let(store::allows) == true }

        override suspend fun openLiveSession(locale: Locale, onFailed: () -> Unit): LiveSession? =
            startLiveModelSession(locale, onFailed)

        override suspend fun sayLiveModelLost() {
            link?.let { sayInLiveAi(it, LIVE_MODEL_LOST) }
        }

        override suspend fun sayDeaf() {
            link?.let { sayInLiveAi(it, LIVE_AI_DEAF) }
        }

        override fun ready(): Int {
            if (!store.config.value.liveReadySound) return 0
            val samples = readySound()
            val sound = LiveAudioPlayout()
            val id = Uuid.random().toString()
            sound.pushAudio(id, samples, READY_SOUND_RATE, "", "", "")
            sound.finishAudio(id)
            return samples.size * 1000 / READY_SOUND_RATE
        }

        override fun cameraOn() {
            camera.on()
        }

        override fun cameraOff() {
            camera.off()
        }

        override fun cameraHold(on: Boolean) = camera.hold(on)

        override suspend fun cameraRuns(): Boolean = camera.frames.first()

        override val voiceOnly: Boolean get() = liveAiVoiceOnly()

        override fun note(text: String) = say(text)
    }, display)

    private fun wantAudio(): Boolean {
        val c = store.config.value
        return c.audioInput && c.provider.audio && !store.cannotHear(c)
    }

    // When the current microphone stream ended.
    @Volatile
    private var micEnded: CompletableDeferred<Unit>? = null

    // The ears for one turn's microphone, and the interaction they listen for.
    @Volatile
    private var ears: Ears? = null

    /**
     * The glasses opened their microphone for [micInteraction]. They recognise a "Hey Meta" question themselves and
     * send it as ev57; a follow-up after an answer they leave to the server. Both are heard here, and an utterance
     * is answered only if no ev57 for it has come a moment after it ended.
     */
    private fun listen(l: Link, micInteraction: String) {
        if (l.partnerSessions[micInteraction]?.let(l::ended) == true) return
        l.listening?.let { l.partnerSessions[it] }?.takeIf { it.id != micInteraction }?.let(l::end)
        ears?.stop()
        voiceNotes.makeWay()
        val ended = CompletableDeferred<Unit>().also { micEnded = it }
        val heard = CompletableDeferred<Unit>().also { l.recognitionDone = it }
        l.listening = micInteraction
        glassesPhotos.forget()
        if (micInteraction.isEmpty() || !store.config.value.enabled) return
        say("Listening to the microphone for $micInteraction")
        // The question as the phone hears it, every utterance before the answer: the recogniser can split it, and its
        // first piece can be the wake word heard as words of the wearer's language.
        val words = concurrentList<String>().also { l.words[micInteraction] = it }
        val asked = { words.joinToString(" ").trim() }
        val phoneEars = speech
        if (phoneEars == null) {
            // Nothing will be heard here: the glasses' own words are all there are.
            heard.complete(Unit)
            return
        }
        lateinit var turnEars: Ears
        turnEars = phoneEars.ears(
            spoken(l),
            onUtterance = utterance@ { text, startMs, endMs ->
                val partner = l.partnerSessions[micInteraction]
                if (partner != null) {
                    partnerUtterance(l, partner, turnEars, text, startMs, endMs)
                    return@utterance
                }
                if ((l.foreign || micInteraction !in l.answered) && !isWakeWordOnly(text.trim())) words += text
                scope.launch {
                    val interaction = l.partnerInteraction(micInteraction)
                    val open = l.sessionVoice?.takeIf(store::keepsOpen)
                    // In a session left to the server no ev57 comes, and the wait can outlast the time the glasses give a follow-up.
                    if (interaction !in l.partnerTurns && !l.leftToServer(interaction) && open == null) delay(OWN_RECOGNITION_GRACE_MS)
                    if (interaction in l.closed) {
                        if (l.leftToServer(interaction)) say("Heard ${text.length} characters after the glasses closed the session: not answered")
                        return@launch
                    }
                    when {
                        // The question itself, which the glasses recognised and sent as ev57.
                        interaction in l.claimed && interaction !in l.answered -> Unit
                        // After an answer: a follow-up, a sub-interaction of its own as the server opens one.
                        interaction in l.answered -> {
                            val sub = Uuid.random().toString()
                            val audio = if (wantAudio()) turnEars.wav(startMs, endMs) else null
                            say("Heard ${text.length} characters myself: a follow-up, answered as $sub")
                            val start = netEvent(EV_START_OF_USER_SPEECH, ThriftWriter().str(1, sub).i64(2, startMs).done())
                            runCatching { l.mux.send(checkNotNull(l.m0), start, messageType = MT_NET_EVENT) }
                                .onFailure { return@launch say("The follow-up did not reach the glasses: ${it.message}") }
                            l.claimed.add(sub)
                            l.sessionOf[sub] = interaction
                            appOrAnswer(l, sub, text, Visual.NONE, audio = audio)
                        }
                        // Nothing came from the glasses: the whole question was left to the server. Their own
                        // transcript comes only after their stream ends, so wait for that, and never answer the wake word.
                        else -> {
                            if (isWakeWordOnly(text.trim())) return@launch
                            when {
                                interaction in l.partnerTurns -> Unit
                                open != null -> untilQuiet(words, turnEars)
                                withTimeoutOrNull(MIC_END_WAIT_MS) { ended.await() } != null -> settle(l, interaction, words, heard)
                                // Glasses that leave every question to the server keep the microphone open (#170): no transcript of theirs is coming.
                                else -> {
                                    say("The glasses kept their microphone open: answering without waiting for it")
                                    l.leftOpen = l.sessionVoice
                                }
                            }
                            if (link !== l || interaction in l.closed || interaction in l.lines) return@launch
                            val turn = l.claimFirst(interaction) ?: return@launch
                            if (open != null) say("In $open the glasses leave questions to the phone: not waiting for theirs")
                            l.fresh.add(turn)
                            val question = asked().ifEmpty { text }
                            val audio = if (wantAudio()) turnEars.wav() else null
                            l.words.remove(micInteraction)
                            say("Heard ${question.length} characters myself: the glasses left this question to the server, answered as $turn")
                            if (turn != interaction) openTurn(l, turn)
                            appOrAnswer(l, turn, question, Visual.NONE, audio = audio)
                        }
                    }
                }
            },
            onProblem = ::say,
            onDone = {
                heard.complete(Unit)
                // With a speech language set, the question waits for these words instead of the glasses'.
                if (store.config.value.speechLanguage.isNotEmpty() && chosenLocale() == null) {
                    l.heard.getOrPut(micInteraction) { CompletableDeferred() }.complete(asked())
                }
            },
            keepAudio = wantAudio(),
        ).also {
            if (l.earsOf.size >= 4) l.earsOf.keys.firstOrNull { k -> k != micInteraction }?.let(l.earsOf::remove)
            l.earsOf[micInteraction] = it
            ears = it
            it.start()
        }
        // With direct audio on, a question neither the glasses nor the phone's recogniser transcribed still has its audio.
        if (wantAudio()) scope.launch {
            // Glasses that keep the microphone open (#196): the audio goes once the speech has ended a while, or at a cap.
            val closed = withTimeoutOrNull(MIC_OPEN_CAP_MS) {
                while (!ended.isCompleted && (turnEars.quietMs() ?: 0L) < MIC_END_WAIT_MS) delay(QUIET_POLL_MS)
                ended.isCompleted
            }
            val interaction = l.partnerInteraction(micInteraction)
            if (closed == true) settle(l, interaction, words, heard)
            if (link !== l || interaction in l.closed || interaction in l.partnerTurns || interaction in l.claimed || interaction in l.lines) return@launch
            val audio = turnEars.wav(minMs = UNCLAIMED_AUDIO_MS) ?: return@launch
            val turn = l.claimFirst(interaction) ?: return@launch
            l.fresh.add(turn)
            val question = asked()
            l.words.remove(micInteraction)
            say("Sending ${audio.size / 1000} KB of audio: the glasses left this question to the server, answered as $turn")
            if (turn != interaction) openTurn(l, turn)
            appOrAnswer(l, turn, question, Visual.NONE, audio = audio)
        }
    }

    /** ev337 and ev71 for a session's first [turn] as soon as its question is heard. Sent only with the answer, it was not heard (#265). */
    private suspend fun openTurn(l: Link, turn: String) {
        l.opened.add(turn)
        val body = ThriftWriter().str(1, turn).done()
        runCatching {
            val m0 = checkNotNull(l.m0)
            l.mux.send(m0, netEvent(EV_START_REMOTE_INTERACTION, body), messageType = MT_NET_EVENT)
            l.mux.send(m0, netEvent(EV_START_OF_USER_SPEECH, body), messageType = MT_NET_EVENT)
        }.onFailure { say("The turn could not be opened: ${it.message}") }
    }

    /**
     * The microphone has ended: the wait for the glasses' own ev57, which is about 0.3 s behind it, and for the
     * recogniser's last words. Over once [heard] is and nothing new came for [SETTLE_MS], or after [QUESTION_GRACE_MS].
     */
    private suspend fun settle(l: Link, interaction: String, words: List<String>, heard: CompletableDeferred<Unit>) {
        // In a session a late ev57 has an id of its own, and nothing would tell it is the question already answered.
        if (l.sessionTurn) return delay(QUESTION_GRACE_MS)
        withTimeoutOrNull(QUESTION_GRACE_MS) {
            var known = words.size
            var quiet = 0L
            while (interaction !in l.claimed && (quiet < SETTLE_MS || !heard.isCompleted)) {
                delay(QUIET_POLL_MS)
                quiet = if (words.size == known) quiet + QUIET_POLL_MS else 0L
                known = words.size
            }
        }
    }

    /** The rest of a question the wearer paused in: over once nothing more was said for [SETTLE_MS], at most [MIC_END_WAIT_MS]. */
    private suspend fun untilQuiet(words: List<String>, ears: Ears) {
        withTimeoutOrNull(MIC_END_WAIT_MS) {
            var known = words.size
            var quiet = 0L
            while (quiet < SETTLE_MS) {
                delay(QUIET_POLL_MS)
                quiet = if (words.size == known && !ears.talking) quiet + QUIET_POLL_MS else 0L
                known = words.size
            }
        }
    }

    /** Live AI, while the glasses run a session with this phone as its server. */
    val liveAiPhase: StateFlow<LiveAiPhase> = liveAi.phase
    val liveAiPaused: StateFlow<Boolean> = liveAi.paused

    private fun spoken(l: Link): Locale =
        chosenLocale() ?: store.config.value.speechLanguage.takeIf { it.isNotEmpty() }?.let(::localeOf) ?: l.locale

    /** The language of the confirmed glasses voice, else the glasses' from their 1026. */
    private val locale: Locale get() = link?.locale ?: chosenLocale() ?: phoneLocale

    /** The phone's own language (not Visor's), for speech before the glasses say theirs. */
    private val phoneLocale: Locale
        get() = systemLocale()?.takeIf { it.language.isNotEmpty() } ?: localeOf("en-US")

    /** The glasses' release, such as 131; null until they said it. */
    private val release: Int? get() = connection.state.value.info?.wearablesRelease?.substringBefore('.')?.toIntOrNull()

    private fun chosenLocale(): Locale? = glassesVoice()?.takeIf { it.startsWith("3p_") }?.removePrefix("3p_")?.substringBefore('.')
        ?.replace('_', '-')?.let(::localeOf)?.takeIf { it.language.isNotEmpty() }

    @Volatile
    private var link: Link? = null

    /** A 3p session: its wake check and its turn now; answered and closed are the link's sets. */
    private class PartnerSession(val id: String, val initialInteraction: String, val byWakeWord: Boolean) {
        val wake = CompletableDeferred<Boolean>()
        @Volatile var microphoneEnded = false
        @Volatile var interaction = initialInteraction
        var lastSpeechEnd = -1L
        // The segments of a turn that is waiting for its last ones before it is answered.
        var joining: MutableList<String>? = null
    }

    private suspend fun awaitPartnerWake(l: Link, interaction: String): Boolean {
        val session = l.partnerSession(interaction) ?: return interaction !in l.partnerTurns
        if (link !== l || l.ended(session) || interaction in l.closed) return false
        val verified = withTimeoutOrNull(WAKE_VERIFICATION_WAIT_MS) { session.wake.await() }
        if (verified != true) {
            l.end(session)
            say("3p: wake was not verified for session ${session.id}; dropped")
            return false
        }
        return link === l && l.partnerCanAnswer(interaction)
    }

    private fun partnerUtterance(l: Link, session: PartnerSession, turnEars: Ears, text: String, startMs: Long, endMs: Long) {
        if (link !== l || isWakeWordOnly(text.trim())) return
        val words = withoutWakeWord(text)
        if (words.isEmpty()) return
        // A turn still waiting for its last segments takes this one too.
        synchronized(session) {
            session.joining?.let { held ->
                held += words
                session.lastSpeechEnd = endMs
                return
            }
        }
        val interaction = l.claim(session, endMs) ?: return say("Dropped ${text.length} characters heard while answering")
        l.sessionOf[interaction] = session.id
        l.partnerTurns.add(interaction)
        if (interaction == session.initialInteraction) l.fresh.add(interaction)
        val held = mutableListOf(words)
        synchronized(session) { session.joining = held }
        scope.launch {
            try {
                // The question's other segments come within this grace; they are joined into it.
                delay(PARTNER_JOIN_MS)
                // The first piece of the first turn can be the wake word heard as a word of the wearer's language
                // ("хайнета", "примета"): a lone word waits longer for the rest, and is left out once the rest comes.
                val count = words.trim().split(Regex("\\s+")).size
                val lone = interaction == session.initialInteraction && count == 1
                // Two words with no wake phrase among them can be it too ("хей мед"), but also a question: they wait less, and stay in.
                val phrase = lone || (interaction == session.initialInteraction && session.byWakeWord && count == 2 && words == text.trim())
                if (phrase) {
                    var left = if (lone) LONE_WORD_WAIT_MS else MISHEARD_WAKE_WAIT_MS
                    var waited = 0L
                    while (left > 0 && waited < PARTNER_REST_CAP_MS && synchronized(session) { held.size == 1 } && !session.microphoneEnded) {
                        delay(LONE_WORD_POLL_MS)
                        waited += LONE_WORD_POLL_MS
                        // Once the question is being said, it is waited for: its words come a moment after the speech ends.
                        left = if (turnEars.talking) maxOf(left, SPEECH_WORDS_MS) else left - LONE_WORD_POLL_MS
                    }
                }
                val (question, speechEnd) = synchronized(session) {
                    session.joining = null
                    val parts = if (lone && held.size > 1) held.drop(1) else held
                    parts.joinToString(" ") to session.lastSpeechEnd.coerceAtLeast(endMs)
                }
                val audio = if (wantAudio()) turnEars.wav(startMs, speechEnd) else null
                if (!awaitPartnerWake(l, interaction)) return@launch
                if (interaction != session.initialInteraction) {
                    if (session.microphoneEnded) return@launch
                    val m0 = l.m0 ?: return@launch
                    l.mux.send(m0, netEvent(EV_START_REMOTE_INTERACTION, ThriftWriter().str(1, interaction).done()), messageType = MT_NET_EVENT)
                    l.mux.send(m0, netEvent(EV_START_OF_USER_SPEECH, ThriftWriter().str(1, interaction).i64(2, startMs).done()), messageType = MT_NET_EVENT)
                    l.speechStarted.add(interaction)
                }
                say("Heard ${question.length} characters myself in verified 3p session ${session.id}, turn $interaction")
                answer(l, interaction, if (audio != null) "" else question, Visual.NONE, audio = audio, fallbackTranscript = question)
            } catch (cancel: CancellationException) {
                synchronized(session) { if (session.joining === held) session.joining = null }
                l.end(session)
                throw cancel
            } catch (error: Exception) {
                l.end(session)
                say("3p: could not handle turn $interaction: ${error.message}")
            }
        }
    }

    /** [text] without a wake phrase at its start, such as "Hey Meta," or "Хей, мета". */
    private fun withoutWakeWord(text: String): String = withoutCustomWake(text.trim().replace(WAKE_WORD_START, "").trim())

    /** svc15 state for one Bluetooth session. */
    private inner class Link(val mux: DataXConnection, val answers: Boolean = true) {
        // Whether the current turn is a session (SCI) one, which only plays streamed answers.
        @Volatile var sessionTurn = false
        // That session's voice, and the voice of one that kept its microphone open past the question.
        @Volatile var sessionVoice: String? = null
        @Volatile var leftOpen: String? = null
        // The voice the glasses name in their question, which can lag behind the one picked.
        @Volatile var askedVoice: String? = null
        // Answers in a row their own voice did not say, and requests for a photo they did not answer.
        @Volatile var unspoken = 0
        @Volatile var photosUnanswered = 0
        // The interaction the microphone is open for, and each request's session when the two differ.
        @Volatile var listening: String? = null
        val sessionOf = ConcurrentHashMap<String, String>()
        // A session's first turn, by the session's id: the glasses play an answer only under the turn's own id (#265).
        val firstTurns = ConcurrentHashMap<String, String>()
        /** Takes the first question heard on [mic] and says which turn to answer; null once it is answered or closed. */
        fun claimFirst(mic: String): String? {
            val turn = firstTurns[mic] ?: mic
            if (turn in closed || !claimed.add(turn)) return null
            if (turn != mic) {
                claimed.add(mic)
                sessionOf[turn] = mic
            }
            return turn
        }
        // The first turns opened by openTurn, whose question the glasses left to the server.
        val opened: MutableSet<String> = concurrentSet()
        fun leftToServer(mic: String): Boolean = firstTurns[mic]?.let { it in opened } == true
        /** The glasses closed the session [turn] opened: what is still to be answered in it would not be heard. */
        fun endSession(turn: String) {
            if (turn !in opened) return
            val mic = sessionOf[turn] ?: return
            val turns = sessionOf.entries.filter { it.value == mic }.map { it.key }
            closed.add(mic)
            closed.addAll(turns)
            cut.addAll(turns)
        }
        val earsOf = ConcurrentHashMap<String, Ears>()
        @Volatile var m0: Int? = null
        @Volatile var s0: Int? = null
        // The assistant protocol version from their init answer; 0 takes no segmented messages.
        @Volatile var protocol = 0
        val m0Answered = CompletableDeferred<Unit>()
        val s0Answered = CompletableDeferred<Unit>()
        // The stream id the glasses allocate per interaction, from their own 5002.
        val streamIds = ConcurrentHashMap<String, String>()
        @Volatile var latestStream = ""
        // The interaction whose answer may play. A newer one takes its place, and the one playing stops.
        @Volatile var voiced = ""
        val playing = Mutex()
        // The newest question's answer.
        @Volatile var asking: Asking? = null
        // The ids of the lines the glasses asked a voice for: what they say themselves, the phone does not answer too.
        val lines: MutableSet<String> = concurrentSet()
        // Interactions whose ev71 has gone out.
        val speechStarted: MutableSet<String> = concurrentSet()
        val partnerTurns: MutableSet<String> = concurrentSet()
        val partnerSessions = ConcurrentHashMap<String, PartnerSession>()
        @Volatile var currentPartner: PartnerSession? = null
        fun partnerInteraction(id: String): String = partnerSessions[id]?.initialInteraction ?: id
        fun partnerSession(id: String): PartnerSession? = partnerSessions[sessionOf[id] ?: id]
        fun partnerCanAnswer(id: String): Boolean = partnerSession(id)?.let {
            verified(it) && it.interaction == id && id !in closed
        } ?: (id !in partnerTurns)
        fun ended(s: PartnerSession) = s.id in closed
        fun verified(s: PartnerSession) = s.wake.isCompleted && !ended(s)
        fun end(s: PartnerSession) {
            closed.add(s.id)
            s.microphoneEnded = true
            s.wake.complete(false)
        }
        // A start that cannot be served: closed and marked claimed, so no path answers it.
        fun drop(id: String) {
            closed += id
            claimed += id
            speechStarted += id
        }
        /** The turn for an utterance ending at [endMs]: the first, then one more once the last is answered and closed. */
        fun claim(s: PartnerSession, endMs: Long): String? = synchronized(s) {
            val first = s.initialInteraction !in claimed
            val busy = !first && (s.interaction !in answered || s.interaction !in closed || s.microphoneEnded)
            if (ended(s) || busy || endMs <= s.lastSpeechEnd) return null
            s.interaction = if (first) s.initialInteraction else Uuid.random().toString()
            s.lastSpeechEnd = endMs
            claimed.add(s.interaction)
            s.interaction
        }
        // Interactions whose answer has been spoken: what is said after is a follow-up.
        val answered: MutableSet<String> = concurrentSet()
        // Interactions the glasses have closed: an answer that comes later would talk over the next one.
        val closed: MutableSet<String> = concurrentSet()
        // The closed ones whose answer stops where it is. A session turn that only completed is not among them: its
        // answer ends on the VARM, and the glasses may complete it while the audio still goes.
        val cut: MutableSet<String> = concurrentSet()
        // Interactions an answer path has claimed: no other path answers them.
        val claimed: MutableSet<String> = concurrentSet()
        // The newest ev57 of each interaction that came with the microphone open, claimed and waiting for its end.
        val early = ConcurrentHashMap<String, ByteArray>()
        // Questions asked with the wake word rather than as a follow-up: they continue a conversation only right after it.
        val fresh: MutableSet<String> = concurrentSet()
        // Questions the wearer's own wake phrase started, by the phrase: they go to its server (#100).
        val byPhrase = ConcurrentHashMap<String, String>()
        // What the phone heard on each microphone stream, for a speech language the glasses do not have.
        val heard = ConcurrentHashMap<String, CompletableDeferred<String>>()
        val words = ConcurrentHashMap<String, MutableList<String>>()
        // The glasses' assistant language, from their 1026. US until it comes: it also decides if their own voice speaks.
        @Volatile var glassesLocale: Locale = localeOf("en-US")
        val locale: Locale get() = chosenLocale() ?: glassesLocale
        // A partner (3p_) voice: the phone hears and speaks for the glasses.
        val foreign: Boolean get() = glassesVoice()?.startsWith("3p_") == true
        // The end of the microphone's current stream as the phone hears it.
        @Volatile var recognitionDone = CompletableDeferred<Unit>()
        // ev57's field 30, MobileConfig assistant_on_sn.simplify_mwa_message_forwarding. Off (the factory value), and on
        // firmware older than the field (#288), the glasses act on a VARM the moment it lands and end the turn there.
        @Volatile var simplified = true
        // Segmented messages being put back together, by id: their type, size and bytes so far.
        val segments = ConcurrentHashMap<String, Triple<Int, Int, ByteArrayOutputStream>>()
        // The text the glasses read in each question's photo, from their ev65.
        private val ocr = ConcurrentHashMap<String, CompletableDeferred<String>>()
        fun ocrOf(interaction: String): CompletableDeferred<String> = ocr.getOrPut(interaction) { CompletableDeferred() }
        /** The text already read for [interaction], or for the session it was asked in. */
        suspend fun ocrRead(interaction: String): String? =
            listOfNotNull(interaction, sessionOf[interaction]).firstNotNullOfOrNull { ocr[it]?.takeIf { text -> text.isCompleted } }?.await()
        // The glasses' tool calls waiting for their ev312, by JSON-RPC id; and device intents waiting for their ev381.
        val calls = ConcurrentHashMap<String, CompletableDeferred<String>>()
        val handovers = ConcurrentHashMap<String, CompletableDeferred<Pair<Boolean, String>>>()
        val callIds = AtomicInteger(1)

        // The glasses' tool descriptions from tools/list, by name, and when to ask again after no answer.
        val described = ConcurrentHashMap<String, ToolDescription>()
        @Volatile var describeAgainAt = 0L
        // The Display's interactions for questions typed in the app, to the app's turn for each.
        val typedOf = ConcurrentHashMap<String, String>()
        // The model can ask for more than one photo in a turn, so keep the flag across retries.
        val onFrameKillswitch = ConcurrentHashMap<String, Boolean>()
        fun rememberKillswitch(id: String, value: Boolean?) {
            // A repeated start without the flag must not leave the earlier value behind.
            if (value == null) {
                onFrameKillswitch.remove(id)
                return
            }
            if (onFrameKillswitch.size >= 8) onFrameKillswitch.keys.firstOrNull { it != id }?.let(onFrameKillswitch::remove)
            onFrameKillswitch[id] = value
        }
        // Questions typed or handwritten on the Display (ev341): no microphone, so no stream id for the phone's voice.
        val written: MutableSet<String> = concurrentSet()
    }

    /** A photo this side is waiting for, for one interaction. */
    private class PendingImage(val interaction: String) {
        val image = CompletableDeferred<ByteArray>()
        // What came while the photo was awaited, by source, for the log when none did.
        private val seen = ConcurrentHashMap<String, Int>()
        fun saw(source: String) { synchronized(seen) { seen[source] = (seen[source] ?: 0) + 1 } }
        fun count(source: String): Int = seen[source] ?: 0
    }

    @Volatile
    private var pending: PendingImage? = null

    /** A photo that came over airship with no question waiting: some pairs send it just before the question. */
    private class EarlyImage(val bytes: ByteArray, val from: String)

    @Volatile
    private var early: EarlyImage? = null

    /** The phone's messaging, for replies by voice and the model's message tools; set by the notification listener. */
    @Volatile
    var messaging: Messaging? = null
        set(value) {
            field = value
            brain.messaging = value
        }

    // A reply asked for and not yet dictated: the next request's words are its text.
    private class AwaitingReply(val conversation: Conversation, val until: Long)

    @Volatile
    private var awaitingReply: AwaitingReply? = null

    /** The wearer's agents. */
    val agents get() = brain.agents

    /** The models on the phone itself. */
    val onPhone get() = brain.onPhone

    /** A question typed in the app and sent to the Display: started on its 1023, taken by whoever completes [asked] first. */
    private class Typed(val id: String, val text: String) {
        val started = CompletableDeferred<Unit>()
        val asked = CompletableDeferred<Unit>()
    }

    @Volatile
    private var typed: Typed? = null

    init {
        brain.toModelPicture = modelJpeg
        brain.errands.note = ::say
        brain.errands.talking = combine(_phase, liveAi.phase) { now, live ->
            now == AssistantPhase.THINKING || now == AssistantPhase.SPEAKING || live != LiveAiPhase.OFF
        }.stateIn(scope, SharingStarted.Eagerly, false)
        scope.launch { store.config.map { it.enabled }.distinctUntilChanged().drop(1).collect { if (!it) stopErrands() } }
        scope.launch {
            var shown = emptyMap<String, Approval>()
            brain.agents.approvals.collect { waiting ->
                val now = waiting.associateBy { it.id }
                (shown.keys - now.keys).forEach(brain.errandNotices::drop)
                (now - shown.keys).values.forEach(brain.errandNotices::approve)
                shown = now
            }
        }
        scope.launch {
            brain.agents.messages.collect { message ->
                val at = currentTimeMillis()
                diary.record(TurnRecord("agent-${message.id}", at, "", answer = message.text, source = TurnSource.PHONE, conversation = diary.conversationAt(at, windowMs()), from = message.agent))
                brain.errandNotices.message(message)
            }
        }
        scope.launch { brain.agents.notes.collect { say("Agents: $it") } }
        scope.launch { onPhone.notes.collect { say("On this phone: $it") } }
        scope.launch {
            onPhone.state.collect { all ->
                val here = all.filterValues { it == ModelState.Ready }.keys
                val c = store.config.value
                // One just downloaded is for answering without internet.
                val gone = c.onPhone.isNotEmpty() && all[c.onPhone].let { it == null || it == ModelState.Absent || it == ModelState.Broken }
                if (c.onPhone !in here && (here.isNotEmpty() || gone)) {
                    store.update { it.copy(onPhone = here.firstOrNull().orEmpty(), withoutInternet = here.isNotEmpty()) }
                }
            }
        }
        // Its start takes seconds, so it starts as the internet goes, or as a question does.
        scope.launch {
            combine(onPhone.online, _phase, store.config) { online, now, c ->
                c.onPhone.takeIf { c.enabled && it.isNotEmpty() && (c.provider == Provider.PHONE || c.withoutInternet && !online) && now != AssistantPhase.OFF && now != AssistantPhase.WAITING }
                    ?.let { it to (now == AssistantPhase.THINKING) }
            }.distinctUntilChanged().collect { due -> due?.let { onPhone.warm(it.first) } }
        }
        scope.launch {
            combine(
                connection.state.map { it.link == LinkState.READY }.distinctUntilChanged(),
                store.config.map { it.enabled }.distinctUntilChanged(),
            ) { ready, enabled -> ready to enabled }.collectLatest { (ready, enabled) ->
                dropLink()
                // A pause is the Live view's move to Wi-Fi, which Live AI's own camera causes.
                if (!ready && !connection.paused) liveAi.end("the glasses disconnected")
                _phase.value = when {
                    !enabled -> AssistantPhase.OFF
                    !ready -> AssistantPhase.WAITING
                    else -> AssistantPhase.REGISTERING
                }
                if (ready && enabled) connection.submit { mux -> scope.launch { bringUp(mux) } }
                // Off, the phone's own start still goes out.
                else if (ready && start != null) connection.submit { mux -> scope.launch { startOnly(mux) } }
            }
        }
        scope.launch { camera.frames.collect { if (it) liveAi.onFirstFrame() } }
        // A language switch restarts the glasses' assistant, which closes our channels: register again once it settles.
        scope.launch {
            connection.errors.collect { e ->
                if (e.serviceId == SVC_ASSISTANT && e.errorId in CHANNEL_GONE) link?.let { registerAgain(it, e.channelId) }
            }
        }
        // Before the glasses connect, prepare the language last heard from them.
        scope.launch {
            prepareSpeech(link?.let(::spoken) ?: chosenLocale()
                ?: store.config.value.speechLanguage.takeIf { it.isNotEmpty() }?.let(::localeOf)
                ?: speechPrefs.getString("language", null)?.let(::localeOf) ?: phoneLocale)
        }
        // A speech language of the wearer's own needs the phone's model for it.
        scope.launch {
            store.config.map { it.speechLanguage }.distinctUntilChanged().collect { tag ->
                if (tag.isNotEmpty() && chosenLocale() == null) prepareSpeech(localeOf(tag))
            }
        }
        scope.launch {
            glassesPhotos.arrived.collect { (id, bytes) ->
                pending?.saw("svc53")
                if (pending != null && offerImage(bytes, "svc53 photo $id")) glassesPhotos.take(id)
            }
        }
        // A day's lines are written again once its latest conversation has closed.
        scope.launch {
            diary.turns.map { list -> list.lastOrNull()?.let { it.date to it.at } }.distinctUntilChanged().collectLatest { last ->
                val (date, at) = last ?: return@collectLatest
                val closes = at + windowMs() - currentTimeMillis()
                if (closes > 0) delay(closes + LINES_GRACE_MS)
                writeLines(date)
            }
        }
        // While the Live runs over Wi-Fi the Bluetooth session is paused; the assistant registers on the Wi-Fi one.
        scope.launch {
            liveSession.collectLatest { mux ->
                if (mux != null && store.config.value.enabled) {
                    say("Moving the assistant onto the Live view's Wi-Fi session")
                    bringUp(mux)
                }
            }
        }
    }

    // The photo for a question can come as a file beside the session, over airship on Android, in a namespace the
    // media import refuses.

    /** Whether a file of [size] bytes offered in [namespace] is taken for the photo; [sharing] in the sharing namespace. */
    internal fun wantsFile(namespace: String, size: Long, sharing: Boolean): Boolean {
        pending?.saw("airship")
        val waiting = (pending != null && size < PHOTO_MAX_BYTES) ||
            (sharing && store.config.value.enabled && size < EARLY_MAX_BYTES)
        if (waiting) say("Taking ${size / 1000} KB in namespace \"$namespace\" for the photo")
        return waiting
    }

    /** A file taken for the photo, for the question waiting or the one about to come; decoded off the reader. */
    internal fun takeFile(bytes: ByteArray, namespace: String) {
        val got = EarlyImage(bytes, "airship \"$namespace\"")
        early = got
        scope.launch { offerEarly(got) }
        scope.launch {
            delay(EARLY_IMAGE_MS)
            if (early === got) early = null
        }
    }

    /** A media file of [size] bytes, before the import has it: [read] when a question waits for its photo. */
    internal fun peekFile(size: Long, read: () -> ByteArray) {
        if (pending == null || size >= PHOTO_MAX_BYTES) return
        val bytes = read()
        scope.launch { offerImage(bytes, "the media namespace") }
    }

    private fun say(text: String) {
        _notes.tryEmit(text)
    }

    // A turn on a link that has gone leaves the phase alone.
    private fun setPhase(l: Link, p: AssistantPhase) {
        if (link === l) _phase.value = p
    }

    /** [interaction]'s turn is over: the glasses listen again, unless a newer one has taken its place. */
    private fun setDone(l: Link, interaction: String) {
        if (l.voiced != interaction) return
        // One that came too late for this question is not the next one's.
        glassesPhotos.forget()
        setPhase(l, AssistantPhase.LISTENING)
    }

    /** The model at work on [interaction]'s answer, which ends when the wearer gives it up or asks something else. */
    private class Asking(val interaction: String, val did: Deeds) {
        @Volatile
        private var work: Job? = null

        suspend fun <T> run(ask: suspend () -> T): T = coroutineScope {
            val asked = async(start = CoroutineStart.LAZY) { ask() }
            work = asked
            if (did.over) asked.cancel()
            asked.await()
        }

        fun stop() {
            did.over = true
            work?.cancel()
        }
    }

    /** Stops the model still at work on an answer before [interaction]'s: [now], or once what a tool is changing is done. */
    private fun stopAnswer(l: Link, interaction: String, now: Boolean) {
        val last = l.asking?.takeIf { it.interaction != interaction } ?: return
        if (now) return last.stop()
        last.did.over = true
        scope.launch {
            last.did.settled()
            last.stop()
        }
    }

    @Volatile
    private var again: Job? = null

    /** [channel] of [l] was closed or answered closed: if it is m0 or s0, register again once the glasses settle. */
    private fun registerAgain(l: Link, channel: Int) {
        val ours = listOfNotNull(l.m0, l.s0).map { it and 0x7FFF }
        if ((channel and 0x7FFF) !in ours) return
        synchronized(this) {
            again?.cancel()
            again = scope.launch {
                delay(REGISTER_AGAIN_MS)
                if (link !== l || connection.state.value.link != LinkState.READY) return@launch
                say("The glasses' assistant closed our channels; registering again")
                connection.submit { mux -> scope.launch { if (l.answers) bringUp(mux) else startOnly(mux) } }
            }
        }
    }

    /** The phone's speech model for [locale], asked for once per language. */
    private fun prepareSpeech(locale: Locale) {
        speech?.prepare(locale, ::say)
    }

    // --- bring-up ------------------------------------------------------------

    /** The link went or is replaced: its partner sessions end and the ears for its microphone stop. */
    private fun dropLink() {
        link?.let { k -> k.partnerSessions.values.forEach(k::end) }
        if (link != null) start?.stopped()
        ears?.stop()
        ears = null
        _hears.value = false
        _microphone.value = null
        link = null
    }

    /** Register m0 and s0, declare the companion's resources, announce a session. */
    private suspend fun bringUp(mux: DataXConnection) {
        val l = Link(mux)
        dropLink()
        link = l
        try {
            val client = Uuid.random().toString()
            val session = "${currentTimeMillis()}-${Uuid.random()}"
            fun registration(endpoint: String) = Wire.fieldString(1, session) +
                Wire.fieldString(2, client) + Wire.fieldString(3, endpoint) + Wire.fieldVarint(4, 2)

            val m0 = mux.openChannel(SVC_ASSISTANT).also { l.m0 = it }
            mux.send(m0, registration("$client-m0"), messageType = MT_INIT_MESSAGE_REQUEST, serviceId = SVC_ASSISTANT)
            withTimeoutOrNull(4_000) { l.m0Answered.await() } ?: say("The glasses did not answer the assistant's message registration")
            opening(l, m0)
            val s0 = mux.openChannel(SVC_ASSISTANT).also { l.s0 = it }
            mux.send(s0, registration("$client-s0"), messageType = MT_INIT_STREAM_REQUEST, serviceId = SVC_ASSISTANT)
            withTimeoutOrNull(4_000) { l.s0Answered.await() } ?: say("The glasses did not answer the assistant's stream registration")

            // In this order, as the app declares them. Without them the glasses take the audio and play nothing.
            fun id() = Wire.fieldString(1, Uuid.random().toString())
            val resources = listOfNotNull(
                (os.assistantPairedDevice to Wire.fieldString(1, "${currentTimeMillis()}-${Uuid.random()}")).takeIf { start == null },
                MT_AIR_RESOURCES_UNAVAILABLE to id(),
                MT_LIVE_MODE_AIR_RESOURCES_UNAVAILABLE to id(),
                MT_DEVICE_ACTIVE to ByteArray(0),
                MT_NUM_OF_DEVICES_PAIRED to "1".encodeToByteArray(),
                MT_LIVE_MODE_AIR_RESOURCES_AVAILABLE to id(),
                MT_AIR_RESOURCES_AVAILABLE to id(),
            )
            for ((type, payload) in resources) {
                mux.send(m0, payload, messageType = type)
                delay(30)
            }
            announceSession(mux, m0)
            setPhase(l, AssistantPhase.LISTENING)
            say("Registered as the glasses' assistant (protocol ${l.protocol}): \"Hey Meta\" now comes to Visor")
        } catch (cancelled: CancellationException) {
            // The session went away while registering, such as a Wi-Fi one ending: not a failure.
            throw cancelled
        } catch (error: Exception) {
            if (link === l) say("Could not register as the assistant: ${error.message}")
        }
    }

    /** With the assistant off: the message channel alone, for the phone's own start. */
    private suspend fun startOnly(mux: DataXConnection) {
        val l = Link(mux, answers = false)
        dropLink()
        link = l
        try {
            val client = Uuid.random().toString()
            val m0 = mux.openChannel(SVC_ASSISTANT).also { l.m0 = it }
            val registration = Wire.fieldString(1, "${currentTimeMillis()}-${Uuid.random()}") + Wire.fieldString(2, client) +
                Wire.fieldString(3, "$client-m0") + Wire.fieldVarint(4, 2)
            mux.send(m0, registration, messageType = MT_INIT_MESSAGE_REQUEST, serviceId = SVC_ASSISTANT)
            withTimeoutOrNull(4_000) { l.m0Answered.await() } ?: say("The glasses did not answer the message registration")
            opening(l, m0)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (link === l) say("Could not open svc15: ${error.message}")
        }
    }

    /** The phone's own start, in order, as soon as the glasses answer the message channel. */
    private suspend fun opening(l: Link, m0: Int) {
        val start = start ?: return
        for ((type, payload) in start.messages()) {
            l.mux.send(m0, payload, messageType = type)
            delay(30)
        }
        if (link === l) start.started(l.mux, m0)
    }

    /** Four events that tell the glasses a working assistant backend is behind this client. */
    private suspend fun announceSession(mux: DataXConnection, m0: Int) {
        val sid = Uuid.random().toString()
        val firstFrame = ThriftWriter().str(1, sid).i32(2, 1).i32(3, 0).done()
        for ((event, body) in serverHello(sid) + (EV_LIVE_AI_CLIENT_RECEIVED_FIRST_FRAME to firstFrame)) {
            mux.send(m0, netEvent(event, body), messageType = MT_NET_EVENT)
            delay(20)
        }
    }

    // --- the responder ---------------------------------------------------------

    override suspend fun closed(channelId: Int, connection: DataXConnection) {
        val l = link ?: return
        if (connection === l.mux) registerAgain(l, channelId)
    }

    override suspend fun respond(message: DataXMessage, connection: DataXConnection) {
        val l = link ?: return
        // The Wi-Fi session gets this responder too; only the link we registered on is ours.
        if (connection !== l.mux) return
        val payload = message.payload
        if (!l.answers) return startHeard(l, message.info.messageType, payload)
        when (val type = message.info.messageType) {
            // InitChannelResponse {1 protocolVersion, 2 lifecycleId, 3 connectionId, 4 channelId}, or the bare version in
            // 4 bytes of their byte order; nothing is version 0.
            MT_INIT_MESSAGE_RESPONSE -> {
                l.protocol = when {
                    payload.size > 4 -> runCatching { Wire.parse(payload).varint(1).toInt() }.getOrDefault(0)
                    payload.size == 4 -> payload.le32At(0)
                    else -> 0
                }
                l.m0Answered.complete(Unit)
            }
            MT_INIT_STREAM_RESPONSE -> l.s0Answered.complete(Unit)
            MT_RUNNING_LOCALE -> {
                l.glassesLocale = parseLocale(payload)
                say("The glasses' assistant speaks ${l.glassesLocale.getDisplayName(ENGLISH)}" +
                    if (l.foreign) "; Visor hears and answers in ${l.locale.getDisplayName(ENGLISH)}" else "")
                speechPrefs.edit().putString("language", l.glassesLocale.toLanguageTag()).apply()
                prepareSpeech(spoken(l))
            }
            MT_STREAM_HEADER -> {
                _hears.value = true
                pressTime.pressed()
                val header = Wire.parse(payload)
                val stream = header.bytes(1).decodeToString()
                val interaction = header.bytes(2).decodeToString()
                _microphone.value = OpenMicrophone(
                    Uuid.random().toString(), interaction,
                    if (liveAi.active) MicrophoneStart.LIVE_AI else started?.takeIf { it.first == interaction }?.second,
                )
                // Short ids are real: Orca sends "2" (#145).
                if (stream.isNotBlank()) {
                    l.streamIds[interaction] = stream
                    l.latestStream = stream
                }
                if (liveAi.active) liveAi.onMicHeader(hex(payload)) else listen(l, interaction)
            }
            // The microphone: Live AI's, or one turn's, which the server may have to recognise itself.
            MT_STREAM_AUDIO, 0 -> if (liveAi.active) liveAi.onMic(payload) else ears?.hear(payload)
            MT_STREAM_END -> {
                _hears.value = false
                _microphone.value = null
                l.listening?.let { l.partnerSessions[it] }?.microphoneEnded = true
                micEnded?.complete(Unit)
                ears?.finish()
            }
            MT_STREAM_STATUS -> streamStatus(payload.decodeToString())
            // A custom wake word sample, recorded on the glasses for an enrolment.
            CustomWakeWord.MT_ENROLLMENT_HEADER -> wakeWord.onStream(type, payload)
            // The same audio messages carry a voice note.
            CustomWakeWord.MT_STREAMER_DATA, CustomWakeWord.MT_STREAMER_END ->
                if (wakeWord.recording) wakeWord.onStream(type, payload) else voiceNotes.onStream(type, payload)
            VoiceNotes.MT_AUDIO_HEADER -> voiceNotes.onStream(type, payload)
            MT_ENVELOPE -> envelope(l, payload)
            // Some glasses send the same messages bare, without the envelope.
            MT_NET_EVENT, MT_START_INTERACTION, MT_SEGMENTED_HEADER, MT_SEGMENTED_BUFFER -> inner(l, type, payload)
            MT_TIME_STRETCH_ENABLED, MT_TTS_BUFFER_CONFIG, MT_MMAI_ENABLED, MT_ASSISTANT_READY, MT_STREAM_CONSUMED,
            MT_INCOMING_NOTIFICATION_RESPONSE -> Unit
            else -> if (start?.heard(type, payload) != true) say("Message type $type, ${payload.size} bytes ${hex(payload)}")
        }
    }

    /** With the assistant off, the message channel carries only the phone's start. */
    private suspend fun startHeard(l: Link, type: Int, payload: ByteArray) {
        when (type) {
            MT_INIT_MESSAGE_RESPONSE -> l.m0Answered.complete(Unit)
            MT_ENVELOPE -> {
                val m0 = l.m0 ?: return
                val env = Wire.parse(payload)
                if (env.has(1)) l.mux.send(m0, Wire.fieldVarint(1, env.varint(1)), messageType = MT_ENVELOPE_ACK)
                start?.heard(env.varint(2).toInt(), env.bytes(3))
            }
            else -> start?.heard(type, payload)
        }
    }

    private suspend fun envelope(l: Link, payload: ByteArray) {
        val m0 = l.m0 ?: return
        val env = Wire.parse(payload)
        // Unacked, the glasses resend the same envelope for minutes.
        if (env.has(1)) l.mux.send(m0, Wire.fieldVarint(1, env.varint(1)), messageType = MT_ENVELOPE_ACK)
        inner(l, env.varint(2).toInt(), env.bytes(3))
    }

    /** A start of interaction or a NetEvent, from an envelope or sent bare. */
    private suspend fun inner(l: Link, type: Int, blob: ByteArray) {
        val m0 = l.m0 ?: return
        if (type == MT_START_INTERACTION) return startInteraction(l, m0, blob)
        if (type == MT_SEGMENTED_HEADER || type == MT_SEGMENTED_BUFFER) return segment(l, type, blob)
        if (type != MT_NET_EVENT) {
            if (start?.heard(type, blob) != true) say("An envelope carrying type $type, ${blob.size} bytes ${hex(blob)}")
            return
        }
        val event = try {
            parseNetEvent(blob)
        } catch (error: Exception) {
            say("An unreadable event (${error.message})")
            return
        }
        when (event.id) {
            EV_WW_VERIFICATION_COMPLETE -> {
                val fields = runCatching { Thrift.loads(event.body) }.getOrDefault(emptyMap())
                val session = l.partnerSessions[fields[1].asText()] ?: return
                if (!l.ended(session)) session.wake.complete(true)
                if (l.verified(session)) say("3p: wake verified for session ${session.id}")
            }
            EV_SESSION_MODE_UPDATE_RESPONSE -> {
                val fields = runCatching { Thrift.loads(event.body) }.getOrDefault(emptyMap())
                val id = fields[1].asText()
                // Mode 2 is LIVE_AI: no speech confirmation, the session is the server's to serve.
                if (fields[2] == MODE_LIVE_AI) {
                    l.partnerSessions.values.forEach(l::end)
                    l.currentPartner = null
                    liveAi.onModeLiveAi(id, fields)
                    return
                }
                if (liveAi.active) liveAi.end("the session went back to mode ${fields[2]}")
                // The glasses wait for this confirmation before they hand over the transcript.
                val interaction = l.partnerInteraction(id)
                if (interaction.isNotEmpty() && l.speechStarted.add(interaction)) {
                    l.mux.send(m0, netEvent(EV_START_OF_USER_SPEECH, ThriftWriter().str(1, interaction).done()), messageType = MT_NET_EVENT)
                }
            }
            EV_SESSION_STATE_UPDATE -> {
                mirrorState(l, m0, event.body)
                val state = runCatching { Thrift.loads(event.body) }.getOrDefault(emptyMap())
                if (state[1] in PARTNER_END_STATES) {
                    l.partnerSessions.values.forEach(l::end)
                }
                if (liveAi.active && state[2] == 0L) liveAi.end("the session closed")
            }
            EV_REMOTE_INTERACTION_COMPLETE -> {
                val fields = runCatching { Thrift.loads(event.body) }.getOrDefault(emptyMap())
                fields[1].asText().takeIf { it.isNotEmpty() }?.let {
                    val interaction = l.partnerInteraction(it)
                    l.closed.add(interaction)
                    if (!l.sessionTurn || fields[2] != REMOTE_SUCCESS) l.cut.add(interaction)
                    if (fields[2] != REMOTE_SUCCESS) l.endSession(interaction)
                    // A completed turn is closed, which with its answer lets the session take the next; a failed one ends it.
                    l.partnerSession(it)?.let { session ->
                        if (it == session.id || (interaction == session.interaction && fields[2] != REMOTE_SUCCESS)) l.end(session)
                    }
                }
                // Only now is it sure that no ev57 came: some glasses send it seconds after the question, with its photo (#234).
                l.leftOpen?.let { store.keepOpen(it, true) }
                l.leftOpen = null
                say("Remote interaction complete ${deep(fields)}")
                liveAi.end("the glasses completed the interaction")
            }
            EV_FRAME_KEEP_ALIVE_RESPONSE, EV_KEEP_MWA_ALIVE -> Unit
            // The answer's display action, passed on to the phone; the glasses wait for the phone to take it.
            EV_ACTION_FULFILLMENT_REQUEST -> {
                val id = runCatching { Thrift.loads(event.body)[1].asStruct()[1].asText() }.getOrDefault("")
                l.mux.send(m0, netEvent(EV_ACTION_FULFILLMENT_RESPONSE, ThriftWriter().str(1, id).bool(2, true).done()), messageType = MT_NET_EVENT)
            }
            EV_MWA_VOICE_INTERACTION_CLOSE_REQUEST -> voiceInteractionClosed(l, event.body)
            EV_FULFILLMENT_REQUEST -> fulfillmentRequest(l, event.body)
            EV_TTS_REQUEST -> scope.launch { speakLine(l, event.body) }
            EV_MMAI_INTERACTION_REQUEST -> mmaiRequest(l, event.body)
            EV_DEVICE_VOICE_STATE -> voiceState(event.body)
            EV_REMOTE_IMAGE_CAPTURE_RESPONSE -> {
                pending?.saw("ev74")
                say("The glasses took the photo: ${describe(event.body)}")
            }
            EV_ICA_TRANSPORT_ACK -> say("The glasses on the call announcement: ${describe(event.body)}")
            CustomWakeWord.EV_RESULT -> wakeWord.onResult(runCatching { Thrift.loads(event.body) }.getOrDefault(emptyMap()))
            // ev387 acknowledges a tool call; ev396 is the tool registry sync sent at connect: nothing to answer.
            EV_MCP_REQUEST_ACK, EV_CARBON_CROSS_SURFACE -> Unit
            EV_LIVE_AI_STATE_UPDATE -> liveAi.onState(runCatching { Thrift.loads(event.body)[2] as? Long }.getOrNull())
            EV_EXTERNAL_TRANSCRIPTION_REQUEST -> externalTranscription(l, event.body)
            EV_MCP_RESPONSE -> glassesReply(l, event.body)
            EV_REMOTE_INTENT_RESPONSE -> handoverReply(l, event.body)
            else -> say("${eventName(event.id)} (${event.id}), ${event.body.size} bytes ${describe(event.body)}")
        }
    }

    private fun noteStart(interaction: String, start: MicrophoneStart) {
        if (interaction.isEmpty()) return
        started = interaction to start
        _microphone.updateFlow { if (it?.interaction == interaction) it.copy(start = start) else it }
    }

    /** 1023 StartInteraction: Live AI's, a typed question's, a 3p session's, or a plain turn. */
    private suspend fun startInteraction(l: Link, m0: Int, blob: ByteArray) {
        turnAt = currentTimeMillis()
        val fields = runCatching { Thrift.loads(blob) }.getOrDefault(emptyMap())
        // After a switch to LIVE_AI the next interaction is the session's.
        val live = fields[5] == LIVE_AI_USE_CASE || liveAi.phase.value == LiveAiPhase.STARTING
        noteStart(
            fields[1].asText(),
            when {
                live -> MicrophoneStart.LIVE_AI
                fields[3] == WAKE_WORD_INVOCATION -> MicrophoneStart.WAKE_WORD
                fields[3] in FOLLOW_UP_INVOCATIONS -> MicrophoneStart.FOLLOW_UP
                else -> MicrophoneStart.OTHER
            },
        )
        if (live) {
            l.currentPartner?.let(l::end)
            l.currentPartner = null
            voiceNotes.makeWay()
            // The question that started it: its recogniser would be in the way of Live AI's.
            ears?.stop()
            ears = null
            liveAi.onStartInteraction(fields, spoken(l))
            return
        }
        // Use case 7 opens a session ("SCI", English): there the glasses never speak text from the phone.
        l.sessionTurn = fields[5] == SESSION_USE_CASE
        val id = fields[1].asText()
        // A press or "Hey Meta" stops the answer still playing, before the new question is heard. Not a start of the
        // glasses' own, such as a notification read out (use case 10), nor another of the answer's own session.
        val asks = l.sessionTurn || (fields[5] ?: PLAIN_USE_CASE) == PLAIN_USE_CASE
        if (id.isNotEmpty() && asks && l.voiced != id && l.sessionOf[l.voiced] != id) {
            l.voiced = id
            stopAnswer(l, id, now = false)
            setPhase(l, AssistantPhase.LISTENING)
        }
        l.rememberKillswitch(id, namedKillswitch(fields))
        val firstTurn = fields[18].asStruct()[40].asText()
        if (l.sessionTurn && id.isNotEmpty() && firstTurn.isNotBlank() && firstTurn != id) {
            l.firstTurns[id] = firstTurn
            l.rememberKillswitch(firstTurn, namedKillswitch(fields))
        }
        // On a voice's session turns the glasses never speak the phone's text, so the phone speaks; a plain turn undoes it.
        // Field 4 names the voice, or is a boolean on newer firmware, which names it in 18.4 (#260).
        val named = fields[4].asText().ifEmpty { fields[18].asStruct()[4].asText().takeIf { VOICE_ID.matches(it) }.orEmpty() }
        l.sessionVoice = named.takeIf { l.sessionTurn && it.isNotEmpty() }
        named.takeIf { it.isNotEmpty() && !it.startsWith("3p_") }?.let { voice ->
            val marked = voice in store.sessionVoices.value
            if (l.sessionTurn && !marked) {
                store.markSessionVoice(voice)
                say("$voice runs session turns: the phone speaks")
            } else if (!l.sessionTurn && marked) {
                store.forgetSessionVoice(voice)
                say("$voice runs plain turns again")
            }
        }
        // 55 isTranscriptionRequest: a turn that starts from text, as the question typed in the app does.
        if (fields[55] == true && id.isNotEmpty()) typed?.let { t ->
            l.typedOf[id] = t.id
            t.started.complete(Unit)
        }
        say("Start interaction ${deep(fields)}")
        val serverAsrContext = fields[18].asStruct()
        if (serverAsrContext[30].asText().startsWith("3p_")) {
            startPartner(l, m0, id, serverAsrContext[40].asText(), byWakeWord = fields[3] == WAKE_WORD_INVOCATION)
        } else {
            l.currentPartner?.let(l::end)
            l.currentPartner = null
        }
    }

    /** A 3p session's first turn [interaction]: confirmed to the glasses with ev337 and ev71. */
    private suspend fun startPartner(l: Link, m0: Int, session: String, interaction: String, byWakeWord: Boolean) {
        if (session.isBlank() || interaction.isBlank() || interaction == session) {
            l.drop(session)
            return say("3p: missing or colliding initInteractionId for session $session; dropped")
        }
        val known = l.partnerSessions[session]
        if (known != null) {
            if (known.initialInteraction != interaction) say("3p: conflicting start for session $session; dropped")
            return
        }
        if (l.sessionOf.containsKey(interaction) || l.partnerSessions.containsKey(interaction) || session in l.partnerTurns) {
            l.drop(session)
            return say("3p: reused session or interaction ID; dropped")
        }
        l.partnerSessions.values.forEach(l::end)
        val partner = PartnerSession(session, interaction, byWakeWord)
        l.partnerSessions[session] = partner
        l.currentPartner = partner
        l.sessionOf[interaction] = session
        l.partnerTurns.add(interaction)
        val body = ThriftWriter().str(1, interaction).done()
        l.mux.send(m0, netEvent(EV_START_REMOTE_INTERACTION, body), messageType = MT_NET_EVENT)
        l.mux.send(m0, netEvent(EV_START_OF_USER_SPEECH, body), messageType = MT_NET_EVENT)
        l.speechStarted.add(interaction)
        say("3p: sent ev337 and ev71 for $interaction in session $session")
    }

    /** A tool call's answer, ev312 {1 jsonContent}: handed to the call waiting for its JSON-RPC id. */
    private fun glassesReply(l: Link, body: ByteArray) {
        val json = runCatching { Thrift.loads(body)[1].asText() }.getOrDefault("")
        val id = runCatching { JSONObject(json).opt("id")?.toString() }.getOrNull() ?: return say("An unreadable tool answer")
        l.calls[id]?.complete(json)
    }

    /** ev381 {1 requestId, 2 success, 3 message}: the glasses' answer to a device intent they were asked to run. */
    private fun handoverReply(l: Link, body: ByteArray) {
        val f = runCatching { Thrift.loads(body) }.getOrNull() ?: return
        l.handovers[f[1].asText()]?.complete((f[2] == true) to f[3].asText())
    }

    /**
     * ev59 MwaVoiceInteractionCloseRequest {1 interactionId, 2 audioLogData {3 transcription}}: the glasses end a turn. One
     * they never asked about they did themselves, as "play something": it goes in the diary with its words.
     */
    private fun voiceInteractionClosed(l: Link, body: ByteArray) {
        val f = runCatching { Thrift.loads(body) }.getOrNull() ?: return
        val id = f[1].asText().takeIf { it.isNotEmpty() } ?: return
        val interaction = l.partnerInteraction(id)
        l.closed.add(interaction)
        l.cut.add(interaction)
        val partner = l.partnerSession(id) ?: l.currentPartner
        if (partner != null) {
            if (id == partner.id) l.end(partner)
            if (!l.verified(partner) || interaction !in l.partnerTurns) return
        }
        val words = f[2].asStruct()[3].asText().trim()
        if (interaction in l.claimed || words.isEmpty() || isWakeWordOnly(words)) return
        say("The glasses did a question of ${words.length} characters themselves")
        val turn = claimTyped(l, interaction, words)
        if (turn != null) return update(turn) { it.copy(problem = ON_GLASSES) }
        record(TurnRecord(interaction, currentTimeMillis(), words, problem = ON_GLASSES))
    }

    /** The app's turn when [interaction] is the question typed there, now claimed; null once the app answered it. */
    private fun claimTyped(l: Link, interaction: String, words: String): String? {
        val t = typed
        val id = l.typedOf[interaction] ?: t?.takeIf { plain(it.text) == plain(words) }?.id ?: return null
        if (t != null && t.id == id) {
            typed = null
            t.started.complete(Unit)
            if (!t.asked.complete(Unit)) return null
        }
        l.typedOf[interaction] = id
        return id
    }

    /** ev341 ExternalTranscriptionRequest: a question typed or handwritten, on the Display or in the app; no audio comes. */
    private fun externalTranscription(l: Link, body: ByteArray) {
        if (!display()) return say("${eventName(EV_EXTERNAL_TRANSCRIPTION_REQUEST)} ($EV_EXTERNAL_TRANSCRIPTION_REQUEST), ${body.size} bytes ${describe(body)}")
        if (l.m0 == null || l.s0 == null) return say("A question came before the assistant channels were up; dropped")
        val f = runCatching { Thrift.loads(body) }.getOrNull() ?: return say("An unreadable transcription request, ${body.size} bytes ${hex(body)}")
        val interaction = f[1].asText()
        val words = f[2].asText().trim()
        if (interaction.isEmpty() || words.isEmpty() || !l.claimed.add(interaction)) return
        val turn = claimTyped(l, interaction, words)
        if (turn == null) l.fresh.add(interaction)
        l.written.add(interaction)
        say("Read ${words.length} characters (${if (f[4] == true) "handwritten" else "typed"}${if (turn != null) " in the app" else ""})")
        val question = turn?.let { diary.turn(it)?.question } ?: words
        scope.launch { answer(l, interaction, question, Visual.NONE, turn = turn ?: interaction) }
    }

    /** 1002 opens a segmented message, 1003 carries its pieces; the whole one goes on as its own type. */
    private suspend fun segment(l: Link, type: Int, blob: ByteArray) {
        val f = Wire.parse(blob)
        val id = f.bytes(if (type == MT_SEGMENTED_HEADER) 3 else 2).decodeToString()
        if (type == MT_SEGMENTED_HEADER) {
            l.segments[id] = Triple(f.varint(1).toInt(), f.varint(2).toInt(), ByteArrayOutputStream())
            return
        }
        val (kind, size, bytes) = l.segments[id] ?: return say("A segment of unknown message $id")
        bytes.write(f.bytes(1))
        if (f.varint(3) == 0L) return
        l.segments.remove(id)
        if (bytes.size() != size) return say("Segmented message $id came to ${bytes.size()} bytes of $size")
        inner(l, kind, bytes.toByteArray())
    }

    /**
     * ev65 MmaiInteractionRequest {1 interactionId, 2 ocrResult, 3 ocrPatchUuids}: the text the glasses' own OCR read in
     * the photo for a visual question.
     */
    private fun mmaiRequest(l: Link, body: ByteArray) {
        val f = runCatching { Thrift.loads(body) }.getOrNull() ?: return say("An unreadable MmaiInteractionRequest")
        val interaction = f[1].asText()
        pending?.saw("ev65")
        val text = glassesOcr(f[2].asText())
        say(if (text == null) "Unreadable OCR from the glasses" else "The glasses read ${text.lines().count { it.isNotEmpty() }} lines of text in the photo for $interaction")
        // Without text the question goes on at once.
        l.ocrOf(interaction).complete(text.orEmpty())
    }

    /** ev339 echoed straight back as ev333, field for field. */
    private suspend fun mirrorState(l: Link, m0: Int, body: ByteArray) {
        val state = runCatching { Thrift.loads(body) }.getOrNull() ?: return
        val w = ThriftWriter()
        for (f in state.keys.sorted()) {
            val v = state[f]
            if (v is Long) w.i32(f, v.toInt())
        }
        l.mux.send(m0, netEvent(EV_SESSION_STATE_BROADCAST, w.done()), messageType = MT_NET_EVENT)
    }

    /**
     * The newest ev57 of [interaction], kept while the microphone was open: acted on [EARLY_VERDICT_MS] after the
     * microphone's end, unless newer words came by then, or after [EARLY_MIC_CAP_MS] with the microphone still open.
     */
    private suspend fun early(l: Link, interaction: String, mic: CompletableDeferred<Unit>) {
        withTimeoutOrNull(EARLY_MIC_CAP_MS) { mic.await() }
        if (mic.isCompleted) delay(EARLY_VERDICT_MS)
        val body = l.early.remove(interaction) ?: return
        if (link !== l || interaction in l.closed) return
        fulfillmentRequest(l, body, held = true)
    }

    /** ev307: the live transcript, or what the glasses are about to say themselves. */
    private fun voiceState(body: ByteArray) {
        val f = runCatching { Thrift.loads(body) }.getOrNull() ?: return
        val words = f.values.filterIsInstance<String>().firstOrNull { it.isNotBlank() && !isUuid(it) } ?: return
        say("Glasses: ${words.length} characters")
    }

    /** ev57, the question as the glasses heard it; [held] when it waited for the microphone's end in [early]. */
    private fun fulfillmentRequest(l: Link, body: ByteArray, held: Boolean = false) {
        if (l.m0 == null || l.s0 == null) return say("A question came before the assistant channels were up; dropped")
        val m = runCatching { Thrift.loads(body) }.getOrNull() ?: return say("An unreadable question, ${body.size} bytes ${hex(body)}")
        val interaction = l.partnerInteraction(m[1].asText())
        val partner = l.partnerSession(interaction) ?: l.currentPartner
        if (partner != null) {
            if (l.foreign || l.ended(partner) || interaction in l.closed || interaction !in l.partnerTurns) return
            if (!l.verified(partner)) {
                scope.launch { if (awaitPartnerWake(l, interaction)) fulfillmentRequest(l, body) }
                return
            }
            if (link !== l || !l.partnerCanAnswer(interaction)) return
        }
        val transcript = m[2].asStruct()[1].asStruct()[1].asText()
        if (interaction.isEmpty()) return
        l.leftOpen = null
        l.sessionVoice?.let { store.keepOpen(it, false) }
        // The glasses can send an early guess mid-press, then the final words once the microphone closes: while it
        // is open, the newest ev57 is kept, already claimed, and acted on once it ends. Not a
        // follow-up's, nor a partner voice's: there the glasses keep the microphone open past the question.
        val waited = l.early.remove(interaction) != null
        if (!held && !waited && !l.claimed.add(interaction)) return
        val stream = micEnded
        val midPress = partner == null && !l.foreign && !l.sessionTurn && m[11] !in FOLLOW_UP_INVOCATIONS
        if (!held && midPress && stream != null && !stream.isCompleted && l.listening != null) {
            l.early[interaction] = body
            l.listening?.takeIf { it != interaction }?.let {
                l.sessionOf[interaction] = it
                l.claimed.add(it)
            }
            say("Heard ${transcript.length} characters with the microphone still open: waiting for its end")
            if (!waited) scope.launch { early(l, interaction, stream) }
            return
        }
        // The newest words stand: an earlier guess of this press is not answered.
        if (!held) l.early.clear()
        if (m[11] !in FOLLOW_UP_INVOCATIONS) l.fresh.add(interaction)
        // ev57 field 59, wakewordInfo {4 text}: the phrase that woke the glasses. Neither Hey Meta nor Hey Muse is the wearer's own.
        val woken = m[59].asStruct()[4].asText().trim()
        val phrase = store.config.value.phraseConfig
        if (woken.isNotEmpty() && phrase != null && !WAKE_WORD_ONLY.matches(woken.replace('_', ' ')) && !woken.contains("muse", ignoreCase = true)) {
            l.byPhrase[interaction] = woken
            say("Woken by the wearer's own phrase: the question goes to ${phrase.baseUrl}")
        }
        // In a session the request has its own id; the microphone's is the session's, and it is the same turn. A held
        // request was matched to its microphone as it came.
        if (interaction !in l.partnerTurns && !held) {
            l.listening?.takeIf { it != interaction }?.let {
                l.sessionOf[interaction] = it
                l.claimed.add(it)
            }
        }
        m[8].asText().takeIf { it.isNotBlank() && !l.streamIds.containsKey(interaction) }?.let { l.streamIds[interaction] = it }
        l.simplified = m[30] as? Boolean ?: ((release ?: 0) >= SIMPLIFIED_SINCE)
        l.askedVoice = m[10].asText().takeIf { VOICE_ID.matches(it) }
        // Newer firmware, or another pair, which says every language.
        if (l.simplified) l.askedVoice?.substringBefore('.')?.takeIf { it in store.sessionVoices.value }?.let(store::forgetSessionVoice)
        // The glasses' own understanding of the request, e.g. IN:REPLY_MESSAGE, and its slots: fields 23 and 26, or the
        // OnDeviceIntent {1 name, 4 slots} that Meta's schema puts in 55 and in understanding.nluResult, with 23 and 26 flags.
        val nlu = m[55].asStruct().ifEmpty { m[2].asStruct()[2].asStruct()[2].asStruct() }
        val intent = m[23].asText().ifEmpty { nlu[1].asText() }
        val slots = m[26] as? Map<*, *> ?: nlu[4]
        // Of a language the glasses do not hear they understand nothing.
        val visual = Visual.from(m, intent.takeUnless { l.foreign || store.config.value.speechLanguage.isNotEmpty() }.orEmpty())
        say("Heard ${transcript.length} characters (request ${describe(body)}, understanding ${describeRead(m[2])})")
        // The question typed in the app: no audio, and the model answers it whatever the glasses made of it.
        claimTyped(l, interaction, transcript)?.let { turn ->
            say("The Display asked the question typed in the app")
            val question = diary.turn(turn)?.question ?: transcript
            scope.launch { answer(l, interaction, question, visual, toolbox(l, m), turn) }
            return
        }
        say("Understood $intent, slots ${(slots as? Map<*, *>)?.keys?.joinToString() ?: "none"}")
        if (wantAudio() && awaitingReply?.takeIf { currentTimeMillis() < it.until } == null) {
            if (intent == "IN:START_LIVE_AI" || (intent == "IN:WAKE_WORD" && interaction in l.closed)) {
                doneWithoutModel(intent)
                return
            }
            // A held request's microphone has ended, and a new press may have opened another since.
            val mic = (if (held) l.sessionOf[interaction] else l.listening) ?: interaction
            val turnEars = l.earsOf[mic] ?: ears
            val ended = if (held) null else micEnded
            val followUp = m[11] in FOLLOW_UP_INVOCATIONS || l.foreign
            val glasses = toolbox(l, m)
            if (l.foreign) ears?.finish()
            scope.launch {
                if (!followUp && ended != null) withTimeoutOrNull(AUDIO_TAIL_MS) { ended.await() }
                if (link !== l || interaction in l.closed) return@launch
                val audio = turnEars?.wav()
                if (audio != null) {
                    say("Sending ${audio.size / 1000} KB of audio to the model")
                    // Of a language the glasses do not hear, only the phone's words can hold an app's phrase.
                    val phones = l.foreign || (store.config.value.speechLanguage.isNotEmpty() && chosenLocale() == null)
                    val said = if (phones) l.words[mic]?.joinToString(" ")?.trim().orEmpty() else transcript
                    appOrAnswer(l, interaction, transcript, visual, glasses, audio, said, intent)
                } else if (!l.foreign) {
                    say("No microphone audio came for $interaction; answering from transcript")
                    if (!doneWithoutModel(intent)) dispatch(l, interaction, transcript, intent, slots, visual, body, glasses)
                } else {
                    say("No microphone audio came for $interaction")
                }
            }
            return
        }
        // The wearer speaks a language the glasses have no pack for: their words and their understanding of them are
        // not the wearer's. The phone's, in that language, answer instead; the glasses' only if the phone heard nothing.
        if (store.config.value.speechLanguage.isNotEmpty() && chosenLocale() == null) {
            val mic = (if (held) l.sessionOf[interaction] else l.listening) ?: interaction
            scope.launch {
                // The whole stream as heard, or, where the glasses keep the microphone open and it never ends, the
                // words once the phone hears no more of them: a pause splits a question into several utterances.
                val done = l.heard.getOrPut(mic) { CompletableDeferred() }
                val whole = withTimeoutOrNull(OWN_WORDS_MS) {
                    if (!l.sessionTurn && micEnded?.isCompleted == true) return@withTimeoutOrNull done.await()
                    var known = 0
                    var quiet = 0L
                    while (!done.isCompleted && (known == 0 || quiet < SETTLE_MS)) {
                        delay(QUIET_POLL_MS)
                        val count = l.words[mic]?.size ?: 0
                        quiet = if (count == known && l.earsOf[mic]?.talking != true) quiet + QUIET_POLL_MS else 0L
                        known = count
                    }
                    if (done.isCompleted) done.await() else null
                }
                val own = (whole ?: l.words[mic]?.joinToString(" "))?.trim()
                l.heard.remove(mic)
                l.words.remove(mic)
                if (own.isNullOrEmpty()) say("The phone heard nothing; answering the glasses' words") else say("Heard ${own.length} characters myself")
                appOrAnswer(l, interaction, own?.takeIf { it.isNotEmpty() } ?: transcript, visual)
            }
            return
        }
        // A language the glasses do not hear: their words and their understanding of them are noise, the phone's stand.
        if (l.foreign) {
            val heard = l.recognitionDone
            val mic = l.listening ?: interaction
            val glasses = toolbox(l, m)
            // The question has ended. In a follow-up the glasses keep the microphone open past it, and the phone's
            // recogniser gives its words only at the end of the audio, so it is told the end here.
            ears?.finish()
            scope.launch {
                withTimeoutOrNull(HEARD_WAIT_MS) { heard.await() }
                val text = l.words[mic]?.joinToString(" ")?.trim().orEmpty()
                val language = l.locale.getDisplayLanguage(ENGLISH)
                if (text.isEmpty() || isWakeWordOnly(text)) {
                    say("Heard nothing in $language myself for $interaction")
                    return@launch speakTurn(l, interaction, "", "Tell the wearer you did not catch the question.")
                }
                say("Heard ${text.length} characters myself, in $language")
                dispatch(l, interaction, text, "", null, visual, body, glasses)
            }
            return
        }
        if (doneWithoutModel(intent)) return
        dispatch(l, interaction, transcript, intent, slots, visual, body, toolbox(l, m))
    }

    /** An intent the glasses or the phone carry out themselves, with nothing for the model to answer: true when [intent] is one. */
    private fun doneWithoutModel(intent: String): Boolean {
        when (intent) {
            // The glasses fulfil this one themselves, by switching the session to Live AI; an answer would talk over it.
            "IN:START_LIVE_AI" -> say("Live AI asked for; the glasses start it themselves")
            // "Hey Meta" and nothing after it: the glasses close the turn at once.
            "IN:WAKE_WORD" -> Unit
            // Meta's server answers these with an action Visor cannot write; the phone starts and stops it itself.
            "IN:START_CONVERSATION_FOCUS", "IN:STOP_CONVERSATION_FOCUS", "IN:PAUSE_CONVERSATION_FOCUS", "IN:RESUME_CONVERSATION_FOCUS" -> {
                say("Conversation focus: $intent")
                when (intent) {
                    "IN:START_CONVERSATION_FOCUS" -> hearing.start(null)
                    "IN:RESUME_CONVERSATION_FOCUS" -> hearing.resume()
                    else -> hearing.stop()
                }
            }
            // The same for a group conversation: the glasses' group app (svc28 app 47) finds or opens the group itself.
            "IN:START_GROUP_CONVERSATION", "IN:JOIN_GROUP_CONVERSATION", "IN:LEAVE_GROUP_CONVERSATION" -> {
                val type = if (intent == "IN:LEAVE_GROUP_CONVERSATION") SnApp.MT_STOP_APP else SnApp.MT_START_APP
                connection.submit { it.sendOnService(SVC_STATUS, type, SnApp.app(APP_GROUP_CONVERSATIONS)) }
                say("Group conversation: $intent")
            }
            else -> return false
        }
        return true
    }

    /** A question in words: a dictated reply, a reply asked for, a media control done on the phone, or an answer. */
    private fun dispatch(
        l: Link, interaction: String, transcript: String, intent: String, slots: Any?, visual: Visual, body: ByteArray, glasses: GlassesToolbox?,
    ) {
        val waiting = awaitingReply?.takeIf { currentTimeMillis() < it.until }
        when {
            // Given up, in the glasses' understanding or in the wearer's words.
            waiting != null && (intent in CANCEL_INTENTS || saysNeverMind(withoutWakeWord(transcript))) -> {
                say("The reply asked for was cancelled")
                scope.launch { giveUp(l, interaction, transcript) }
            }
            // The message itself, as the glasses heard it: their content slot, else the whole utterance.
            waiting != null -> scope.launch {
                sendReply(l, interaction, transcript, waiting.conversation, slot(slots, "SL:CONTENT_EXACT").ifEmpty { transcript })
            }
            intent == "IN:REPLY_MESSAGE" -> scope.launch { replyRequested(l, interaction, transcript, slot(slots, "SL:CONTENT_EXACT")) }
            // A device action the glasses understood: they run it, and the model answers only if they do not.
            display() && intent in DEVICE_INTENTS -> scope.launch {
                if (!handOver(l, interaction, transcript, body, intent)) answer(l, interaction, transcript, visual, glasses)
            }
            // Left to the server by the glasses: the phone's player does them at once.
            phone != null && intent in MEDIA_CONTROLS -> scope.launch { mediaControl(phone, l, interaction, transcript, MEDIA_CONTROLS.getValue(intent)) }
            else -> scope.launch { appOrAnswer(l, interaction, transcript, visual, glasses, intent = intent) }
        }
    }

    /**
     * A question that names an app goes to the app, not the model. A partner turn keeps Meta's own flow. [said] is the
     * wearer's words where they are not [question]. With [audio], the model hears that instead of reading [question].
     */
    private suspend fun appOrAnswer(
        l: Link, interaction: String, question: String, visual: Visual, glasses: GlassesToolbox? = null, audio: ByteArray? = null,
        said: String = question, intent: String = "",
    ) {
        val claim = if (said.isEmpty() || interaction in l.partnerTurns) null else apps.claim(said)
        if (claim != null) appAnswer(l, interaction, said, intent, claim)
        else answer(l, interaction, if (audio != null) "" else question, visual, glasses, audio = audio, fallbackTranscript = if (audio != null) question else "")
    }

    /** [claim]'s app answers the question, in the glasses' voice; when it does not in time, the wearer hears so. */
    private suspend fun appAnswer(l: Link, interaction: String, transcript: String, intent: String, claim: AppClaim) {
        if (!awaitPartnerWake(l, interaction)) return
        val started = currentTimeMillis()
        record(TurnRecord(interaction, started, transcript))
        say("${claim.app} answers $interaction")
        l.voiced = interaction
        stopAnswer(l, interaction, now = false)
        setPhase(l, AssistantPhase.THINKING)
        val waiting = scope.launch { holdOn(l, interaction) }
        val budget = (processingTimeoutS() ?: FACTORY_PROCESSING_S) * 1000 - DELIVERY_MS
        val reply = try {
            apps.answer(claim, interaction, transcript, intent, budget)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            say("${claim.app} failed to answer: ${e.message}")
            null
        }
        // Given up, or another question asked meanwhile, which has the voice now.
        if (l.voiced != interaction) {
            waiting.cancel()
            say("The wearer moved on before ${claim.app} answered; not sending it")
            return update(interaction) {
                it.copy(answer = reply?.text.orEmpty(), problem = if (reply == null) ANSWER_STOPPED else ANSWER_TOO_LATE, modelMs = currentTimeMillis() - started)
            }
        }
        if (reply == null) {
            waiting.cancel()
            update(interaction) { it.copy(problem = "${claim.app} did not answer") }
            return speakTurn(l, interaction, transcript, "Tell the wearer that the app ${claim.app} did not answer.")
        }
        val answered = listOf(ToolAction(claim.app, "answered", true))
        update(interaction) { it.copy(answer = reply.text, modelMs = currentTimeMillis() - started, actions = answered) }
        if (l.simplified) waiting.cancel()
        try {
            val sentMs = deliver(l, interaction, transcript, reply.text, listen = reply.listen, asked = started)
            l.answered.add(interaction)
            update(interaction) { it.copy(sentMs = sentMs) }
        } catch (error: Exception) {
            say("${claim.app}'s answer did not reach the glasses: ${error.message}")
            update(interaction) { it.copy(problem = error.why()) }
        } finally {
            waiting.cancel()
            setDone(l, interaction)
        }
    }

    /** The Display's own tools for this turn, as Meta's server names them (ev57 field 54). */
    private fun toolbox(l: Link, m: Map<Int, Any?>): GlassesToolbox? {
        if (!display()) return null
        val advertised = (m[54] as? List<*>).orEmpty().flatMap { server -> (server.asStruct()[2] as? List<*>).orEmpty().map { it.asText() } }
        val live = liveAiTools(advertised).joinToString("\n")
        if (live.isNotEmpty() && live != speechPrefs.getString(LIVE_TOOLS, null)) speechPrefs.edit().putString(LIVE_TOOLS, live).apply()
        return glassesToolbox(advertised, { full, input -> glassesCall(l, full, input) }, { names -> describeTools(l, names) })
    }

    /** The Display's own tools for Live AI, which names none itself: those the last question brought. */
    private fun liveToolbox(): GlassesToolbox? {
        if (!display()) return null
        val names = speechPrefs.getString(LIVE_TOOLS, null)?.split('\n') ?: return null
        return glassesToolbox(names, ::liveGlassesCall)
    }

    // The Live AI interaction in which the glasses left a tool call unanswered.
    @Volatile
    private var toolsUnanswered = ""

    /** Whether the glasses take tool calls during Live AI is not known: after one they do not answer, the rest fail at once. */
    private suspend fun liveGlassesCall(full: String, input: JSONObject): ToolResult {
        val session = liveAi.interaction
        val l = link
        if (l == null || toolsUnanswered == session) return NO_GLASSES_ANSWER
        return glassesCall(l, full, input).also { if (it === NO_GLASSES_ANSWER) toolsUnanswered = session }
    }

    /**
     * The glasses' own descriptions of [names] (MCP tools/list over ev311), for tools Visor does not know, such as a
     * web app's: asked once a link and kept, and not again for a minute after an ask they did not answer.
     */
    private suspend fun describeTools(l: Link, names: List<String>): Map<String, ToolDescription> {
        fun known() = names.mapNotNull { n -> (l.described[n] ?: l.described[n.substringAfterLast('.')])?.let { n to it } }.toMap()
        if (names.all { n -> l.described.containsKey(n) || l.described.containsKey(n.substringAfterLast('.')) }) return known()
        if (currentTimeMillis() < l.describeAgainAt) return known()
        val json = mcp(l, "tools/list", JSONObject(), DESCRIBE_WAIT_MS)
        val found = json?.let(::toolDescriptions).orEmpty()
        if (found.isEmpty()) {
            l.describeAgainAt = currentTimeMillis() + DESCRIBE_RETRY_MS
            say("The glasses did not describe their tools ${names.joinToString()}")
        } else {
            l.described.putAll(found)
            say("The glasses described ${found.size} tools")
        }
        return known()
    }

    // --- replying ------------------------------------------------------------

    private suspend fun replyRequested(l: Link, interaction: String, transcript: String, content: String) {
        val conversation = messaging?.lastAnnounced()
        if (conversation != null && content.isNotEmpty()) return sendReply(l, interaction, transcript, conversation, content)
        record(TurnRecord(interaction, currentTimeMillis(), transcript))
        if (conversation == null) return speakTurn(l, interaction, transcript, "Tell the wearer there is no message to reply to.")
        awaitingReply = AwaitingReply(conversation, currentTimeMillis() + REPLY_WAIT_MS)
        say("Asking what to reply to ${conversation.sender} on ${conversation.app}")
        speakTurn(l, interaction, transcript, "Ask the wearer what they want to reply to ${conversation.toldAs()}.")
    }

    private suspend fun sendReply(l: Link, interaction: String, transcript: String, conversation: Conversation, text: String) {
        awaitingReply = null
        record(TurnRecord(interaction, currentTimeMillis(), transcript))
        val messenger = messaging
        val why = if (messenger == null) "the notification listener is not running" else messenger.reply(conversation, text)
        say(if (why == null) "Replied to ${conversation.sender} on ${conversation.app}, ${text.length} characters" else "Could not reply to ${conversation.sender}: $why")
        speakTurn(
            l, interaction, transcript,
            if (why == null) "Tell the wearer the reply to ${conversation.toldAs()} was sent." else "Tell the wearer the reply to ${conversation.toldAs()} could not be sent.",
        )
    }

    // The model words the sentence, so it reads the sender only while it may read messages.
    private fun Conversation.toldAs() = if (PhoneData.MESSAGES in store.config.value.withheld) "the last message" else sender

    private suspend fun mediaControl(phone: Phone, l: Link, interaction: String, transcript: String, control: MediaControl) {
        val done = phone.control(control)
        record(TurnRecord(interaction, currentTimeMillis(), transcript, actions = listOf(control.action(done))))
        say(if (done.failure == null) "${control.what}: done in ${done.app.ifEmpty { "the phone's player" }}" else "${control.what} did not work: ${done.failure}")
        speakTurn(
            l, interaction, transcript,
            if (done.failure == null) "Tell the wearer in two or three words that ${control.done}."
            else "Tell the wearer briefly that it did not work: ${done.failure}.",
        )
    }

    /**
     * A tool call on the glasses: ev311 {1 jsonContent} with a JSON-RPC id, answered by ev312 with the same id. Only
     * while the turn is open, which is while the model is asked.
     */
    private suspend fun glassesCall(l: Link, full: String, input: JSONObject): ToolResult {
        if (l.m0 == null) return ToolResult("the glasses are not connected", true)
        val json = mcp(l, "tools/call", JSONObject().put("name", full).put("arguments", input), MCP_WAIT_MS)
        say(if (json == null) "The glasses did not answer $full" else "The glasses answered $full")
        return json?.let(::glassesResult) ?: NO_GLASSES_ANSWER
    }

    // One JSON-RPC request to the glasses' MCP runtime (ev311), and its answer (ev312) with the same id, or null.
    private suspend fun mcp(l: Link, method: String, params: JSONObject, waitMs: Long): String? {
        val m0 = l.m0 ?: return null
        val id = l.callIds.getAndIncrement().toString()
        val reply = CompletableDeferred<String>()
        l.calls[id] = reply
        try {
            val request = JSONObject().put("jsonrpc", "2.0").put("id", id.toInt()).put("method", method).put("params", params)
            sendNetEvent(l, m0, netEvent(EV_MCP_REQUEST, ThriftWriter().str(1, request.toString()).done()))
            return withTimeoutOrNull(waitMs) { reply.await() }
        } finally {
            l.calls.remove(id)
        }
    }

    /**
     * Asks the glasses to call [number] over hands-free, as they do for a contact they know. False when they cannot take
     * it; true says only that it was sent, so whether a call starts shows on the phone.
     */
    suspend fun dial(number: String): Boolean {
        val release = release ?: return false
        val l = link ?: return false
        val m0 = l.m0 ?: return false
        if (release < DIALS_SINCE) return false
        val request = Wire.fieldString(1, number) + Wire.fieldString(2, l.voiced)
        return runCatching { l.mux.send(m0, request, messageType = MT_NATIVE_CALL_REQUEST) }.isSuccess
    }

    /**
     * Has the glasses press [control]'s key on the phone's player, as a tap on their touchpad does. False when they
     * cannot; true says only that it was sent, so whether music plays shows on the phone.
     */
    suspend fun press(control: MediaControl): Boolean {
        val release = release ?: return false
        val l = link ?: return false
        val m0 = l.m0 ?: return false
        val (operation, since) = control.operation
        if (release < since) return false
        val command = Wire.fieldVarint(1, operation) + Wire.fieldString(2, Uuid.random().toString())
        return runCatching { l.mux.send(m0, command, messageType = MT_MEDIA_CONTROL) }.isSuccess
    }

    /**
     * A device intent the glasses understood, handed back as ev380 {1 requestId, 2 interactionId, 3 intent}, the intent
     * as they sent it. True when they ran it and the wearer hears it done; false leaves the turn to the model.
     */
    private suspend fun handOver(l: Link, interaction: String, transcript: String, body: ByteArray, intent: String): Boolean {
        val m0 = l.m0 ?: return false
        val raw = Thrift.rawStruct(body, 55) ?: return false
        val requestId = Uuid.random().toString()
        val answer = CompletableDeferred<Pair<Boolean, String>>()
        l.handovers[requestId] = answer
        val (done, message) = try {
            sendNetEvent(l, m0, netEvent(EV_REMOTE_INTENT_REQUEST, ThriftWriter().str(1, requestId).str(2, interaction).struct(3, raw).done()))
            withTimeoutOrNull(INTENT_WAIT_MS) { answer.await() } ?: (false to "no answer")
        } finally {
            l.handovers.remove(requestId)
        }
        say("Glasses intent $intent handed back: ${if (done) "done" else "not done"} ($message)")
        if (!done) return false
        if (diary.turn(interaction) == null) record(TurnRecord(interaction, currentTimeMillis(), transcript))
        speakTurn(l, interaction, transcript, "Tell the wearer in two or three words that it is done.")
        return true
    }

    /** Speak, as this interaction's answer, a sentence the model writes from [what] in the glasses' language. */
    private suspend fun speakTurn(l: Link, interaction: String, transcript: String, what: String) {
        if (!awaitPartnerWake(l, interaction)) return update(interaction) { it.copy(problem = "the glasses closed this question") }
        l.voiced = interaction
        setPhase(l, AssistantPhase.THINKING)
        try {
            val text = brain.phrase(what, spoken(l))
            val late = interaction in l.closed || l.voiced != interaction
            update(interaction) { it.copy(answer = text, problem = if (late) ANSWER_TOO_LATE else it.problem) }
            if (late) say("The turn was over before the answer was ready; not sending it") else deliver(l, interaction, transcript, text)
        } catch (error: Exception) {
            say("Could not answer: ${error.message}")
            update(interaction) { it.copy(problem = error.why()) }
        } finally {
            setDone(l, interaction)
        }
    }

    // --- answering -----------------------------------------------------------

    /** [turn] is the diary's turn for it: the interaction's own, or the app's for a question typed there. */
    private suspend fun answer(
        l: Link, interaction: String, transcript: String, visual: Visual, glasses: GlassesToolbox? = null, turn: String = interaction,
        audio: ByteArray? = null, fallbackTranscript: String = "",
    ) {
        if (!awaitPartnerWake(l, interaction)) return
        val words = transcript.ifEmpty { fallbackTranscript }
        // One typed in the app or on the Display is a question like any other.
        if (turn == interaction && interaction !in l.written && saysNeverMind(withoutWakeWord(words))) return giveUp(l, interaction, words)
        val started = currentTimeMillis()
        if (turn == interaction) record(TurnRecord(interaction, started, transcript))
        if (audio != null) keepAudio(turn, audio)
        if (interaction in l.partnerTurns) {
            try {
                preamble(l, interaction, words, words)
                say("3p: sent final transcription for $interaction")
            } catch (error: Exception) {
                l.partnerSession(interaction)?.let(l::end)
                say("Could not finish the 3p question: ${error.message}")
                update(turn) { it.copy(problem = error.why()) }
                return
            }
        }
        // A new question stops the answer still playing, and the model still at work on it.
        l.voiced = interaction
        stopAnswer(l, interaction, now = false)
        val did = Deeds()
        val asking = Asking(interaction, did).also { l.asking = it }
        setPhase(l, AssistantPhase.THINKING)
        var problem = ""
        // During the Live every question comes with the picture: the wearer is showing it.
        val live = if (store.config.value.vision) runCatching { liveFrame() }.getOrNull()?.let { modelJpeg(it) } else null
        if (live != null) say("Answering with the Live view's picture")
        val partner = interaction in l.partnerTurns
        val alwaysPhoto = store.config.value.alwaysPhoto
        // A question only the phone heard names no photo, but the glasses may have sent one while it was asked (#298).
        val brought = !visual.glassesCaptured && glassesPhotos.waiting
        val visualQuestion = live != null || (store.config.value.vision &&
            ((alwaysPhoto && l.photosUnanswered < PHOTO_TRIES) || brought || visual.glassesCaptured || visual.glassesWantImage || (!partner && audio == null && soundsVisual(transcript))))
        val image = live ?: if (visualQuestion) photo(l, interaction, visual) else null
        if (image != null) keepPhoto(turn, image)
        fun checkCameraTurn(needsCamera: Boolean = true) {
            check(!needsCamera || store.config.value.vision) { "camera use is disabled" }
            check(link === l && interaction !in l.closed && l.partnerCanAnswer(interaction)) { "the glasses closed this question" }
        }
        val capturePhoto: (suspend () -> ByteArray?)? = if ((partner || audio != null) && store.config.value.vision && !visualQuestion) {
            {
                checkCameraTurn()
                photo(l, interaction, visual).also { captured ->
                    checkCameraTurn()
                    if (captured != null) keepPhoto(turn, captured)
                }
            }
        } else null
        val cameraForTurn: (suspend (CameraAction) -> Boolean)? = if (partner && !visualQuestion) {
            { action ->
                checkCameraTurn(action != CameraAction.STOP_RECORDING)
                // Once sent, what the glasses did is the result, even if they closed the turn meanwhile.
                cameraAction(action)
            }
        } else null
        // The glasses' OCR of the photo they took comes just after the question; a model without vision has only this.
        val read = visual.ocr.ifEmpty {
            when {
                visual.glassesCaptured -> ocrAfter(l, interaction, visual, started, seen = image != null)
                brought -> l.ocrRead(interaction)
                else -> null
            }
        }
        val note = listOfNotNull(
            (if (alwaysPhoto && !visual.glassesCaptured && !visual.glassesWantImage) {
                "A photo from the glasses was requested with this question, but it did not arrive; mention that only if the question needs what the wearer sees."
            } else if (l.onFrameKillswitch[interaction] == true) {
                // Otherwise the wearer never learns where the switch is (#180).
                "The wearer seems to ask about what they see, but the photo from the glasses did not arrive. The glasses have a camera killswitch on that may block it: say so briefly, and that it can be turned off in Visor, under Settings, Advanced, Feature flags."
            } else {
                "The wearer seems to ask about what they see, but the photo from the glasses did not arrive; say so briefly."
            }).takeIf { visualQuestion && image == null && read.isNullOrBlank() },
            read?.takeIf { it.isNotBlank() }?.let { "The glasses' OCR read this text in what the wearer sees, line by line, with errors: ${it.take(MAX_OCR)}" },
            "The phone heard this question, wake word and all: its first words may be ${customWakePhrase?.let { "\"Hey Meta\" or \"$it\"" } ?: "\"Hey Meta\""} misheard, even as a number. Leave them out."
                .takeIf { l.foreign && audio == null },
        ).joinToString(" ")
        // The phrase server takes the question when the glasses say their own phrase woke them, or when the question
        // starts with the phrase enrolled on them (#100).
        val byPhrase = store.config.value.phraseConfig != null &&
            (l.byPhrase.containsKey(interaction) || customStart?.containsMatchIn(transcript.trim()) == true)
        if (byPhrase && !l.byPhrase.containsKey(interaction)) say("The question starts with \"$customWakePhrase\": it goes to ${store.config.value.phraseBaseUrl}")
        val waiting = scope.launch { holdOn(l, interaction) }
        val mayBeQuiet = !l.sessionTurn || partner
        val aloud = aloud(l, interaction, transcript, fallbackTranscript.takeIf { audio != null }.orEmpty(), started) {
            if (l.simplified) waiting.cancel()
        }
        val reply = try {
            // The glasses give up after their processing timeout; speech and streaming need the last seconds of it.
            val budget = (processingTimeoutS() ?: FACTORY_PROCESSING_S) * 1000 - DELIVERY_MS
            val left = (budget - (currentTimeMillis() - started)).coerceAtLeast(MIN_MODEL_MS)
            asking.run {
                within(left, aloud) {
                    brain.answer(withoutCustomWake(transcript), spoken(l), pastOf(turn, image == null), image, note, glasses = glasses,
                        canEnd = interaction !in l.partnerTurns, capturePhoto = capturePhoto, cameraAction = cameraForTurn,
                        audio = audio, fallbackQuestion = fallbackTranscript, byPhrase = byPhrase, did = did,
                        quiet = mayBeQuiet && store.config.value.quietAfterActions, conversation = diary.turn(turn)?.conversation, budgetMs = left, say = aloud?.let { it::say })
                }
            }
        } catch (error: Exception) {
            if (aloud?.begun == true) aloud.stopped(error, did) else {
                // A model with nothing to say after its tools did what was asked, or while one goes on, is no failure.
                if (did.over) problem = ANSWER_STOPPED
                else if (error !is NothingSaid || !did.worked && !did.running) problem = error.why() + lanHint(error)
                Reply(if (did.over) "" else fallback(spoken(l), error, did), did.remembered, did.actions, conversation = did.movedTo, closes = did.closes)
            }
        }
        val begun = aloud?.begun == true
        if (aloud?.cutShort == true) problem = ANSWER_CUT_SHORT
        val text = reply.text
        val diaryText = text.ifEmpty { reply.actions.asAnswer() }
        val shownQuestion = if (audio != null && !reply.heardAudio && fallbackTranscript.isNotBlank()) fallbackTranscript else transcript
        if (audio != null && !reply.heardAudio && problem.isEmpty()) say("This model refused audio; answered from the transcript")
        // Without simplified forwarding the VARM follows the audio, and the glasses keep waiting for it until then.
        if (l.simplified && interaction !in l.partnerTurns) waiting.cancel()
        val modelMs = currentTimeMillis() - started
        if (problem.isNotEmpty() && problem != ANSWER_STOPPED && !begun) say("The model did not answer: $problem")
        if (reply.conversation != null || reply.closes) update(turn) { it.copy(conversation = reply.conversation ?: it.conversation, closes = reply.closes) }
        if (!begun && (did.over || interaction in l.closed || interaction in l.partnerTurns && (link !== l || !l.partnerCanAnswer(interaction)))) {
            waiting.cancel()
            say("${if (did.over) "The wearer moved on" else "The glasses closed this turn"} before the answer was ready (${modelMs / 1000} s); not sending it")
            // A turn whose every action worked and that has nothing to say lost nothing to the close.
            val done = text.isEmpty() && problem.isEmpty() && reply.actions.isNotEmpty() && reply.actions.all { it.ok }
            val why = if (done) "" else if (problem == ANSWER_STOPPED) problem else ANSWER_TOO_LATE
            update(turn) { it.copy(question = shownQuestion.ifEmpty { it.question }, answer = diaryText, problem = why, modelMs = modelMs, remembered = reply.remembered, actions = reply.actions, offline = reply.offline) }
            setDone(l, interaction)
            return
        }
        update(turn) { it.copy(question = shownQuestion.ifEmpty { it.question }, answer = diaryText, problem = problem, modelMs = modelMs, remembered = reply.remembered, actions = reply.actions, offline = reply.offline) }
        if (reply.ends) say("The model ended the conversation: the glasses stop listening after this answer")
        // Every tool did what was asked and that is the answer, such as music that now plays: the turn ends without a word,
        // as after a goodbye the model had nothing to add to.
        val quiet = !begun && problem.isEmpty() && (text.isEmpty() || mayBeQuiet && store.config.value.quietAfterActions && !did.needsWords &&
            reply.actions.isNotEmpty() && reply.actions.all { it.ok && it.kind !in SAID_BACK } && !ASKS.containsMatchIn(text))
        try {
            val sentMs = if (begun) {
                aloud!!.end(text, listen = !reply.ends)
            } else if (quiet) {
                speakOnGlasses(l, interaction, shownQuestion, "")
                0L
            } else {
                deliver(l, interaction, shownQuestion, text, listen = !reply.ends, heardAudio = reply.heardAudio, asked = started)
            }
            l.answered.add(interaction)
            l.sessionOf[interaction]?.let { l.answered.add(it) }
            update(turn) { it.copy(sentMs = sentMs) }
        } catch (error: Exception) {
            l.partnerSession(interaction)?.let(l::end)
            say("The answer did not reach the glasses: ${error.message}")
            update(turn) { it.copy(problem = error.why()) }
        } finally {
            waiting.cancel()
            setDone(l, interaction)
        }
    }

    /**
     * The wearer gave up what they were asking, saying [words]: the answer they still waited for is stopped, and the turn
     * ends without the model and without a word, and nothing of it goes in the diary. In a session the ev60 that ends it
     * ends the session too, which is what they want.
     */
    private suspend fun giveUp(l: Link, interaction: String, words: String) {
        // Else what they say next would be sent as the reply.
        awaitingReply = null
        l.voiced = interaction
        stopAnswer(l, interaction, now = true)
        say("The wearer gave up: ending the turn")
        try {
            if (interaction in l.partnerTurns) preamble(l, interaction, words, words)
            speakOnGlasses(l, interaction, words, "", listen = false)
            l.answered.add(interaction)
            l.sessionOf[interaction]?.let { l.answered.add(it) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            l.partnerSession(interaction)?.let(l::end)
            say("The turn could not be ended: ${e.message}")
        } finally {
            setDone(l, interaction)
        }
    }

    /**
     * The glasses' OCR in ev65, waited for from the question's arrival at [started]; null when none came. Without the
     * photo, [seen] false, it is all there is to answer from.
     */
    private suspend fun ocrAfter(l: Link, interaction: String, visual: Visual, started: Long, seen: Boolean): String? {
        val coming = l.ocrOf(interaction)
        val wait = if (seen && visual.requiresOcr == false) OCR_SOON_MS else OCR_WAIT_MS
        val text = if (coming.isCompleted) coming.await() else withTimeoutOrNull(wait - (currentTimeMillis() - started)) { coming.await() }
        if (text == null) say("The glasses sent no text read in the photo (requiresOcr ${visual.requiresOcr ?: "absent"})")
        return text
    }

    /**
     * Keep a partner turn open through response generation and TTS; other turns retain their ev392 keepalive.
     */
    private suspend fun holdOn(l: Link, interaction: String) {
        val partner = interaction in l.partnerTurns
        var seq = 1
        if (partner) say("3p: keeping $interaction open with ev61") else delay(HOLD_ON_MS)
        while (link === l && interaction !in l.closed) {
            val m0 = l.m0 ?: return
            val keep = if (partner) {
                netEvent(EV_PARTIAL_VOICE_INTERACTION_FULFILLMENT_RESPONSE, ThriftWriter().str(2, interaction).bool(3, false).done())
            } else {
                netEvent(EV_KEEP_AIR_SESSION_ALIVE, ThriftWriter().str(1, "AwaitingResponse").i32(2, 20_000).i32(3, seq++).done())
            }
            // m0 closed or the link gone: nothing is waiting any more.
            if (runCatching { l.mux.send(m0, keep, messageType = MT_NET_EVENT) }.isFailure) return
            delay(HOLD_ON_MS)
        }
    }

    /** One Live AI turn: the camera's picture now, the model, and the answer spoken as [sub]. */
    private suspend fun liveAnswer(l: Link, sub: String, question: String, audio: ByteArray? = null) {
        val started = currentTimeMillis()
        val session = liveAi.sessionId.ifEmpty { liveAi.interaction }
        val initialQuestion = if (audio != null) "" else question
        record(TurnRecord(sub, started, initialQuestion, source = TurnSource.LIVE_AI, session = session, conversation = "live-$session"))
        if (audio != null) keepAudio(sub, audio)
        val image = if (liveAi.voiceOnly) null else runCatching { liveFrame() }.getOrNull()?.let { modelJpeg(it) }
        if (image != null) keepPhoto(sub, image)
        var problem = ""
        val did = Deeds()
        val aloud = aloud(l, sub, initialQuestion, question.takeIf { audio != null }.orEmpty(), started, live = true)
        val reply = try {
            brain.answer(initialQuestion, spoken(l), pastOf(sub, image == null), image, liveAiNote(), glasses = liveToolbox(), audio = audio, fallbackQuestion = question, did = did,
                endLive = ::endLiveAi, say = aloud?.let { it::say })
        } catch (error: Exception) {
            if (!currentCoroutineContext().isActive) {
                aloud?.cancel()
                val said = if (aloud?.begun == true) aloud.said else ""
                update(sub) { it.copy(answer = said, problem = if (said.isEmpty()) ANSWER_STOPPED else ANSWER_CUT_SHORT, remembered = did.remembered, actions = did.actions) }
                throw error
            }
            if (aloud?.begun == true) aloud.stopped(error, did) else {
                if (error !is NothingSaid || !did.worked && !did.running) problem = error.why() + lanHint(error)
                Reply(fallback(spoken(l), error, did), did.remembered, did.actions)
            }
        }
        if (aloud?.cutShort == true) problem = ANSWER_CUT_SHORT
        val text = reply.text
        val shownQuestion = if (audio != null && !reply.heardAudio) question else initialQuestion
        update(sub) { it.copy(question = shownQuestion.ifEmpty { it.question }, answer = text, problem = problem, modelMs = currentTimeMillis() - started, remembered = reply.remembered, actions = reply.actions, offline = reply.offline) }
        try {
            if (aloud?.begun == true) aloud.end(text, listen = true) else {
                currentCoroutineContext().ensureActive()
                l.voiced = sub
                deliver(l, sub, shownQuestion, text, live = true, heardAudio = reply.heardAudio, asked = started)
            }
        } catch (error: Exception) {
            currentCoroutineContext().ensureActive()
            say("Live AI: the answer did not reach the glasses: ${error.message}")
            update(sub) { it.copy(problem = error.why()) }
        } finally {
            setPhase(l, AssistantPhase.LISTENING)
        }
    }

    /** Ends Live AI from the phone. When the glasses do not, Visor stops listening and closes the camera all the same. */
    suspend fun stopLiveAi() {
        val ended = try {
            endLiveAi()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            say("Live AI: could not ask the glasses to end it: ${e.message}")
            false
        }
        if (!ended) liveAi.end("stopped on the phone")
    }

    /**
     * Live AI ends at the wearer's word: an ev60 for its own interaction, which the glasses take for a normal end. False
     * when they did not end it.
     */
    private suspend fun endLiveAi(): Boolean {
        val l = link ?: return false
        val m0 = l.m0 ?: return false
        val id = liveAi.interaction.ifEmpty { return false }
        say("Live AI: asking the glasses to end it")
        l.mux.send(m0, netEvent(EV_MWA_VOICE_INTERACTION_COMPLETE, interactionComplete(id, "", streamed = true)), messageType = MT_NET_EVENT)
        val ended = withTimeoutOrNull(LIVE_AI_END_WAIT_MS) { liveAi.phase.first { it == LiveAiPhase.OFF } } != null
        if (!ended) say("Live AI: the glasses did not end it")
        return ended
    }

    /** One of Visor's own [lines] by language, said in the Live AI session. */
    private suspend fun sayInLiveAi(l: Link, lines: Map<String, String>) {
        val text = lines[spoken(l).toLanguageTag().substringBefore('-')] ?: lines.getValue("en")
        try {
            val id = Uuid.random().toString()
            l.voiced = id
            deliver(l, id, "", text, live = true)
        } catch (error: Exception) {
            say("Live AI: could not say what went wrong: ${error.message}")
        } finally {
            setPhase(l, AssistantPhase.LISTENING)
        }
    }

    /**
     * The chosen Live model, or the provider's own default when that one is refused: each has a quota of its own (#264).
     * One that never answers is not followed by a second wait.
     */
    private suspend fun startLiveModelSession(locale: Locale, onFailed: () -> Unit): LiveSession? {
        val base = store.config.value
        val onDemandCamera = liveAi.voiceOnly && base.vision && base.liveVoiceOnlyLook && base.liveProvider != Provider.GROK
        val c = if (liveAi.voiceOnly) base.copy(vision = false) else base
        return try {
            openLiveModel(c, locale, onFailed, onDemandCamera)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val other = c.liveProvider?.liveDefaultModel.orEmpty()
            if (e is LiveModelSilent || other.isBlank() || other == c.effectiveLiveModel) throw e
            say("Live AI: ${c.effectiveLiveModel} did not start (${e.message}); trying $other")
            openLiveModel(c.copy(liveModel = other), locale, onFailed, onDemandCamera)
        }
    }

    private suspend fun openLiveModel(
        c: AssistantConfig,
        locale: Locale,
        onFailed: () -> Unit,
        onDemandCamera: Boolean,
    ): LiveSession? {
        val provider = c.liveProvider ?: return null
        if (!c.hasLiveModel || c.liveService?.let(store::allows) != true) return null
        val protocol = liveProtocolFor(provider, c.effectiveLiveModel)
        val frameGrabber: suspend () -> ByteArray? = { runCatching { liveFrame() }.getOrNull()?.let(modelJpeg) }
        val hasCamera = c.vision && provider != Provider.GROK
        val peek = if (onDemandCamera) VoiceOnlyCameraPeek() else null
        val capturePhoto: (suspend () -> ByteArray?)? = when {
            peek != null -> ({ peek.grab() })
            hasCamera && protocol != LiveProtocol.GEMINI -> frameGrabber
            else -> null
        }
        val note = when {
            provider == Provider.GROK && c.vision ->
                LIVE_AI_BRIEF.trim() + " This voice model cannot see the camera view; if the wearer asks about what they see, say so briefly."
            onDemandCamera ->
                LIVE_AI_VOICE_ONLY_LOOK + if (liveAiDetailed()) LIVE_AI_DETAILED else LIVE_AI_BRIEF
            !c.vision ->
                LIVE_AI_NO_CAMERA + if (liveAiDetailed()) LIVE_AI_DETAILED else LIVE_AI_BRIEF
            else -> liveAiNote()
        }
        val toolset = brain.liveTools(locale, note, glasses = liveToolbox(), hasCamera = hasCamera, capturePhoto = capturePhoto, endLive = ::endLiveAi)
        val session = LiveModelSession(scope, c, locale, toolset, LiveAudioPlayout(), frameGrabber, onSessionFailed = { onFailed() })
        // Nothing holds a session whose start failed or was cancelled, so it must close here or Gemini keeps resuming it.
        try {
            session.start()
        } catch (e: Throwable) {
            session.close()
            throw e
        }
        return session
    }

    /**
     * Briefly turns the Live AI camera on for one fresh frame in voice-only mode, then turns it right back off.
     * Repeated calls within [LIVE_PEEK_CACHE_MS] reuse the frame just taken instead of restarting the camera.
     */
    private inner class VoiceOnlyCameraPeek {
        private val lock = Mutex()
        private var lastAt = 0L
        private var lastJpeg: ByteArray? = null

        suspend fun grab(): ByteArray? = lock.withLock {
            val cached = lastJpeg
            if (cached != null && currentTimeMillis() - lastAt < LIVE_PEEK_CACHE_MS) {
                say("Live AI: reusing recent camera frame")
                return cached
            }
            say("Live AI: peeking through the camera")
            val previous = runCatching { liveFrame() }.getOrNull()
            camera.on()
            try {
                val deadline = currentTimeMillis() + LIVE_PEEK_WAIT_MS
                while (currentTimeMillis() < deadline) {
                    delay(LIVE_PEEK_POLL_MS)
                    val frame = runCatching { liveFrame() }.getOrNull()
                    if (frame != null && (previous == null || !frame.contentEquals(previous))) {
                        val jpeg = modelJpeg(frame)
                        lastJpeg = jpeg
                        lastAt = currentTimeMillis()
                        return jpeg
                    }
                }
                say("Live AI: no camera frame arrived in time")
                return null
            } finally {
                camera.off()
                say("Live AI: camera back off")
            }
        }
    }

    /** Streams a live model's PCM output onto s0 as real-time Opus frames, aborting on barge-in. */
    private inner class LiveAudioPlayout : LivePlayout {
        private val lock = Any()
        // Those not played to their end, in order; audio goes to the last.
        private val bursts = ArrayList<AudioBurst>()
        // The newest burst's end: the next one opens its stream only after it, even when that one was interrupted.
        private var lastDone: CompletableDeferred<Unit>? = null
        private val openedTurns: MutableSet<String> = concurrentSet()
        // Known no longer when the end of the session cuts off a tool.
        private val session = liveAi.sessionId.ifEmpty { liveAi.interaction }

        override val isSpeaking: Boolean
            get() = synchronized(lock) { bursts.isNotEmpty() }

        override fun note(text: String) = say(text)

        override fun recordTurn(
            turnId: String,
            startedAt: Long,
            question: String,
            answer: String,
            photo: ByteArray?,
            remembered: List<String>,
            actions: List<ToolAction>,
        ) {
            val existing = diary.turn(turnId)
            if (existing == null) {
                record(
                    TurnRecord(
                        interactionId = turnId,
                        at = startedAt,
                        question = question,
                        answer = answer,
                        modelMs = if (answer.isNotEmpty()) currentTimeMillis() - startedAt else 0,
                        source = TurnSource.LIVE_AI,
                        session = session,
                        conversation = "live-$session",
                        remembered = remembered,
                        actions = actions,
                    ),
                )
                if (photo != null) keepPhoto(turnId, photo)
            } else {
                update(turnId) { prev ->
                    prev.copy(
                        question = question.ifEmpty { prev.question },
                        answer = answer.ifEmpty { prev.answer },
                        modelMs = if (prev.modelMs == 0L && answer.isNotEmpty()) currentTimeMillis() - startedAt else prev.modelMs,
                        remembered = if (remembered.isNotEmpty()) remembered else prev.remembered,
                        actions = if (actions.isNotEmpty()) actions else prev.actions,
                    )
                }
                if (photo != null && existing.image.isEmpty()) keepPhoto(turnId, photo)
            }
        }

        override fun pushAudio(turnId: String, samples: ShortArray, rate: Int, question: String, answer: String, item: String) {
            synchronized(lock) {
                val cur = bursts.lastOrNull()
                val burst = if (cur != null && !cur.closing && cur.turnId == turnId && cur.item == item) {
                    if (question.isNotEmpty()) cur.question = question
                    if (answer.isNotEmpty()) cur.answer = answer
                    cur
                } else {
                    cur?.close()
                    val sub = if (openedTurns.add(turnId)) turnId else Uuid.random().toString()
                    AudioBurst(sub, turnId, item, rate, question, answer, lastDone).also {
                        bursts += it
                        lastDone = it.done
                        it.start()
                    }
                }
                burst.pushed += samples.size
                burst.chunks.trySend(samples)
            }
        }

        override fun finishAudio(turnId: String) {
            synchronized(lock) { bursts.lastOrNull()?.takeIf { it.turnId == turnId }?.close() }
        }

        override suspend fun awaitAudioIdle() {
            val last = synchronized(lock) { bursts.lastOrNull()?.also { it.close() } } ?: return
            last.done.await()
        }

        override fun interrupt(): List<CutAudio> {
            val cut = synchronized(lock) { bursts.toList().also { bursts.clear() } }
            return cut.mapNotNull { burst ->
                val whole = burst.closing
                burst.interrupted = true
                burst.close()
                burst.job?.cancel()
                // The last packet is padded, so what was sent can be a little longer than the audio.
                val lengthMs = burst.pushed * 1000 / burst.rate
                val sentMs = burst.sentUs / 1000
                if (whole && sentMs >= lengthMs) null else CutAudio(burst.item, minOf(sentMs, lengthMs))
            }
        }

        private inner class AudioBurst(
            val sub: String,
            val turnId: String,
            val item: String,
            val rate: Int,
            @Volatile var question: String,
            @Volatile var answer: String,
            val previousDone: CompletableDeferred<Unit>?,
        ) {
            val chunks = Channel<ShortArray>(Channel.UNLIMITED)
            val done = CompletableDeferred<Unit>()
            @Volatile var closing = false
            @Volatile var interrupted = false
            // Samples taken in, and how long what went to the glasses plays.
            var pushed = 0L
            @Volatile var sentUs = 0L
            var job: Job? = null

            fun close() {
                closing = true
                chunks.close()
            }

            fun start() {
                val run = scope.launch {
                    previousDone?.await()
                    val encoder = runCatching { checkNotNull(voice) { "none was given" }.encoder(rate) }.getOrElse {
                        say("Live AI: no Opus encoder (${it.message})")
                        return@launch
                    }
                    val pendingPackets = ArrayDeque<OpusPacket>()
                    var headerSent = false
                    var openedLink: Link? = null
                    var openedMono = 0L
                    var startNs = 0L

                    suspend fun emitBatch(batch: List<OpusPacket>): Boolean {
                        if (!headerSent) {
                            openedMono = monoNanos() / 1_000_000
                            // Whole even when interrupted: a stream left open without its end would hold the next one.
                            val l = withContext(NonCancellable) { openSubStream(sub, question, answer, openedMono) } ?: return false
                            openedLink = l
                            startNs = monoNanos()
                            headerSent = true
                            sendSubFrame(l, batch, first = true, sub = sub, q = question, a = answer)
                        } else {
                            sendSubFrame(openedLink ?: return false, batch, first = false, sub = sub, q = question, a = answer)
                        }
                        sentUs += batch.sumOf { it.durationUs }
                        val wait = sentUs / 1000 - (monoNanos() - startNs) / 1_000_000
                        if (wait > 0 && !interrupted) delay(wait)
                        return true
                    }

                    try {
                        for (pcm in chunks) {
                            if (interrupted) break
                            encoder.encode(pcm).forEach(pendingPackets::addLast)
                            while (pendingPackets.size >= 2 && !interrupted) {
                                val pair = listOf(pendingPackets.removeFirst(), pendingPackets.removeFirst())
                                if (!emitBatch(pair)) break
                            }
                        }
                        if (!interrupted) {
                            encoder.finish().forEach(pendingPackets::addLast)
                            while (pendingPackets.isNotEmpty() && !interrupted) {
                                val batch = if (pendingPackets.size >= 2) {
                                    listOf(pendingPackets.removeFirst(), pendingPackets.removeFirst())
                                } else {
                                    listOf(pendingPackets.removeFirst())
                                }
                                if (!emitBatch(batch)) break
                            }
                        }
                    } catch (_: CancellationException) {
                    } catch (e: Exception) {
                        say("Live AI: audio stream failed: ${e.message}")
                    } finally {
                        encoder.close()
                        val l = openedLink
                        if (headerSent && l != null) {
                            withContext(NonCancellable) {
                                runCatching { closeSubStream(l, sub, question, answer, openedMono) }
                                update(turnId) { it.copy(sentMs = it.sentMs + sentUs / 1000) }
                                setPhase(l, AssistantPhase.LISTENING)
                                if (answer.isNotBlank()) say("Live AI answered${if (interrupted) " (interrupted)" else ""} with ${answer.length} characters")
                            }
                        }
                    }
                }
                job = run
                // Also when it was cancelled before it ran. One cancelled while it waited is done once those before it are.
                run.invokeOnCompletion {
                    synchronized(lock) { bursts.remove(this) }
                    if (previousDone == null) done.complete(Unit) else previousDone.invokeOnCompletion { done.complete(Unit) }
                }
            }
        }

        private suspend fun openSubStream(sub: String, q: String, a: String, mono: Long): Link? {
            val l = link ?: return null
            val m0 = l.m0 ?: return null
            val s0 = l.s0 ?: return null
            preamble(l, sub, q.ifEmpty { "…" }, a.ifEmpty { "…" })
            val e388 = ThriftWriter().i64(1, currentTimeMillis()).i64(2, mono).str(3, sub).done()
            l.mux.send(m0, netEvent(EV_TTS_START_INFO, e388), messageType = MT_NET_EVENT)
            delay(20)
            val streamId = l.streamIds[sub] ?: l.latestStream
            val header = (if (streamId.isNotEmpty()) Wire.fieldString(1, streamId) else ByteArray(0)) +
                Wire.fieldString(2, sub) + Wire.fieldVarint(4, 1) + Wire.fieldVarint(7, 1) + Wire.fieldVarint(19, 1)
            if (streamId.isEmpty()) say("Live AI: no stream id from the glasses; audio may not play")
            l.mux.send(s0, header, messageType = MT_STREAM_HEADER)
            setPhase(l, AssistantPhase.SPEAKING)
            return l
        }

        private suspend fun sendSubFrame(l: Link, packets: List<OpusPacket>, first: Boolean, sub: String, q: String, a: String) {
            val s0 = checkNotNull(l.s0)
            val m0 = checkNotNull(l.m0)
            val frame = packets.fold(ByteArray(0)) { acc, p ->
                acc + le32(p.data.size) + p.data
            }
            if (first) {
                l.mux.send(s0, frame, messageType = MT_STREAM_AUDIO)
                if (l.simplified) {
                    sendNetEvent(l, m0, netEvent(EV_VOICE_ACTION_RESPONSE, varm(sub, q.ifEmpty { "…" }, a.ifEmpty { "…" })))
                }
            } else {
                // Bare header: tagged with type 0, only the first 40 ms would ever play.
                l.mux.send(s0, frame)
            }
        }

        private suspend fun closeSubStream(l: Link, sub: String, q: String, a: String, mono: Long) {
            val s0 = l.s0 ?: return
            val m0 = l.m0 ?: return
            l.mux.send(s0, ByteArray(0), messageType = MT_STREAM_END)
            if (!l.simplified) {
                sendNetEvent(l, m0, netEvent(EV_VOICE_ACTION_RESPONSE, varm(sub, q.ifEmpty { "…" }, a.ifEmpty { "…" })))
            }
            val e389 = ThriftWriter().i64(1, currentTimeMillis()).i64(2, mono).i64(3, 7000).str(4, sub).done()
            for (event in listOf(netEvent(EV_TTS_END_INFO, e389), answerAlive(mono))) {
                l.mux.send(m0, event, messageType = MT_NET_EVENT)
                delay(20)
            }
            pressTime.answered(ANSWERED_HOLD_MS)
        }
    }

    /** [jpeg] as [turn]'s photo, in the diary once it is on disk. */
    private fun keepPhoto(turn: String, jpeg: ByteArray) {
        val file = File(photos, "$turn.jpg")
        if (runCatching { photos.mkdirs(); file.writeBytes(jpeg) }.isSuccess) update(turn) { it.copy(image = file.path) }
    }

    /** [wav] as [turn]'s question audio, in the diary once it is on disk. */
    private fun keepAudio(turn: String, wav: ByteArray) {
        val file = File(audioDir, "$turn.wav")
        if (runCatching { audioDir.mkdirs(); file.writeBytes(wav) }.isSuccess) update(turn) { it.copy(audio = file.path) }
    }

    /** Why a home-network model can't be reached on Android 17 without the local network permission (#184), or "". */
    private fun lanHint(error: Throwable): String {
        if (!lanBlocked()) return ""
        val words = generateSequence(error) { it.cause }.joinToString(" ") { it.message.orEmpty() }
        return if (HOME_ADDRESS.containsMatchIn(words)) ". Visor may not use the local network: allow it in Settings > Meta AI" else ""
    }

    /**
     * The photo for a visual question: inline in the request, or the file the glasses send over
     * airship. If they did not take one, ask with RemoteImageCaptureRequest (73); they answer 74
     * with the image's id and then send the file.
     */
    private suspend fun photo(l: Link, interaction: String, visual: Visual): ByteArray? {
        // Enabled, the flag may keep the glasses from taking the photo; the log reports it as a possible cause, not a
        // proven one.
        val killswitch = l.onFrameKillswitch[interaction]?.toString() ?: "absent"
        say("Photo for the question: imageUuid ${present(visual.imageUuid)}, captureHandle ${present(visual.captureHandle)}, " +
            "inline ${visual.inline?.let { "${it.size} bytes" } ?: "none"}, MMAI_ONFRAME_KILLSWITCH $killswitch")
        glassesPhotos.take(visual.imageUuid)?.let { bytes ->
            modelJpeg(bytes)?.let {
                say("The photo had come already on svc53, ${bytes.size / 1000} KB")
                return it
            }
        }
        visual.inline?.let { bytes ->
            modelJpeg(bytes)?.let {
                say("The photo came inside the request, ${bytes.size / 1000} KB")
                return it
            }
        }
        val asked = currentTimeMillis()
        val waiting = PendingImage(interaction)
        pending = waiting
        try {
            early?.let { offerEarly(it) }
            if (!waiting.image.isCompleted && !visual.glassesCaptured) {
                glassesPhotos.takeUnclaimed()?.let { offerImage(it, "svc53, sent while the question was asked") }
            }
            if (waiting.image.isCompleted) return waiting.image.await()
            if (!visual.glassesCaptured) {
                val m0 = l.m0 ?: return null
                val request = ThriftWriter().bool(1, false).bool(2, true).bool(3, false).str(4, interaction).done()
                val failed = runCatching { l.mux.send(m0, netEvent(EV_REMOTE_IMAGE_CAPTURE_REQUEST, request), messageType = MT_NET_EVENT) }.exceptionOrNull()
                if (failed != null) {
                    say("Could not ask the glasses for a photo: ${failed.message}")
                    return null
                }
                say("Asked the glasses for a photo with ev73 ${request.toHexString()}")
            } else {
                say("The glasses took a photo (${visual.imageUuid.ifEmpty { visual.captureHandle }}); waiting for it")
            }
            var image = withTimeoutOrNull(PHOTO_WAIT_MS) { waiting.image.await() }
            // A photo taken but not sent comes with the glasses' own request for the same question, about 9 s after the
            // phone heard it (#234). That request takes this one's place, so "no photo" is not said before it.
            if (image == null && !visual.glassesCaptured && waiting.count("ev74") > 0 && l.voiced == interaction) {
                say("The glasses took the photo and have not sent it: waiting for it or for their own request")
                image = withTimeoutOrNull(PHOTO_TAKEN_WAIT_MS) {
                    while (!waiting.image.isCompleted && l.voiced == interaction) delay(QUIET_POLL_MS)
                    if (waiting.image.isCompleted) waiting.image.await() else null
                }
            }
            if (image == null && l.voiced != interaction) say("A newer request took over the wait for the photo")
            else if (image == null) {
                // The flag may block the photo, but it is no proof: say so on the line that reports the miss, not only
                // in the code.
                val mayBlock = if (killswitch == "true") {
                    ". MMAI_ONFRAME_KILLSWITCH is true, which may block assistant photos: assistant_on_sn.mmai_onframe_killswitch in Settings > Advanced > Feature flags"
                } else {
                    ""
                }
                say("No photo arrived in ${(currentTimeMillis() - asked) / 1000} s; during the wait svc53 ${waiting.count("svc53")}, " +
                    "airship ${waiting.count("airship")}, ev74 ${waiting.count("ev74")}, ev65 ${waiting.count("ev65")}$mayBlock")
                // Glasses from 2024 answer none, and a photo with every question cost each answer these seconds (#292).
                if (!visual.glassesCaptured && waiting.count("ev74") == 0 && ++l.photosUnanswered == PHOTO_TRIES && store.config.value.alwaysPhoto) {
                    say("The glasses answer no request for a photo: only questions about what the wearer sees ask for one now")
                }
            }
            if (image != null) l.photosUnanswered = 0
            return image
        } finally {
            if (pending === waiting) pending = null
        }
    }

    /** Hand [bytes] to the question waiting for a photo; true once it has one. */
    private fun offerImage(bytes: ByteArray, from: String): Boolean {
        val waiting = pending ?: return false
        if (waiting.image.isCompleted) return true
        val jpeg = modelJpeg(bytes)
        if (jpeg == null) {
            say("A file of ${bytes.size / 1000} KB from $from is not an image I can read: ${hex(bytes)}")
            return false
        }
        if (waiting.image.complete(jpeg)) say("Got the photo from $from, ${bytes.size / 1000} KB")
        return true
    }

    // Used once: a later question must not get it.
    private fun offerEarly(got: EarlyImage) {
        if (offerImage(got.bytes, got.from) && early === got) early = null
    }

    /**
     * Speak [text] as [interaction]'s answer in the voice chosen; with [listen] false the glasses stop listening after
     * it. [asked]: when the question came, for the log. The milliseconds of audio sent, 0 in the glasses' voice.
     */
    private suspend fun deliver(
        l: Link, interaction: String, transcript: String, text: String, listen: Boolean = true, live: Boolean = false,
        heardAudio: Boolean = false, asked: Long? = null,
    ): Long {
        // A typed or handwritten question has no stream id for the phone's voice. The glasses' own voice speaks only their language.
        val written = l.typedOf.containsKey(interaction) || interaction in l.written
        val c = store.config.value
        val partner = interaction in l.partnerTurns
        val voice = voice
        val answerLocale = if (heardAudio && voice != null) voice.languageOf(text, spoken(l)) else spoken(l)
        val sameLanguage = answerLocale.language == l.glassesLocale.language
        val ownVoice = glassesSpeak(l, c) && sameLanguage
        // Without a voice of the phone's, the glasses' own says every answer. In Live AI its ev60 would end the session.
        if (voice == null || (text.isEmpty() && partner) || (!live && !l.sessionTurn && (written || ownVoice))) {
            speakOnGlasses(l, interaction, transcript, text, listen)
            return 0
        }
        // A session turn ends on the VARM; there, and in Live AI, ev60 would end the whole session. A typed one ends on its card.
        val card = if (written && display() && text.isNotEmpty()) answerCard(text) else null
        val spoken = speak(
            l, interaction, transcript, piecesOf(text).asFlow(), Words(text, listen), voice, answerLocale,
            complete = written || (!l.sessionTurn && !live && !partner), card = card, live = live, asked = asked,
        )
        if (spoken.problem.isNotEmpty()) update(l.typedOf[interaction] ?: interaction) { it.copy(problem = spoken.problem) }
        return spoken.ms
    }

    /** The glasses' own voice is picked, and it says the language they are set to. */
    private fun glassesSpeak(l: Link, c: AssistantConfig): Boolean = c.tts == TtsPath.GLASSES && !l.foreign && c.speechLanguage.isEmpty() &&
        l.askedVoice?.let { it.substringBefore('.') in store.sessionVoices.value } != true

    /** An answer's words, as far as they are [whole], and whether the glasses listen on after them. */
    private class Words(@Volatile var text: String, @Volatile var listen: Boolean, @Volatile var whole: Boolean = true)

    /**
     * [interaction]'s answer said while the model still writes it, or null when it has to be whole first: the glasses'
     * own voice says it from its text, and a Display, another assistant's turn and a typed question show it.
     * [recognised] is what the phone made of a question the model was given to hear.
     */
    private fun aloud(
        l: Link, interaction: String, transcript: String, recognised: String, asked: Long, live: Boolean = false, onStart: () -> Unit = {},
    ): Aloud? {
        val c = store.config.value
        val voice = voice ?: return null
        val written = l.typedOf.containsKey(interaction) || interaction in l.written
        val ownVoice = !live && !l.sessionTurn && glassesSpeak(l, c)
        if (!written) openReader(c)
        if (display() || interaction in l.partnerTurns || written || ownVoice) return null
        return Aloud(l, interaction, transcript, recognised, voice, asked, live, onStart)
    }

    private inner class Aloud(
        private val l: Link, private val interaction: String, private val transcript: String, private val recognised: String,
        private val voice: SpeechOut, private val asked: Long, private val live: Boolean, private val onStart: () -> Unit,
    ) {
        private val pieces = Channel<String>(Channel.UNLIMITED)
        private val words = Words("", listen = true, whole = false)
        private var heardAudio = false

        @Volatile
        private var speaking: Deferred<Spoken>? = null

        /** Done once the first piece is on its way to the voice. */
        val begins = Job()
        val begun: Boolean get() = speaking != null

        /** What was given to the voice. */
        val said: String get() = words.text.trim()
        var cutShort = false
            private set

        /** The next [piece] of the answer; false when no more of it is wanted. */
        fun say(piece: String, heardAudio: Boolean): Boolean {
            speaking?.let {
                if (!it.isActive) return false
                words.text += piece
                pieces.trySend(piece)
                return true
            }
            if (link !== l || interaction in l.closed || interaction in l.cut || (!live && l.voiced != interaction)) return false
            l.voiced = interaction
            onStart()
            this.heardAudio = heardAudio
            words.text = piece
            pieces.trySend(piece)
            speaking = scope.async {
                val locale = if (heardAudio) voice.languageOf(piece, spoken(l)) else spoken(l)
                speak(
                    l, interaction, if (heardAudio) transcript else recognised.ifBlank { transcript }, pieces.consumeAsFlow(), words,
                    voice, locale, complete = !l.sessionTurn && !live, card = null, live = live, asked = asked,
                )
            }
            begins.complete()
            return true
        }

        /** The model failed with [error] after the first words: what was said is the answer. */
        fun stopped(error: Exception, did: Deeds): Reply {
            cutShort = true
            this@Assistant.say("The model stopped half way: ${error.why()}")
            return Reply(said, did.remembered, did.actions, heardAudio = heardAudio, conversation = did.movedTo, closes = did.closes)
        }

        /** [text] is the whole answer: waits until it is played, and tells the milliseconds sent. */
        suspend fun end(text: String, listen: Boolean): Long {
            words.text = text
            words.listen = listen
            words.whole = true
            pieces.close()
            val spoken = try {
                speaking!!.await()
            } finally {
                cancel()
            }
            if (spoken.problem.isNotEmpty()) update(interaction) { it.copy(problem = spoken.problem) }
            return spoken.ms
        }

        /** Stops the voice; a stream already open still gets its end. */
        suspend fun cancel() {
            speaking?.let { withContext(NonCancellable) { it.cancelAndJoin() } }
        }
    }

    /** What [ask] gives within [ms], or, once [aloud] has begun to say it, within what an answer may take at most. */
    private suspend fun <T> within(ms: Long, aloud: Aloud?, ask: suspend () -> T): T {
        if (aloud == null) return withTimeout(ms) { ask() }
        return coroutineScope {
            val asking = async { ask() }
            withTimeout(ms) {
                select<Unit> {
                    asking.onJoin {}
                    aloud.begins.onJoin {}
                }
            }
            withTimeout(PHONE_BUDGET_MS) { asking.await() }
        }
    }

    /** What went to the glasses, in milliseconds of audio, and why it was not all of the answer. */
    private class Spoken(val ms: Long, val problem: String = "")

    /**
     * [pieces] of an answer as one stream, which opens once the first is voiced; the next is voiced while one plays,
     * never more than one ahead. Throws when the first cannot be voiced.
     */
    private suspend fun speak(
        l: Link, interaction: String, transcript: String, pieces: Flow<String>, words: Words, voice: SpeechOut, locale: Locale,
        complete: Boolean, card: String?, live: Boolean, asked: Long?,
    ): Spoken = coroutineScope {
        // Holds nothing: the piece after the next is voiced only once the next is taken to be played.
        val voiced = Channel<List<OpusPacket>>()
        val voicing = launch {
            try {
                voicePieces(voice, pieces, locale, voiced)
                voiced.close()
            } catch (e: Exception) {
                voiced.close(e)
                if (e is CancellationException) throw e
            }
        }
        try {
            val first = firstOf(voiced) { l.voiced == interaction && interaction !in l.cut }
            if (first == null) {
                say(if (interaction in l.cut) "The glasses closed this turn before the answer could play; not sending it" else "A new question came before the answer could play; not sending it")
                return@coroutineScope Spoken(0, if (interaction in l.cut) ANSWER_TOO_LATE else "")
            }
            // Live AI's next question cancels this one: once open, its stream still gets its end, and hush stops the voice.
            if (live) currentCoroutineContext().ensureActive()
            val ms = withContext(if (live) NonCancellable else EmptyCoroutineContext) {
                stream(l, interaction, transcript, words, first, voiced, complete, card, asked)
            }
            // A voice that took too long ends in a cancellation too: only this turn's own is none of its fault.
            val lost = voiced.tryReceive().exceptionOrNull()?.takeIf { currentCoroutineContext().isActive }
            if (lost != null) say("The voice failed half way: ${lost.message}")
            Spoken(ms, if (lost == null) "" else ANSWER_CUT_SHORT)
        } finally {
            voicing.cancel()
        }
    }

    /** The first piece voiced; null when the answer no longer [goes] before it comes. */
    private suspend fun firstOf(voiced: ReceiveChannel<List<OpusPacket>>, goes: () -> Boolean): List<OpusPacket>? {
        while (goes()) {
            val next = voiced.tryReceive()
            next.getOrNull()?.let { return it }
            if (next.isClosed) throw next.exceptionOrNull() ?: IllegalStateException("nothing to say")
            delay(VOICED_POLL_MS)
        }
        return null
    }

    // Opened with the question, so its answer does not wait for the socket.
    @Volatile
    private var readerAhead: RealtimeReader? = null

    /** Opens the Realtime reader while the model still thinks, when the cloud voice is one; closed again if nothing is read with it. */
    private fun openReader(c: AssistantConfig) {
        if (c.tts != TtsPath.CLOUD || !isRealtimeSpeech(c)) return
        val reader = RealtimeReader(c)
        if (runCatching { reader.open() }.isFailure) return
        readerAhead?.let { if (it.claim()) it.close() }
        readerAhead = reader
        scope.launch {
            delay(READER_KEPT_MS)
            if (reader.claim()) reader.close()
        }
    }

    /** Each of [pieces] as audio, to [out]: in the cloud voice when chosen, and once that fails in the phone's, never silence. */
    private suspend fun voicePieces(voice: SpeechOut, pieces: Flow<String>, locale: Locale, out: SendChannel<List<OpusPacket>>) = coroutineScope {
        val c = store.config.value
        var cloud = c.tts == TtsPath.CLOUD
        val reader = if (cloud && isRealtimeSpeech(c)) readerAhead?.takeIf { it.config == c && it.claim() } ?: RealtimeReader(c) else null
        // Hands the piece read last to the stream, while the next one is read.
        var handing: Job? = null
        var wait = CLOUD_SPEECH_WAIT_MS
        try {
            pieces.collect { piece ->
                val text = piece.trim()
                var read: Read? = null
                val said = when {
                    !cloud -> Said.NONE
                    reader != null -> {
                        val before = handing
                        val ahead = Read().also { read = it }
                        handing = launch {
                            before?.join()
                            ahead.handTo(out)
                        }
                        realtimeVoice(voice, reader, text, wait, ahead)
                    }
                    else -> {
                        val packets = cloudVoice(voice, c, text, wait)
                        if (packets == null) {
                            Said.NONE
                        } else {
                            out.send(packets)
                            Said.WHOLE
                        }
                    }
                }
                // A piece the cloud voice began is not said again: it stays cut, and the phone has the rest of the answer.
                if (said != Said.WHOLE) cloud = false
                if (said == Said.NONE) {
                    val packets = runCatching { voice.speak(text, locale) }
                    handing?.join()
                    out.send(packets.getOrThrow())
                }
                // No more than one piece ahead of the one that plays.
                read?.playing?.join()
                wait = NEXT_SPEECH_WAIT_MS
            }
            handing?.join()
        } finally {
            reader?.close()
        }
    }

    /** One piece the Realtime reader reads, its audio kept as it comes until the stream is through with the piece before. */
    private class Read {
        private val packets = Channel<List<OpusPacket>>(Channel.UNLIMITED)
        private val taken = CompletableDeferred<Boolean>()
        var empty = true
            private set

        /** Done once the stream plays it, or never will. */
        val playing = Job()

        fun add(batch: List<OpusPacket>) {
            if (batch.isEmpty()) return
            empty = false
            packets.trySend(batch)
        }

        /** No more of it comes. */
        fun end() {
            packets.close()
        }

        /** Takes it back; false when the stream was already given some of it, or waits for it. */
        fun drop(): Boolean = taken.complete(false)

        suspend fun handTo(out: SendChannel<List<OpusPacket>>) {
            if (taken.complete(true)) for (first in packets) {
                // Together with what else came: a batch of one packet would be filled up with silence.
                val batch = first.toMutableList()
                while (true) batch += packets.tryReceive().getOrNull() ?: break
                out.send(batch)
                playing.complete()
            }
            playing.complete()
        }
    }

    /** How much of a piece the cloud voice said. */
    private enum class Said { WHOLE, PART, NONE }

    /** [text] in the cloud voice; null when it failed. */
    private suspend fun cloudVoice(voice: SpeechOut, c: AssistantConfig, text: String, wait: Long): List<OpusPacket>? = try {
        val audio = withTimeoutOrNull(wait) { cloudSpeech(c, text) } ?: throw SpeechError("no answer in ${wait / 1000} s")
        say("Speech: ${text.length} characters from ${c.ttsModel}")
        voice.encode(audio)
    } catch (cancel: CancellationException) {
        throw cancel
    } catch (error: Exception) {
        say("Speech: the service failed (${error.message}); the phone speaks instead")
        null
    }

    /** [text] read by the Realtime model in the cloud voice, each batch of packets into [read] as it comes. */
    private suspend fun realtimeVoice(voice: SpeechOut, reader: RealtimeReader, text: String, wait: Long, read: Read): Said {
        var encoder: OpusEncoder? = null
        try {
            val opus = voice.encoder(REALTIME_PCM_RATE).also { encoder = it }
            reader.read(text, wait) { read.add(opus.encode(it)) }
            read.add(opus.finish())
            return if (read.empty) Said.NONE else Said.WHOLE
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Exception) {
            // What the glasses began to play is left cut; anything else the phone can say whole.
            val said = if (read.drop() || read.empty) Said.NONE else Said.PART
            say("Speech: the service failed (${error.message}); ${if (said == Said.NONE) "the phone speaks instead" else "the piece is left cut"}")
            return said
        } finally {
            read.end()
            encoder?.close()
        }
    }

    /** ev71, ev52 and ev342, with explicit NetEvent types for partner turns and tagged type 0 otherwise. */
    private suspend fun preamble(l: Link, interaction: String, transcript: String, text: String) {
        val m0 = checkNotNull(l.m0)
        val responseType = if (interaction in l.partnerTurns) MT_NET_EVENT else 0
        val e71 = ThriftWriter().str(1, interaction).done()
        val e52 = ThriftWriter().str(1, transcript.ifEmpty { text }).i32(2, 0).str(4, "").bool(7, false).str(8, interaction).done()
        val e342 = ThriftWriter().str(1, interaction).bool(2, false).str(3, REPLY_INTENT).bool(4, false).done()
        for ((type, event, body) in listOf(
            Triple(MT_NET_EVENT, EV_START_OF_USER_SPEECH, e71),
            Triple(responseType, EV_FINAL_TRANSCRIPTION, e52),
            Triple(responseType, EV_ON_PHONE_UNDERSTANDING, e342),
        )) {
            if (event == EV_START_OF_USER_SPEECH && (interaction in l.partnerTurns || interaction in l.opened)) continue
            sendNetEvent(l, m0, netEvent(event, body), type)
            delay(20)
        }
    }

    /**
     * The answer in the glasses' own voice: a VARM that streams nothing, then ev60 with the text, which is what makes
     * them speak it with their own TTS.
     */
    private suspend fun speakOnGlasses(l: Link, interaction: String, transcript: String, text: String, listen: Boolean = true) {
        val m0 = checkNotNull(l.m0)
        val partner = interaction in l.partnerTurns
        check(!partner || (link === l && l.partnerCanAnswer(interaction))) { "The glasses closed this 3p turn before the answer" }
        if (!partner) preamble(l, interaction, transcript, text)
        setPhase(l, AssistantPhase.SPEAKING)
        val voiceId = glassesVoice()
        val card = if (display() && text.isNotEmpty()) answerCard(text) else null
        val answer = netEvent(EV_VOICE_ACTION_RESPONSE, varm(interaction, transcript, text, onGlasses = true, voiceId = voiceId, card = card != null))
        val complete = voiceComplete(interaction, text, listen, card)
        // Without simplified forwarding the VARM is acted on as it lands, so the text must be there before it.
        val events = when {
            partner -> listOf(answer)
            l.simplified -> listOf(answer, complete)
            else -> listOf(complete, answer)
        }
        val sounding = connection.state.value.device?.audioActive == true
        for (event in events) {
            sendNetEvent(l, m0, event)
            delay(20)
        }
        l.mux.send(m0, answerAlive(monoNanos() / 1_000_000), messageType = MT_NET_EVENT)
        if (sounding && !partner && !l.simplified && text.isNotEmpty()) scope.launch { heardSaid(l) }
        pressTime.answered(ANSWERED_HOLD_MS)
        say(if (text.isEmpty()) "Ended the turn without a word" else "Answered in the glasses' voice${voiceId?.let { " ($it)" }.orEmpty()}, ${text.length} characters")
    }

    /**
     * Glasses from 2024 say answers in Italian, but end one in English without a word: their sound goes off 50 ms after
     * it came (#292). After two such in a row the phone speaks that language.
     */
    private suspend fun heardSaid(l: Link) {
        val ended = withTimeoutOrNull(UNSPOKEN_MS) { connection.state.first { it.device?.audioActive == false } } != null
        if (!ended) {
            l.unspoken = 0
            return
        }
        val language = l.askedVoice?.substringBefore('.') ?: return
        if (++l.unspoken < UNSPOKEN_TRIES) return
        store.markSessionVoice(language)
        say("The glasses ended $UNSPOKEN_TRIES answers without saying them: the phone speaks in $language from now on")
    }

    /**
     * Stream phone speech, [first] and then what [voiced] gives; partner turns with simplified forwarding send the VARM
     * before audio. The milliseconds sent.
     */
    private suspend fun stream(
        l: Link, interaction: String, transcript: String, words: Words, first: List<OpusPacket>, voiced: ReceiveChannel<List<OpusPacket>>,
        complete: Boolean, card: String?, asked: Long?,
    ): Long = l.playing.withLock {
        val mux = l.mux
        val m0 = checkNotNull(l.m0)
        check(interaction !in l.partnerTurns || (link === l && l.partnerCanAnswer(interaction))) { "The glasses closed this 3p turn before playback" }
        if (interaction !in l.partnerTurns) preamble(l, interaction, transcript, words.text)
        // Sent with the first audio, it has the words there are by then.
        fun answer() = netEvent(EV_VOICE_ACTION_RESPONSE, varm(interaction, transcript, words.text, card = card != null))
        val answerBeforeAudio = l.simplified && interaction in l.partnerTurns
        if (answerBeforeAudio) sendNetEvent(l, m0, answer())
        val mono = monoNanos() / 1_000_000
        val ms = play(l, interaction, first, voiced, mono, goes = {
            check(interaction !in l.partnerTurns || (link === l && l.partnerCanAnswer(interaction))) { "The glasses closed this 3p turn during playback" }
            l.voiced == interaction && interaction !in l.cut
        }) {
            if (l.simplified && !answerBeforeAudio) sendNetEvent(l, m0, answer())
            if (asked != null) say("First sound ${currentTimeMillis() - asked} ms after the question${if (words.whole) "" else ", the model still writing"}")
        }
        val text = words.text
        if (l.voiced != interaction || interaction in l.cut) {
            say((if (l.voiced != interaction) "A new question stopped this answer" else "The glasses closed this turn; the answer stopped with it") + ", ${text.length} characters")
            return@withLock ms
        }
        if (!l.simplified) sendNetEvent(l, m0, answer())
        // Without it the glasses stay in their answering state with the mic on, and never offer a follow-up.
        if (complete) sendNetEvent(l, m0, voiceComplete(interaction, text, words.listen, card, streamed = true))

        for (event in listOf(ttsEnd(interaction, mono), answerAlive(mono))) {
            mux.send(m0, event, messageType = MT_NET_EVENT)
            delay(20)
        }
        pressTime.answered(ANSWERED_HOLD_MS)
        say("Answered: ${text.length} characters")
        ms
    }

    /**
     * ev388, then [first] and what [rest] gives on s0 as the voice of [id], in real time for as long as it [goes];
     * [started] once the first piece is out. While the rest is late the stream goes on with silence, so the glasses never
     * run dry and nothing is caught up after. The milliseconds sent.
     */
    private suspend fun play(
        l: Link, id: String, first: List<OpusPacket>, rest: ReceiveChannel<List<OpusPacket>>?, mono: Long, goes: () -> Boolean,
        started: suspend () -> Unit = {},
    ): Long {
        val m0 = checkNotNull(l.m0)
        val s0 = checkNotNull(l.s0)
        val e388 = ThriftWriter().i64(1, currentTimeMillis()).i64(2, mono).str(3, id).done()
        l.mux.send(m0, netEvent(EV_TTS_START_INFO, e388), messageType = MT_NET_EVENT)
        delay(20)

        // Field 1 is the stream the glasses allocated. Without it they drop the stream silently.
        val streamInteraction = if (id in l.partnerTurns) l.sessionOf.getValue(id) else id
        val streamId = l.streamIds[id] ?: l.streamIds[streamInteraction] ?: l.latestStream
        val header = (if (streamId.isNotEmpty()) Wire.fieldString(1, streamId) else ByteArray(0)) +
            Wire.fieldString(2, id) + Wire.fieldVarint(4, 1) + Wire.fieldVarint(7, 1) + Wire.fieldVarint(19, 1)
        if (streamId.isEmpty()) say("No stream id from the glasses for this audio; it may not play")
        l.mux.send(s0, header, messageType = MT_STREAM_HEADER)

        var start = monoNanos()
        var dueUs = 0L
        var opened = false
        val queue = ArrayDeque(first)
        var more = rest != null
        try {
            if (goes()) setPhase(l, AssistantPhase.SPEAKING)
            while (goes()) {
                if (more && queue.size < 2) {
                    val next = rest!!.tryReceive()
                    next.getOrNull()?.let(queue::addAll)
                    more = !next.isClosed
                }
                val chunk = MutableList(minOf(2, queue.size)) { queue.removeFirst() }
                if (chunk.size < 2 && more) {
                    // Making the silence takes a moment the first time, which is no time to catch up on.
                    val asked = monoNanos()
                    chunk += quiet().take(2 - chunk.size)
                    start += monoNanos() - asked
                }
                if (chunk.isEmpty()) {
                    if (!more) break
                    // No silence to send: the clock waits with the stream.
                    delay(MESSAGE_MS)
                    start += MESSAGE_MS * 1_000_000
                    continue
                }
                val frame = chunk.fold(ByteArray(0)) { acc, p ->
                    acc + le32(p.data.size) + p.data
                }
                if (!opened) {
                    opened = true
                    l.mux.send(s0, frame, messageType = MT_STREAM_AUDIO)
                    started()
                } else {
                    // A bare header: tagged with type 0, only the first 40 ms would ever play.
                    l.mux.send(s0, frame)
                }
                dueUs += chunk.sumOf { it.durationUs }
                val wait = dueUs / 1000 - (monoNanos() - start) / 1_000_000
                if (wait > 0) delay(wait)
            }
        } catch (e: Throwable) {
            // Left without its end, the stream would hold the next one.
            withContext(NonCancellable) { runCatching { l.mux.send(s0, ByteArray(0), messageType = MT_STREAM_END) } }
            throw e
        }
        l.mux.send(s0, ByteArray(0), messageType = MT_STREAM_END)
        return dueUs / 1000
    }

    @Volatile
    private var silence: List<OpusPacket> = emptyList()

    /** One message of silence, from the encoder every answer comes from; empty when it gives none. */
    private suspend fun quiet(): List<OpusPacket> = silence.ifEmpty {
        try {
            val packets = voice?.encode(SpeechPcm(ShortArray(SILENCE_SAMPLES), 48_000)).orEmpty()
            // From the middle, past the encoder's start.
            packets.drop(packets.size / 2).take(2).also { silence = it }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
    }

    /** ev389 TtsEndInfo, for audio that began at [mono]. */
    private fun ttsEnd(id: String, mono: Long) =
        netEvent(EV_TTS_END_INFO, ThriftWriter().i64(1, currentTimeMillis()).i64(2, mono).i64(3, 7000).str(4, id).done())

    /**
     * ev15 TtsRequest {1 text, 2 id, 4 their voice, 8 source}: a line the glasses leave to the server's voice, such as a
     * notification with Muse on. Left without one for about 20 s they say it themselves, so a line that cannot go soon is theirs.
     */
    private suspend fun speakLine(l: Link, body: ByteArray) {
        val f = runCatching { Thrift.loads(body) }.getOrNull() ?: return say("An unreadable TtsRequest, ${body.size} bytes")
        val pieces = linePieces(f[1].asText())
        val text = pieces.joinToString(" ") { it.first }
        val id = f[2].asText()
        // The log never holds the words: they are someone's message.
        val line = "a line of ${text.length} characters (${f[8].asText().take(40).ifEmpty { "no source" }})"
        if (text.isEmpty() || id.isEmpty() || l.s0 == null) return say("The glasses asked for $line; left to them")
        if (id in l.claimed) return say("The glasses asked for $line in a turn Visor answers; left to them")
        if (!l.lines.add(id)) return say("The glasses asked again for $line")
        val voice = voice ?: return say("The phone has no voice for $line; left to the glasses")
        val voiced = l.voiced
        val busy = { liveAi.active || (l.voiced != id && _phase.value.let { it == AssistantPhase.THINKING || it == AssistantPhase.SPEAKING }) }
        if (busy()) return say("The glasses asked for $line during a turn; left to them")
        val asked = monoNanos()
        // In the language of the glasses' voice, as in "en_GB.1", whatever the wearer speaks; a message in its own.
        val theirs = localeOf(f[4].asText().removePrefix("3p_").substringBefore('.').replace('_', '-')).takeIf { it.language.isNotEmpty() } ?: l.glassesLocale
        // The phone's own voice: a notification goes to no speech service.
        val packets = try {
            withTimeoutOrNull(LINE_VOICE_MS) {
                val said = mutableListOf<Pair<String, Locale>>()
                for ((words, quoted) in pieces) {
                    val language = if (quoted) voice.languageOf(words, theirs) else theirs
                    val last = said.lastOrNull()
                    if (last?.second?.language == language.language) said[said.lastIndex] = "${last.first} $words" to last.second else said += words to language
                }
                said.flatMap { (words, language) ->
                    try {
                        voice.speak(words, language)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // The phone may have no voice for the message's language.
                        if (language === theirs) throw e else voice.speak(words, theirs)
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return say("Could not voice $line, left to the glasses: ${e.message}")
        }
        if (packets == null) return say("No voice for $line in ${LINE_VOICE_MS / 1000} s; left to the glasses")
        val goes = { link === l && l.voiced == voiced && id !in l.closed && id !in l.claimed }
        if (!goes() || busy() || !l.playing.tryLock()) return say("A turn came, or the glasses ended theirs, before $line; left to them")
        try {
            val began = (monoNanos() - asked) / 1_000_000
            val mono = monoNanos() / 1_000_000
            val ms = play(l, id, packets, null, mono, goes)
            l.mux.send(checkNotNull(l.m0), ttsEnd(id, mono), messageType = MT_NET_EVENT)
            say("Voiced $line for the glasses: $ms ms of ${packets.sumOf { it.durationUs } / 1000}, begun $began ms after they asked")
        } finally {
            l.playing.unlock()
            // A turn that came meanwhile has a phase of its own.
            if (l.voiced == voiced) setPhase(l, AssistantPhase.LISTENING)
        }
    }

    /**
     * ev60. An answer that asks something has the glasses listen for the reply, without the wake word; any other answer
     * offers a follow-up, as the VARM's own shouldSmartFollowUp does, unless the wearer turned those off.
     */
    private fun voiceComplete(interaction: String, text: String, listen: Boolean, card: String?, streamed: Boolean = false) = netEvent(
        EV_MWA_VOICE_INTERACTION_COMPLETE,
        interactionComplete(
            interaction, text, expectsAnswer = listen && ASKS.containsMatchIn(text), followUp = listen && text.isNotEmpty() && followUps(),
            card = card, streamed = streamed,
        ),
    )

    /** ev392 VoiceActionResponseMessage: the answer has gone. */
    private fun answerAlive(mono: Long) =
        netEvent(EV_KEEP_AIR_SESSION_ALIVE, ThriftWriter().str(1, "VoiceActionResponseMessage").i32(2, (mono and 0xFFFF).toInt()).i32(3, 1).done())

    /** 5005: `<streamId>_<interactionId>_<pcmBytes>_<ms>`, the PCM bytes the glasses played. */
    private fun streamStatus(text: String) {
        val parts = text.split("_")
        if (parts.size < 4) return say("Stream status $text")
        val ms = parts.last().toLongOrNull() ?: return
        val pcm = parts[parts.size - 2].toLongOrNull() ?: return
        val interaction = parts.subList(1, parts.size - 2).joinToString("_")
        // For a line, this says whether the glasses took the phone's voice for it.
        if (link?.let { interaction in it.lines && interaction !in it.claimed } == true) return say("The glasses played ${pcm / PCM_BYTES_PER_MS} ms of $ms ms of the line")
        update(link?.typedOf?.get(interaction) ?: interaction) { it.copy(playedMs = pcm / PCM_BYTES_PER_MS) }
        if (pcm < (ms - PLAYED_SLACK_MS) * PCM_BYTES_PER_MS) say("The glasses played only ${pcm / PCM_BYTES_PER_MS} ms of $ms ms")
    }

    /** What is said in place of an answer that failed with [error]: first what the tools [did], which did not fail with it. */
    private fun fallback(locale: Locale, error: Exception? = null, did: Deeds? = null): String {
        val language = locale.toLanguageTag().substringBefore('-')
        did?.let { outcome(language, error, it) }?.let { return it }
        if (error is NotAllowed) return (NOT_ALLOWED[language] ?: NOT_ALLOWED.getValue("en")).replace("%s", error.service.name)
        if (error is MetaLoginEnded) return LOGIN_ENDED[language] ?: LOGIN_ENDED.getValue("en")
        val (none, sorry) = FALLBACKS[language] ?: FALLBACKS.getValue("en")
        return if (!store.config.value.hasModel) none else excuse(language, error) ?: sorry
    }

    /** Visor is being turned off: what tools still do for earlier questions is stopped. */
    fun stopErrands() = brain.errands.stopAll()

    /** Ask the model from the phone, without the glasses or the diary. */
    suspend fun ask(question: String): String = brain.answer(question, locale).text

    /**
     * A question typed or dictated in the app, answered there as text. It continues [conversation] if given, else
     * the open one. The id of its turn.
     */
    fun askFromPhone(question: String, conversation: String? = null): String {
        val id = Uuid.random().toString()
        record(TurnRecord(id, currentTimeMillis(), question.trim(), source = TurnSource.PHONE, conversation = conversation.orEmpty()))
        scope.launch { answerHere(id) }
        return id
    }

    /** A question typed in the app, asked on a Display through its svc28 text query; null when it cannot be. Its turn's id. */
    fun askOnDisplay(question: String, conversation: String? = null): String? {
        val text = question.trim()
        val l = link
        if (plain(text).isEmpty() || !display() || l == null || l.m0 == null || l.s0 == null || typed != null) return null
        val id = Uuid.random().toString()
        record(TurnRecord(id, currentTimeMillis(), text, source = TurnSource.PHONE, conversation = conversation.orEmpty()))
        val t = Typed(id, text)
        typed = t
        connection.submit { if (!t.asked.isCompleted) it.sendOnService(SVC_STATUS, SnApp.MT_SNINTENT, textQueryIntent(text)) }
        say("Asked the Display a question of ${text.length} characters")
        scope.launch {
            val started = withTimeoutOrNull(TYPED_WAIT_MS) { t.started.await() } != null
            if (started) withTimeoutOrNull(TYPED_WAIT_MS) { t.asked.await() }
            // Taken by the glasses' words meanwhile, or now by the app.
            if (!t.asked.complete(Unit)) return@launch
            link?.typedOf?.let { typed -> typed.filterValues { it == id }.keys.forEach { typed.remove(it) } }
            if (typed === t) typed = null
            say(if (started) "The Display started the typed question but did not ask it; answering in the app" else "The Display did not take the typed question; answering in the app")
            answerHere(id)
        }
        return id
    }

    private fun liveAiNote(): String = (if (liveAi.voiceOnly) LIVE_AI_NO_CAMERA else LIVE_AI_NOTE) + if (liveAiDetailed()) LIVE_AI_DETAILED else LIVE_AI_BRIEF

    /** [id]'s question again, with the model and settings as they are now; the new answer replaces the old one. */
    fun askAgain(id: String) {
        val turn = diary.turn(id) ?: return
        if (turn.from.isNotEmpty()) return
        if (turn.note != null) return voiceNotes.again(id)
        diary.update(id) { it.copy(answer = "", problem = "", remembered = emptyList(), actions = emptyList(), offline = false, modelMs = 0) }
        scope.launch { answerHere(id) }
    }

    /** The conversation a question asked now from the app would continue, or null when it would start a new one. */
    fun openConversation(): String? = diary.openConversation(currentTimeMillis(), windowMs())

    private suspend fun answerHere(id: String) {
        val turn = diary.turn(id) ?: return
        val started = currentTimeMillis()
        val image = turn.image.takeIf { it.isNotEmpty() }?.let { runCatching { File(it).readBytes() }.getOrNull() }
        val audio = turn.audio.takeIf { it.isNotEmpty() }?.let { runCatching { File(it).readBytes() }.getOrNull() }
        val phone = turn.source == TurnSource.PHONE
        val did = Deeds()
        try {
            val reply = withTimeout(PHONE_BUDGET_MS) {
                brain.answer(
                    turn.question, if (phone) phoneLocale() else locale, pastOf(id, image == null), image,
                    if (turn.source == TurnSource.LIVE_AI) liveAiNote() else "", if (phone) Audience.PHONE else Audience.GLASSES,
                    audio = audio, did = did, budgetMs = PHONE_BUDGET_MS,
                )
            }
            diary.update(id) { it.copy(answer = reply.text, problem = "", remembered = reply.remembered, actions = reply.actions, offline = reply.offline, modelMs = currentTimeMillis() - started) }
        } catch (error: Exception) {
            val why = if (error is TimeoutCancellationException) "no answer in ${PHONE_BUDGET_MS / 1000} s" else error.why() + lanHint(error)
            say("The model did not answer in the app: $why")
            val done = error is NothingSaid && (did.worked || did.running)
            diary.update(id) {
                it.copy(
                    answer = if (done) fallback(if (phone) phoneLocale() else locale, error, did) else "", problem = if (done) "" else why,
                    remembered = did.remembered, actions = did.actions, modelMs = currentTimeMillis() - started,
                )
            }
        }
    }

    /** [date]'s lines, written again if the day has exchanges they do not cover yet and its last conversation has closed. */
    fun writeLines(date: LocalDate) {
        val turns = diary.turns.value.filter { it.date == date && it.note == null && it.answer.isNotBlank() && (it.problem.isEmpty() || it.problem == ANSWER_TOO_LATE || it.problem == ANSWER_CUT_SHORT) }
        if (turns.isEmpty()) return
        val lastAt = turns.maxOf { it.at }
        val written = diary.lines.value[date]
        if (written != null && written.writtenAt > lastAt) return
        if (currentTimeMillis() - lastAt < windowMs() || linesFailed[date] == lastAt || !store.config.value.hasModel ||
            !store.allows(store.config.value.service)
        ) return
        if (!writing.add(date)) return
        scope.launch {
            try {
                val text = turns.joinToString("\n\n") { t ->
                    val how = when (t.source) {
                        TurnSource.PHONE -> " (written in the app)"
                        TurnSource.LIVE_AI -> " (during Live AI, showing the camera)"
                        TurnSource.GLASSES -> if (t.image.isNotEmpty()) " (with a photo of what they were looking at)" else ""
                    }
                    if (t.from.isNotEmpty()) "${t.from} wrote by itself: ${t.answer}" else "Q$how: ${t.question.ifBlank { "(spoken audio)" }}\nA: ${t.answer}"
                }
                diary.setLines(date, brain.dayLines(text, phoneLocale()))
                linesFailed.remove(date)
            } catch (error: Exception) {
                linesFailed[date] = lastAt
                say("The day's lines for $date were not written: ${error.message}")
            } finally {
                writing.remove(date)
            }
        }
    }

    private fun windowMs(): Long = store.config.value.memoryMinutes * 60_000L

    /** The app's language: what the phone's own words are in. */
    private fun phoneLocale(): Locale = appLocale()

    /** What the model has heard of [id]'s conversation before it, with its last photo when [withPhoto]. */
    private fun pastOf(id: String, withPhoto: Boolean): List<Exchange> {
        val conversation = diary.turn(id)?.conversation ?: return emptyList()
        val past = diary.past(conversation, before = id)
        val seen = if (withPhoto && store.config.value.vision) past.lastOrNull { it.image.isNotEmpty() } else null
        val photo = seen?.takeIf { (it.problem.isEmpty() || it.problem == ANSWER_CUT_SHORT) && currentTimeMillis() - it.at < PHOTO_KEPT_MS }?.let { photoOf(it) }
        return past.map {
            val heard = it.problem.isEmpty() || it.problem == ON_GLASSES || it.problem == ANSWER_CUT_SHORT
            // A silent camera turn keeps the actions' names as its diary answer; the model gets only Visor's note of them.
            Exchange(if (it.from.isEmpty()) it.question else "(No question: ${it.from}, an agent of the wearer's, wrote this by itself.)", if (it.onlyActed || !heard) "" else it.answer, it.actions, heard, if (it === seen) photo else null)
        }
    }

    private fun photoOf(turn: TurnRecord): ByteArray? =
        runCatching { File(turn.image).readBytes() }.getOrNull()?.takeIf { it.size in 1..MAX_PAST_PHOTO }

    /** Into the diary, in the open conversation unless it names its own. */
    private fun record(turn: TurnRecord) {
        if (turn.conversation.isNotEmpty()) return diary.record(turn)
        // A follow-up continues the open conversation; a new "Hey Meta" only if it comes right after the last turn.
        val window = if (link?.fresh?.contains(turn.interactionId) == true) minOf(windowMs(), FRESH_WINDOW_MS) else windowMs()
        diary.record(turn.copy(conversation = diary.conversationAt(turn.at, window)))
    }

    private fun update(interaction: String, change: (TurnRecord) -> TurnRecord) = diary.update(interaction, change)

    private companion object {
        // What the glasses say when there is no model, and when the model fails, in each language the wearer can speak.
        // A press while the person has not allowed the service: nothing went to it.
        val LOGIN_ENDED = mapOf(
            "en" to "Open Visor and log in to Meta again.",
            "it" to "Apri Visor e accedi di nuovo a Meta.",
            "es" to "Abre Visor y vuelve a iniciar sesión en Meta.",
            "fr" to "Ouvrez Visor et reconnectez-vous à Meta.",
            "de" to "Öffne Visor und melde dich erneut bei Meta an.",
            "pt" to "Abra o Visor e entre no Meta novamente.",
            "nl" to "Open Visor en log opnieuw in bij Meta.",
            "tr" to "Visor'ı açın ve Meta'da yeniden oturum açın.",
            "hi" to "Visor खोलें और Meta में फिर से लॉग इन करें।",
            "ja" to "Visorを開いて、Metaにもう一度ログインしてください。",
            "ko" to "Visor를 열고 Meta에 다시 로그인하세요.",
            "zh" to "请打开 Visor 并重新登录 Meta。",
            "vi" to "Hãy mở Visor và đăng nhập lại Meta.",
            "ru" to "Откройте Visor и войдите в Meta снова.",
        )
        val NOT_ALLOWED = mapOf(
            "en" to "Open Visor and allow %s to answer.",
            "it" to "Apri Visor e consenti a %s di rispondere.",
            "es" to "Abre Visor y permite que %s responda.",
            "fr" to "Ouvrez Visor et autorisez %s à répondre.",
            "de" to "Öffne Visor und erlaube %s zu antworten.",
            "pt" to "Abra o Visor e permita que %s responda.",
            "nl" to "Open Visor en sta %s toe om te antwoorden.",
            "tr" to "Visor'ı açın ve yanıt için şuna izin verin: %s.",
            "hi" to "Visor खोलें और %s को जवाब देने की अनुमति दें।",
            "ja" to "Visorを開いて、%sに回答を許可してください。",
            "ko" to "Visor를 열고 %s의 답변을 허용하세요.",
            "zh" to "请打开 Visor 并允许 %s 回答。",
            "vi" to "Hãy mở Visor và cho phép %s trả lời.",
            "ru" to "Откройте Visor и разрешите %s отвечать.",
        )
        val FALLBACKS = mapOf(
            "en" to ("Visor is connected, but no AI model is set up yet. Add an API key in the app." to "Sorry, I couldn't get an answer."),
            "it" to ("Visor è collegato, ma non c'è ancora un modello. Aggiungi una chiave API nell'app." to "Scusa, non sono riuscito a ottenere una risposta."),
            "es" to ("Visor está conectado, pero aún no hay ningún modelo configurado. Añade una clave de API en la app." to "Lo siento, no he podido obtener una respuesta."),
            "fr" to ("Visor est connecté, mais aucun modèle n'est encore configuré. Ajoutez une clé API dans l'application." to "Désolé, je n'ai pas pu obtenir de réponse."),
            "de" to ("Visor ist verbunden, aber es ist noch kein Modell eingerichtet. Füge in der App einen API-Schlüssel hinzu." to "Entschuldigung, ich konnte keine Antwort bekommen."),
            "pt" to ("O Visor está conectado, mas ainda não há um modelo configurado. Adicione uma chave de API no app." to "Desculpe, não consegui obter uma resposta."),
            "nl" to ("Visor is verbonden, maar er is nog geen model ingesteld. Voeg een API-sleutel toe in de app." to "Sorry, ik kon geen antwoord krijgen."),
            "tr" to ("Visor bağlı, ancak henüz bir model ayarlanmadı. Uygulamada bir API anahtarı ekleyin." to "Üzgünüm, bir yanıt alamadım."),
            "hi" to ("Visor कनेक्ट है, लेकिन अभी कोई मॉडल सेट नहीं है। ऐप में एक API कुंजी जोड़ें।" to "माफ़ कीजिए, मुझे जवाब नहीं मिल सका।"),
            "ja" to ("Visorは接続されていますが、まだモデルが設定されていません。アプリでAPIキーを追加してください。" to "すみません、回答を取得できませんでした。"),
            "ko" to ("Visor가 연결되었지만 아직 모델이 설정되지 않았습니다. 앱에서 API 키를 추가하세요." to "죄송합니다. 답변을 받지 못했습니다."),
            "zh" to ("Visor 已连接，但还没有设置模型。请在应用中添加 API 密钥。" to "抱歉，我没能获得回答。"),
            "vi" to ("Visor đã kết nối, nhưng chưa có model AI. Hãy thêm API key trong ứng dụng." to "Xin lỗi, tôi không lấy được câu trả lời."),
            "ru" to ("Visor подключён, но модель ИИ ещё не настроена. Добавьте ключ API в приложении." to "Извините, не удалось получить ответ."),
            "uk" to ("Visor підключено, але модель ШІ ще не налаштовано. Додайте ключ API в застосунку." to "Вибачте, не вдалося отримати відповідь."),
            "pl" to ("Visor jest połączony, ale nie ma jeszcze skonfigurowanego modelu AI. Dodaj klucz API w aplikacji." to "Przepraszam, nie udało mi się uzyskać odpowiedzi."),
            "cs" to ("Visor je připojený, ale zatím není nastavený žádný model AI. Přidejte klíč API v aplikaci." to "Promiňte, nepodařilo se mi získat odpověď."),
            "ro" to ("Visor este conectat, dar încă nu este configurat niciun model AI. Adaugă o cheie API în aplicație." to "Îmi pare rău, nu am putut obține un răspuns."),
            "hu" to ("A Visor csatlakoztatva van, de még nincs beállítva AI-modell. Adj hozzá egy API-kulcsot az alkalmazásban." to "Sajnálom, nem sikerült választ kapnom."),
            "el" to ("Το Visor είναι συνδεδεμένο, αλλά δεν έχει ρυθμιστεί ακόμα μοντέλο AI. Προσθέστε ένα κλειδί API στην εφαρμογή." to "Συγγνώμη, δεν μπόρεσα να λάβω απάντηση."),
            "sv" to ("Visor är anslutet, men ingen AI-modell är inställd ännu. Lägg till en API-nyckel i appen." to "Tyvärr, jag kunde inte få något svar."),
            "da" to ("Visor er forbundet, men der er endnu ikke sat nogen AI-model op. Tilføj en API-nøgle i appen." to "Beklager, jeg kunne ikke få et svar."),
            "nb" to ("Visor er tilkoblet, men ingen AI-modell er satt opp ennå. Legg til en API-nøkkel i appen." to "Beklager, jeg fikk ikke noe svar."),
            "fi" to ("Visor on yhdistetty, mutta tekoälymallia ei ole vielä määritetty. Lisää API-avain sovelluksessa." to "Valitettavasti en saanut vastausta."),
            "he" to ("Visor מחובר, אבל עדיין לא הוגדר מודל AI. יש להוסיף מפתח API באפליקציה." to "סליחה, לא הצלחתי לקבל תשובה."),
            "ar" to ("Visor متصل، لكن لم يتم إعداد نموذج ذكاء اصطناعي بعد. أضف مفتاح API في التطبيق." to "عذرًا، لم أتمكن من الحصول على إجابة."),
            "id" to ("Visor sudah terhubung, tetapi belum ada model AI yang disiapkan. Tambahkan kunci API di aplikasi." to "Maaf, saya tidak bisa mendapatkan jawaban."),
            "th" to ("Visor เชื่อมต่อแล้ว แต่ยังไม่ได้ตั้งค่าโมเดล AI โปรดเพิ่มคีย์ API ในแอป" to "ขออภัย ไม่สามารถรับคำตอบได้"),
        )
        val LIVE_MODEL_LOST = mapOf(
            "en" to "The live connection was lost. Ask me again, or restart Live AI.",
            "it" to "Ho perso la connessione. Ripeti la domanda o riavvia Live AI.",
            "es" to "Se ha perdido la conexión. Repite la pregunta o reinicia Live AI.",
            "fr" to "La connexion a été perdue. Reposez votre question ou relancez Live AI.",
            "de" to "Die Verbindung ist abgebrochen. Frag noch einmal oder starte Live AI neu.",
            "pt" to "A conexão caiu. Repita a pergunta ou reinicie o Live AI.",
            "nl" to "De verbinding is weggevallen. Vraag het opnieuw of herstart Live AI.",
            "tr" to "Bağlantı koptu. Sorunuzu tekrarlayın veya Live AI'ı yeniden başlatın.",
            "hi" to "कनेक्शन टूट गया। फिर से पूछिए या Live AI दोबारा शुरू कीजिए।",
            "ja" to "接続が切れました。もう一度質問するか、Live AIを再起動してください。",
            "ko" to "연결이 끊어졌습니다. 다시 질문하거나 Live AI를 다시 시작하세요.",
            "zh" to "连接已断开。请再问一次，或重新启动 Live AI。",
            "vi" to "Đã mất kết nối. Hãy hỏi lại hoặc khởi động lại Live AI.",
            "ru" to "Соединение потеряно. Спросите ещё раз или перезапустите Live AI.",
            "uk" to "З'єднання втрачено. Запитайте ще раз або перезапустіть Live AI.",
            "pl" to "Połączenie zostało utracone. Zapytaj ponownie albo uruchom Live AI od nowa.",
            "cs" to "Spojení se přerušilo. Zeptejte se znovu nebo spusťte Live AI znovu.",
            "ro" to "Conexiunea s-a întrerupt. Întreabă din nou sau repornește Live AI.",
            "hu" to "Megszakadt a kapcsolat. Kérdezz újra, vagy indítsd újra a Live AI-t.",
            "el" to "Η σύνδεση χάθηκε. Ρωτήστε ξανά ή ξεκινήστε πάλι το Live AI.",
            "sv" to "Anslutningen bröts. Fråga igen eller starta om Live AI.",
            "da" to "Forbindelsen blev afbrudt. Spørg igen, eller genstart Live AI.",
            "nb" to "Forbindelsen ble brutt. Spør igjen, eller start Live AI på nytt.",
            "fi" to "Yhteys katkesi. Kysy uudelleen tai käynnistä Live AI uudelleen.",
            "he" to "החיבור התנתק. אפשר לשאול שוב או להפעיל מחדש את Live AI.",
            "ar" to "انقطع الاتصال. اسأل مرة أخرى أو أعد تشغيل Live AI.",
            "id" to "Koneksi terputus. Tanyakan lagi atau mulai ulang Live AI.",
            "th" to "การเชื่อมต่อหลุด ลองถามอีกครั้งหรือเริ่ม Live AI ใหม่",
        )
        val LIVE_AI_DEAF = mapOf(
            "en" to "I can no longer hear you. Please start Live AI again.",
            "it" to "Non riesco più a sentirti. Riavvia Live AI.",
            "es" to "Ya no puedo oírte. Vuelve a iniciar Live AI.",
            "fr" to "Je ne vous entends plus. Relancez Live AI.",
            "de" to "Ich kann dich nicht mehr hören. Starte Live AI bitte neu.",
            "pt" to "Não consigo mais ouvir você. Inicie o Live AI de novo.",
            "nl" to "Ik kan je niet meer horen. Start Live AI opnieuw.",
            "tr" to "Artık sizi duyamıyorum. Live AI'ı yeniden başlatın.",
            "hi" to "मैं अब आपको सुन नहीं पा रहा हूँ। Live AI फिर से शुरू कीजिए।",
            "ja" to "音声が聞き取れなくなりました。Live AIをもう一度起動してください。",
            "ko" to "더 이상 말씀이 들리지 않습니다. Live AI를 다시 시작하세요.",
            "zh" to "我听不到你说话了。请重新启动 Live AI。",
            "vi" to "Tôi không còn nghe thấy bạn nữa. Hãy khởi động lại Live AI.",
            "ru" to "Я вас больше не слышу. Запустите Live AI ещё раз.",
            "uk" to "Я вас більше не чую. Запустіть Live AI ще раз.",
            "pl" to "Już cię nie słyszę. Uruchom Live AI jeszcze raz.",
            "cs" to "Už vás neslyším. Spusťte Live AI znovu.",
            "ro" to "Nu te mai aud. Pornește din nou Live AI.",
            "hu" to "Már nem hallak. Indítsd újra a Live AI-t.",
            "el" to "Δεν σας ακούω πια. Ξεκινήστε πάλι το Live AI.",
            "sv" to "Jag hör dig inte längre. Starta Live AI igen.",
            "da" to "Jeg kan ikke høre dig længere. Start Live AI igen.",
            "nb" to "Jeg hører deg ikke lenger. Start Live AI på nytt.",
            "fi" to "En kuule sinua enää. Käynnistä Live AI uudelleen.",
            "he" to "אני כבר לא שומע אותך. יש להפעיל שוב את Live AI.",
            "ar" to "لم أعد أسمعك. أعد تشغيل Live AI.",
            "id" to "Saya tidak bisa mendengar Anda lagi. Mulai ulang Live AI.",
            "th" to "ไม่ได้ยินเสียงคุณแล้ว โปรดเริ่ม Live AI อีกครั้ง",
        )
        // Live AI's name as [plain] leaves it, and what ends it besides the stop words.
        const val LIVE_AI_SAID = "liveai"
        val LIVE_AI_ENDS = listOf("end", "end the", "stop the", "close", "exit", "quit", "finish", "turn off")
        const val LIVE_AI_END_WAIT_MS = 4_000L
        const val FACTORY_PROCESSING_S = 20L
        const val DELIVERY_MS = 4_000L
        const val HOLD_ON_MS = 3_000L
        // 5005 counts the PCM played at 96 bytes per millisecond.
        const val PCM_BYTES_PER_MS = 96L
        // Played this much short of the whole still counts as played.
        const val PLAYED_SLACK_MS = 10L
        // How long a question waits for the phone's own words in a speech language the glasses lack.
        const val OWN_WORDS_MS = 4_000L
        /** How long the glasses' own recognition gets to send its ev57 before the server's answer goes instead. */
        const val OWN_RECOGNITION_GRACE_MS = 1_200L
        // From the glasses' question to the phone's own words for it, in a language the glasses do not hear.
        const val HEARD_WAIT_MS = 8_000L
        // Glasses that never close their microphone time out on a longer wait (#170).
        const val MIC_END_WAIT_MS = 4_000L
        // This release no longer has the flag of field 30.
        const val SIMPLIFIED_SINCE = 131
        // The longest direct audio question while the glasses keep the microphone open.
        const val MIC_OPEN_CAP_MS = 12_000L
        const val QUIET_POLL_MS = 250L
        const val PLAIN_USE_CASE = 0L
        const val SESSION_USE_CASE = 7L
        const val LIVE_AI_USE_CASE = 3L
        const val REMOTE_SUCCESS = 12L

        /** A voice of the glasses' own, such as ko_KR.0. */
        val VOICE_ID = Regex("[a-z]{2,3}_[A-Z]{2}\\.\\w+")
        const val WAKE_VERIFICATION_WAIT_MS = 5_000L
        const val SESSION_COMPLETED = 5L
        const val SESSION_STOPPED = 6L
        const val SESSION_STOPPING = 10L
        val PARTNER_END_STATES = setOf(SESSION_COMPLETED, SESSION_STOPPED, SESSION_STOPPING)
        const val REGISTER_AGAIN_MS = 2_500L
        // svc15's statuses for a channel its restarted assistant closed.
        val CHANNEL_GONE = setOf(0xc002, 0xc010)
        const val QUESTION_GRACE_MS = 3_000L
        const val SETTLE_MS = 1_000L
        // After an answer's ev392, for the glasses to take it in.
        const val ANSWERED_HOLD_MS = 3_000L
        // An ev57 that came mid-press: the wait for newer words after the microphone's end, and with it still open.
        const val EARLY_VERDICT_MS = 1_000L
        const val EARLY_MIC_CAP_MS = 8_000L
        const val AUDIO_TAIL_MS = 400L
        const val UNCLAIMED_AUDIO_MS = 900L
        // How long a 3p turn waits for the rest of its question before it is answered.
        const val PARTNER_JOIN_MS = 1_500L
        // How much longer a 3p question that is so far one word (often the wake word misheard) waits for the rest.
        const val LONE_WORD_WAIT_MS = 6_000L
        const val LONE_WORD_POLL_MS = 200L
        // The same for two words that may be the wake phrase misheard.
        const val MISHEARD_WAKE_WAIT_MS = 2_500L
        // From the end of speech to its words, and the most a turn waits in all for the rest.
        const val SPEECH_WORDS_MS = 2_000L
        const val PARTNER_REST_CAP_MS = 10_000L
        // ev57 field 11, invocationMethod: 1 for the wake word, 3 for the reply to an answer that asked something, 5 for
        // a question after any other answer.
        val FOLLOW_UP_INVOCATIONS = setOf(3L, 5L)
        const val WAKE_WORD_INVOCATION = 1L
        const val FRESH_WINDOW_MS = 2 * 60_000L
        val WAKE_WORD_ONLY = Regex(
            "^((hey|hej|hi|ehi|ei|ok|okay)?[ ,]*(meta|mata|metta|matta|meda)|(хей|хэй|хай|эй)([ ,]+(мета|мэта|метта|мэтта|это|вета))?|мета|мэта|метта|мэтта|вета|всем[ ,]+это)[.!?]*$",
            RegexOption.IGNORE_CASE,
        )
        // A wake phrase at the start of a question, with the punctuation after it.
        val WAKE_WORD_START = Regex(
            "^((hey|hej|hi|ehi|ei|ok|okay)?[ ,]*(meta|mata|metta|matta|meda)|(хей|хэй|хай|эй)([ ,]+(мета|мэта|метта|мэтта|это|вета))?|мета|мэта|метта|мэтта|вета|всем[ ,]+это)[ ,.!?]+",
            RegexOption.IGNORE_CASE,
        )
        const val MIN_MODEL_MS = 6_000L
        const val PHOTO_WAIT_MS = 8_000L
        const val PHOTO_TAKEN_WAIT_MS = 5_000L
        const val PHOTO_TRIES = 2
        // The shortest answer said takes longer.
        const val UNSPOKEN_MS = 250L
        const val UNSPOKEN_TRIES = 2
        // Then the phone's engine speaks instead.
        const val CLOUD_SPEECH_WAIT_MS = 20_000L
        // For a later sentence, with the answer already playing.
        const val NEXT_SPEECH_WAIT_MS = 8_000L
        // A reader opened with the question is kept this long for its answer, longer than nearly every one takes to begin.
        const val READER_KEPT_MS = 60_000L
        const val VOICED_POLL_MS = 20L
        // How long one message of audio plays.
        const val MESSAGE_MS = 40L
        // 200 ms at 48 kHz.
        const val SILENCE_SAMPLES = 9_600
        const val PHOTO_MAX_BYTES = 20_000_000L
        const val MCP_WAIT_MS = 8_000L
        // In speechPrefs: the Display's tools Live AI can use, a name a line.
        const val LIVE_TOOLS = "live_ai_tools"
        // A turn waits this long at most for the glasses to describe tools it has not seen.
        const val DESCRIBE_WAIT_MS = 1_500L
        const val DESCRIBE_RETRY_MS = 60_000L
        const val INTENT_WAIT_MS = 5_000L
        // How long a question typed in the app waits for the Display to start it, then to ask it.
        const val TYPED_WAIT_MS = 5_000L
        // Some pairs send the question's photo on "Sharing" just before it; a low-res one is about 13 KB.
        const val EARLY_IMAGE_MS = 10_000L
        const val EARLY_MAX_BYTES = 2_000_000L
        // The glasses' OCR (ev65) follows the question within about 1.2 s, mostly within half a second. Not every
        // photo gets one; whether requiresOcr false means none comes is not known, so that still waits a little.
        const val OCR_WAIT_MS = 1_500L
        const val OCR_SOON_MS = 500L
        const val MAX_OCR = 4_000

        // How long a reply asked for waits for its words.
        const val REPLY_WAIT_MS = 30_000L
        // The phone's voice for a line the glasses asked for; past it, theirs is near.
        const val LINE_VOICE_MS = 8_000L
        const val PHONE_BUDGET_MS = 60_000L
        // A follow-up is about the last photo only for a while, and only when it is quick to send again.
        const val PHOTO_KEPT_MS = 10 * 60_000L
        const val MAX_PAST_PHOTO = 2_000_000
        // After a conversation closes, a moment before its day's lines are written.
        const val LINES_GRACE_MS = 2_000L
    }
}

/** What the glasses understand as giving up a reply. */
private val CANCEL_INTENTS = setOf("IN:CANCEL", "IN:NEVER_MIND", "IN:STOP", "IN:NEGATE_INTENT", "IN:CANCEL_MESSAGE")

/** The glasses' own device intents Visor hands back to them (ev380) on a Display: volume and brightness only. */
private val DEVICE_INTENTS = setOf(
    "IN:SET_VOLUME", "IN:INCREASE_VOLUME", "IN:DECREASE_VOLUME", "IN:MUTE_VOLUME", "IN:UNMUTE_VOLUME",
    "IN:SET_BRIGHTNESS", "IN:INCREASE_BRIGHTNESS", "IN:DECREASE_BRIGHTNESS", "IN:MAXIMIZE_BRIGHTNESS",
)

/** The text of [name] in the glasses' slot map (field 26): each slot is a list of {1 name, 4 text, 5 start, 6 end}. */
internal fun slot(slots: Any?, name: String): String =
    ((slots as? Map<*, *>)?.get(name) as? List<*>)?.firstOrNull().asStruct()[4].asText().trim()

private val QUOTED = Regex("\\{([^}]*)\\}")
private val VOICE_MARK = Regex("<@\\w+>")

/** A line of the glasses cut at its braces, which hold a name or a message: each piece, and whether it was in them. */
private fun linePieces(line: String): List<Pair<String, Boolean>> {
    // A mark is for their own voice, as in "instagram<@GENERIC>".
    val text = line.replace(VOICE_MARK, "")
    val pieces = mutableListOf<Pair<String, Boolean>>()
    var from = 0
    for (m in QUOTED.findAll(text)) {
        pieces += text.substring(from, m.range.first) to false
        pieces += m.groupValues[1] to true
        from = m.range.last + 1
    }
    pieces += text.substring(from) to false
    // What has nothing to say on its own, such as the colon between a name and a message, ends the piece before it.
    return pieces.fold(emptyList()) { all, (words, quoted) ->
        val last = all.lastOrNull()
        when {
            words.any { it.isLetterOrDigit() } -> all + (words.trim() to quoted)
            last == null -> all
            else -> all.dropLast(1) + ((last.first + words.trimEnd()) to last.second)
        }
    }
}

/** 1026 is either the bare locale string or `{1: locale}`. */
private fun parseLocale(payload: ByteArray): Locale {
    val text = if (payload.size > 2 && payload[0] == 0x0a.toByte() && payload[1].toInt() == payload.size - 2) {
        payload.copyOfRange(2, payload.size).decodeToString()
    } else {
        payload.decodeToString()
    }
    return localeOf(text.trim().replace('_', '-')).takeIf { it.language.isNotEmpty() } ?: localeOf("en-US")
}

private fun isUuid(s: String) = s.length == 36 && s.count { it == '-' } == 4

/** Letters and digits only, lower case: typed text and the glasses' words for it compare equal. */
internal fun plain(s: String) = s.filter(Char::isLetterOrDigit).lowercase()

private fun hex(b: ByteArray): String = b.toHexString(0, minOf(24, b.size))

private fun present(s: String) = if (s.isEmpty()) "empty" else "present"

private fun Throwable.why() = message ?: this::class.simpleName.orEmpty()

// The private IPv4 address a connect error names as the server ("to host/192.168.1.2"). Not the phone's own address
// after "from", which is private on any home Wi-Fi.
private val HOME_ADDRESS = Regex("to \\S*/(10|192\\.168|172\\.(1[6-9]|2\\d|3[01])|169\\.254)\\.\\d+\\.\\d+")

/** A Thrift struct in one line for the log: scalars shown, structs by their field ids, and strings, which may be someone's words, by their length. */
internal fun describe(body: ByteArray): String {
    val f = runCatching { Thrift.loads(body) }.getOrNull() ?: return hex(body)
    return describeRead(f)
}

/** Every value, nested, for the log; a string that may be someone's words by its length. */
internal fun deep(value: Any?, depth: Int = 0): String = when {
    depth > 6 -> "…"
    value is Map<*, *> -> value.entries.joinToString(", ", "{", "}") { (k, v) -> "$k=${deep(v, depth + 1)}" }
    value is List<*> -> value.joinToString(", ", "[", "]") { deep(it, depth + 1) }
    value is String -> if (NAME.matches(value)) "\"" + value.take(120) + "\"" else "${value.length} characters"
    value is ByteArray -> runCatching { deep(Thrift.loads(value), depth + 1) }.getOrElse { "${value.size}B" }
    else -> value.toString()
}

// An id, a voice or a setting's name: letters with a digit, "_" or "-" among them. A word alone may be all that was said.
private val NAME = Regex("(?=.*[A-Za-z])(?=.*[0-9_-])[A-Za-z0-9_.:/+=-]*")

private fun describeRead(value: Any?): String {
    val f = value.asStruct()
    return f.entries.joinToString(" ", "{", "}") { (k, v) ->
        k.toString() + "=" + when (v) {
            is String -> if (isUuid(v)) "uuid" else "${v.length} characters"
            is Map<*, *> -> "{" + v.keys.joinToString(",") + "}"
            is List<*> -> "[${v.size}]"
            is ByteArray -> "${v.size}B"
            else -> v.toString()
        }
    }
}

/**
 * The named MMAI_ONFRAME_KILLSWITCH from a StartInteraction's server ASR context (18.41), not the bare top-level
 * 41: the two can disagree, and only the named one says whether the glasses mean to stop sending frames.
 */
internal fun namedKillswitch(fields: Map<Int, Any?>): Boolean? =
    ((fields[18].asStruct()[41] as? Map<*, *>)?.get("MMAI_ONFRAME_KILLSWITCH")) as? Boolean

/** The problem of an answer that came after the glasses had closed its turn: kept, never spoken. */
const val ANSWER_TOO_LATE = "too late for the glasses"

/** The problem of a question the wearer gave up, or asked another after, before its answer. */
private const val ANSWER_STOPPED = "stopped before the answer"

/** The problem of an answer the wearer heard only the beginning of. */
const val ANSWER_CUT_SHORT = "the answer stopped half way"

/** The problem of a turn the glasses did themselves, with no answer from Visor. */
const val ON_GLASSES = "done on the glasses"

/** An answer that ends on a question. */
private val ASKS = Regex("""[?？؟][\s"'”’»)]*$""")

/** The diary's answer for a turn that only acted: its actions' names. */
private fun List<ToolAction>.asAnswer() = joinToString { it.what }

/** A turn whose diary answer is only its actions' names. */
val TurnRecord.onlyActed: Boolean get() = actions.isNotEmpty() && answer == actions.asAnswer()

/** What the glasses understand as pausing, resuming or skipping what plays. */
private val MEDIA_CONTROLS = mapOf(
    "IN:PAUSE_MUSIC" to MediaControl.PAUSE, "IN:PAUSE_MEDIA" to MediaControl.PAUSE,
    "IN:PAUSE_PODCAST" to MediaControl.PAUSE, "IN:PAUSE_AUDIOBOOK" to MediaControl.PAUSE,
    "IN:RESUME_MUSIC" to MediaControl.RESUME, "IN:RESUME_MEDIA" to MediaControl.RESUME, "IN:RESUME_PODCAST" to MediaControl.RESUME,
    "IN:STOP_MUSIC" to MediaControl.STOP, "IN:STOP_MEDIA" to MediaControl.STOP,
    "IN:STOP_PODCAST" to MediaControl.STOP, "IN:STOP_AUDIOBOOK" to MediaControl.STOP,
    "IN:SKIP_TRACK_MUSIC" to MediaControl.NEXT, "IN:PLAY_NEXT_SONG" to MediaControl.NEXT,
    "IN:PREVIOUS_TRACK_MUSIC" to MediaControl.PREVIOUS, "IN:PLAY_PREVIOUS_SONG" to MediaControl.PREVIOUS,
    "IN:REPLAY_MUSIC" to MediaControl.RESTART, "IN:START_OVER_MEDIA" to MediaControl.RESTART,
)

private const val APP_GROUP_CONVERSATIONS = 47L

/** ev289's mode for a Live AI session. */
private const val MODE_LIVE_AI = 2L

/** The most a NetEvent goes as in one piece, and the size of each piece of a bigger one, as the Meta app sends them. */
private const val SEGMENT_BYTES = 1_024

private const val LIVE_AI_NOTE =
    "This is Live AI: a continuous conversation while the wearer shows you what they see. The image is the camera's " +
        "view right now."

private const val LIVE_AI_NO_CAMERA = "This is Live AI: a continuous spoken conversation. Camera use is turned off."
private const val LIVE_AI_VOICE_ONLY_LOOK = "This is Live AI: a continuous spoken conversation in voice-only mode. The camera stays off until you call look_at_view when the wearer asks you to look at something or asks what they see."
private const val LIVE_PEEK_WAIT_MS = 6_000L
private const val LIVE_PEEK_POLL_MS = 250L
private const val LIVE_PEEK_CACHE_MS = 8_000L

private const val LIVE_AI_BRIEF = " Answer briefly and naturally; speak only about what matters to the question."

private const val LIVE_AI_DETAILED = " The wearer asked for detailed answers: explain fully, with the details you can see, still in speech."
