package com.macedonga.visor.core.assistant

import com.macedonga.visor.core.protocol.Wire
import com.macedonga.visor.core.protocol.currentTimeMillis
import com.macedonga.visor.core.session.DataXConnection
import com.macedonga.visor.core.session.DataXMessage
import com.macedonga.visor.core.session.Responder
import kotlin.concurrent.Volatile
import kotlin.uuid.Uuid
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/** Where the glasses say that a voice note begins and ends. */
const val SVC_VOICE_NOTES = 201

/**
 * The glasses' voice notes. They invite the phone on svc201 (InviteToJoin, type 1) and stream their microphone on the
 * assistant's stream channel (header 6103, audio 6100, end 6101); they keep no recording of their own, so each second
 * is on this phone's disk before the next. A pause ends the stream but not the note, which ends with type 2, or when no
 * audio has come for [IDLE_MS]; an invitation to a note already kept goes on with its recording. The phone's recogniser
 * hears it as it comes, and the wearer's model, where it may, gives it a title and a summary.
 */
class VoiceNotes internal constructor(
    private val diary: Diary,
    private val speech: SpeechIn?,
    private val brain: Brain,
    private val store: AssistantConfigStore,
    /** The language the wearer speaks to the glasses. */
    private val locale: () -> Locale,
    private val scope: CoroutineScope,
    private val say: (String) -> Unit,
) : Responder {

    /** The note being recorded. [session] is the glasses' name for it, null while only its audio has said that it is there. */
    private class Take(val id: String, val recording: WavFile, var session: String?) {
        val heard = CompletableDeferred<Unit>()
        var ears: Ears? = null
        var decoder: MicOpusDecoder? = null

        // The disk took no more, or the phone has no decoder: said once.
        var full = false
        var mute = false

        @Volatile
        var lastAt = currentTimeMillis()

        // The glasses have ended it; its last audio can still be on its way.
        @Volatile
        var over = false

        // The recogniser gave up before the note ended.
        @Volatile
        var deaf = false
    }

    @Volatile
    private var take: Take? = null

    // One note at a time is written down and summed up.
    private val writing = Mutex()

    // The recogniser while it hears a kept recording.
    @Volatile
    private var rehearing: Ears? = null

    init {
        settle()
    }

    /** Finishes every note that nothing is working on: the app ended in the middle, or a deletion was undone. */
    fun settle() {
        diary.turns.value.filter { it.note != null && it.note.state != NoteState.DONE && it.interactionId != take?.id }
            .forEach { scope.launch { write(it.interactionId) } }
    }

    /** Once more for a note without words or a title. */
    fun again(id: String) {
        if (take?.id == id) return
        noted(id) { it.copy(state = NoteState.WRITING) }
        scope.launch { write(id, again = true) }
    }

    /** The glasses' microphone is about to be heard: it goes before a kept recording, as the phone may run one recogniser only. */
    internal fun makeWay() {
        val ears = rehearing ?: return
        rehearing = null
        ears.stop()
    }

    override suspend fun respond(message: DataXMessage, connection: DataXConnection) {
        val reply = DataXConnection.mirror(message.info.channelId)
        val f = runCatching { Wire.parse(message.payload) }.getOrNull() ?: return
        when (val type = message.info.messageType) {
            MT_INVITE -> {
                val going = store.config.value.enabled && synchronized(this) { begin(f.bytes(1).decodeToString(), invited = true) }
                connection.send(reply, ack(f.bytes(1), f.bytes(3), going), messageType = MT_ACK)
            }
            MT_END -> {
                synchronized(this) { take?.let(::ending) }
                connection.send(reply, ack(f.bytes(1), ByteArray(0), true), messageType = MT_ACK)
            }
            MT_START_REQUEST -> {
                // Asked for by voice and refused by the glasses, which leave the wearer's consent to the phone.
                say("The glasses refused a voice note: they need \"Live notes consent\" (Settings, Advanced)")
                connection.send(reply, ack(ByteArray(0), ByteArray(0), true), messageType = MT_ACK)
            }
            else -> if (message.payload.isNotEmpty()) say("Voice notes: message type $type, ${message.payload.size} bytes, not answered")
        }
    }

    /** VoiceNotesAck {1 sessionId, 2 requestId, 3 isSuccess}. */
    private fun ack(session: ByteArray, request: ByteArray, success: Boolean): ByteArray =
        Wire.fieldBytes(1, session) + Wire.fieldBytes(2, request) + Wire.fieldVarint(3, if (success) 1 else 0)

    /** The note [session] is being recorded from here on; false when there is nowhere to keep it. */
    private fun begin(session: String, invited: Boolean): Boolean {
        take?.let { t ->
            // The audio can come before the invitation it belongs to.
            if (t.session == session || (invited && t.session == null)) {
                t.session = session
                t.over = false
                t.lastAt = currentTimeMillis()
                return true
            }
        }
        finish("another began")
        val id = session.ifEmpty { Uuid.random().toString() }
        val kept = diary.turn(id)?.takeIf { it.note != null }
        val path = kept?.audio ?: File(diary.audio, "note-${Uuid.random()}.wav").path
        val recording = try {
            WavFile(File(path))
        } catch (e: Exception) {
            say("A voice note cannot be kept: ${e.message}")
            return false
        }
        if (kept == null) {
            diary.record(TurnRecord(id, currentTimeMillis(), "", audio = path, conversation = id, note = VoiceNote(state = NoteState.RECORDING)))
        } else {
            noted(id) { it.copy(state = NoteState.RECORDING) }
        }
        say(if (kept == null) "A voice note began" else "A voice note goes on")
        val t = Take(id, recording, session.takeIf { invited })
        take = t
        scope.launch {
            while (take === t) {
                delay(IDLE_CHECK_MS)
                if (take === t && currentTimeMillis() - t.lastAt > IDLE_MS) finish("no audio for ${IDLE_MS / 1000} s")
            }
        }
        return true
    }

    private fun ending(t: Take) {
        keep(t) { t.recording.flush() }
        t.over = true
        scope.launch {
            delay(LAST_AUDIO_MS)
            if (take === t && t.over) finish("the glasses ended it")
        }
    }

    /** A message of the note's stream: its header, a piece of its audio, or its end. */
    internal fun onStream(type: Int, payload: ByteArray): Unit = synchronized(this) {
        when (type) {
            // VoiceMemoStreamHeader {1 requestId, 2 AudioStreamerSpec {1 encoding, 2 sampleRate, 3 channels}, 3 language}.
            MT_AUDIO_HEADER -> {
                val f = runCatching { Wire.parse(payload) }.getOrNull() ?: return
                if (take == null && !begin(f.bytes(1).decodeToString(), invited = false)) return
                val t = take ?: return
                closeDecoder(t)
                val spec = runCatching { Wire.parse(f.bytes(2)) }.getOrNull()
                say("Voice note audio: encoding ${spec?.varint(1)}, ${spec?.varint(2)} Hz, ${spec?.varint(3)} channels")
                if (t.ears == null) listen(t, localeOf(f.bytes(3).decodeToString().replace('_', '-')).takeIf { it.language.isNotEmpty() } ?: locale())
            }
            CustomWakeWord.MT_STREAMER_DATA -> hear(take ?: return, payload)
            CustomWakeWord.MT_STREAMER_END -> take?.let(::closeDecoder)
        }
    }

    private fun hear(t: Take, chunk: ByteArray) {
        val decoder = t.decoder ?: try {
            MicOpusDecoder(checkNotNull(speech) { "none was given" }.opusDecoder()) { say("Voice note: $it") }.also {
                t.decoder = it
                say("Voice note audio: ${chunk.size} bytes ${chunk.toHexString(0, minOf(24, chunk.size))}")
            }
        } catch (e: Exception) {
            if (!t.mute) say("A voice note cannot be decoded: ${e.message}")
            t.mute = true
            return
        }
        t.lastAt = currentTimeMillis()
        decoder.decode(packetsOf(chunk).map { MicPacket(it, null) }) { samples, _ -> put(t, samples) }
    }

    private fun put(t: Take, samples: ShortArray) {
        t.ears?.hearPcm(samples)
        keep(t) { t.recording.add(samples) }
    }

    /** Runs [write] on the recording, until the disk refuses it once: what is there stays, and the words go on. */
    private fun keep(t: Take, write: () -> Unit) {
        if (t.full) return
        try {
            write()
        } catch (e: Exception) {
            t.full = true
            say("The rest of the voice note cannot be kept: ${e.message}")
        }
    }

    private fun closeDecoder(t: Take) {
        t.decoder?.let { d ->
            d.drain { samples, _ -> put(t, samples) }
            d.reportOdd()
            d.close()
        }
        t.decoder = null
        keep(t) { t.recording.flush() }
    }

    private fun listen(t: Take, language: Locale) {
        makeWay()
        t.ears = speech?.ears(
            language,
            onUtterance = { text, _, _ -> noted(t.id) { it.copy(words = "${it.words} $text".trim()) } },
            onProblem = { say("Voice note: $it") },
            onDone = {
                if (take === t) t.deaf = true
                t.heard.complete(Unit)
            },
        )?.also { it.start() }
    }

    private fun finish(why: String) {
        val t = synchronized(this) {
            val t = take ?: return
            closeDecoder(t)
            take = null
            t
        }
        t.ears?.finish() ?: t.heard.complete(Unit)
        val lengthMs = t.recording.lengthMs
        say("A voice note of ${lengthMs / 1000} s is over: $why")
        if (lengthMs == 0L && !t.full) {
            diary.forgetPhotos(diary.delete(setOf(t.id)))
            return
        }
        noted(t.id) { it.copy(state = NoteState.WRITING, lengthMs = lengthMs) }
        scope.launch {
            withTimeoutOrNull(WORDS_MS) { t.heard.await() }
            t.ears?.stop()
            write(t.id, rehear = t.deaf)
        }
    }

    /**
     * The note's words where it has none, or where [rehear] says that some are missing, then its title and summary. With
     * [again], asked for in the app, the recording also goes to the phone's recogniser once more.
     */
    private suspend fun write(id: String, rehear: Boolean = false, again: Boolean = false): Unit = writing.withLock {
        val turn = diary.turn(id) ?: return
        val note = turn.note ?: return
        // Nothing left to do, or the glasses went on with it: it is written when it ends.
        if (note.state == NoteState.DONE || take?.id == id) return
        val file = File(turn.audio)
        diary.update(id) { it.copy(problem = "", note = it.note?.copy(state = NoteState.WRITING, lengthMs = lengthOf(file))) }
        var words = note.words
        if (rehear || words.isBlank()) {
            if (modelHears()) attempt("heard by the model") { hearByModel(file) }?.let { if (it.isNotBlank()) words = it }
            if (words.isBlank() && again) attempt("heard again") { hearByPhone(file) }?.let { words = it }
        }
        var problem = ""
        val config = store.config.value
        val lines = if (words.isBlank() || !config.hasModel || !store.allows(config.service)) null
        else attempt("summed up", onFailure = { problem = it }) {
            checkNotNull(withTimeoutOrNull(SUMMARY_MS) { brain.noteLines(words) }) { "no answer in ${SUMMARY_MS / 1000} s" }
        }
        if (take?.id == id) return
        diary.update(id) {
            it.copy(
                question = lines?.first ?: it.question, answer = lines?.second ?: it.answer, problem = problem,
                note = it.note?.copy(words = words, state = NoteState.DONE),
            )
        }
    }

    private suspend fun <T> attempt(what: String, onFailure: (String) -> Unit = {}, block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        val why = e.message ?: e::class.simpleName.orEmpty()
        say("A voice note was not $what: $why")
        onFailure(why)
        null
    }

    /** The wearer's model takes audio, and they let the glasses' go to it. */
    private fun modelHears(): Boolean = store.config.value.let {
        it.audioInput && it.hasModel && it.provider.audio && it.provider != Provider.MUSE && !store.cannotHear(it) && store.allows(it.service)
    }

    private suspend fun hearByModel(file: File): String {
        val words = ArrayList<String>()
        var at = 0L
        while (true) {
            val pcm = pcmAt(file, at, PIECE_BYTES)
            if (pcm.isEmpty()) break
            words += brain.transcribe(wav16k(bytesToPcm(pcm)), locale())
            at += pcm.size
        }
        return words.filter { it.isNotBlank() }.joinToString(" ")
    }

    /** The recording to the phone's recogniser, no faster than it was spoken: a live microphone is all it is made for. */
    private suspend fun hearByPhone(file: File): String {
        val words = concurrentList<String>()
        val done = CompletableDeferred<Unit>()
        var started = false
        val ears = speech?.ears(
            locale(),
            onUtterance = { text, _, _ -> words += text },
            onProblem = {
                say("Voice note: $it")
                // One that cannot start says so at once, and never that it is done.
                if (!started) done.complete(Unit)
            },
            onDone = { done.complete(Unit) },
        ) ?: return ""
        try {
            rehearing = ears
            ears.start()
            started = true
            var at = 0L
            while (!done.isCompleted) {
                val pcm = pcmAt(file, at, CustomWakeWord.BYTES_PER_MS * STEP_MS)
                if (pcm.isEmpty()) break
                ears.hearPcm(bytesToPcm(pcm))
                at += pcm.size
                delay(STEP_MS.toLong())
            }
            ears.finish()
            withTimeoutOrNull(WORDS_MS) { done.await() }
            check(rehearing === ears) { "the glasses' microphone was needed" }
        } finally {
            rehearing = null
            ears.stop()
        }
        return words.joinToString(" ")
    }

    private fun noted(id: String, change: (VoiceNote) -> VoiceNote) = diary.update(id) { it.copy(note = it.note?.let(change)) }

    internal companion object {
        const val MT_AUDIO_HEADER = 6103
        private const val MT_INVITE = 1
        private const val MT_END = 2
        private const val MT_START_REQUEST = 4
        private const val MT_ACK = 5
        // The glasses try for 30 s to reach the phone again. A note paused for longer is written down, and goes on if they do.
        private const val IDLE_MS = 120_000L
        private const val IDLE_CHECK_MS = 10_000L
        private const val LAST_AUDIO_MS = 1_500L
        // The recogniser's last words, once the audio is over.
        private const val WORDS_MS = 15_000L
        private const val SUMMARY_MS = 60_000L
        // Four minutes a request, well under what the services take in one.
        private const val PIECE_BYTES = 4 * 60_000 * CustomWakeWord.BYTES_PER_MS
        private const val STEP_MS = 100
    }
}

/** A 16 kHz 16-bit mono WAV that grows by the second, and is a whole file after each: the app can end at any moment. */
internal class WavFile(private val file: File) {
    private val held = ByteArrayOutputStream()
    private var bytes: Int

    init {
        if (file.length() < WAV_HEAD) file.writeBytes(wav16kHead(0))
        bytes = (file.length() - WAV_HEAD).toInt()
    }

    val lengthMs: Long get() = bytes / CustomWakeWord.BYTES_PER_MS.toLong()

    fun add(samples: ShortArray) {
        held.write(le16(samples))
        if (held.size() >= 1_000 * CustomWakeWord.BYTES_PER_MS) flush()
    }

    fun flush() {
        if (held.size() == 0) return
        // Deleted meanwhile: writing would bring it back.
        check(file.exists()) { "it was deleted" }
        file.writeAt(WAV_HEAD + bytes, held.toByteArray())
        bytes += held.size()
        file.writeAt(0, wav16kHead(bytes))
        held.reset()
    }
}

private const val WAV_HEAD = 44L

private fun lengthOf(file: File): Long = (file.length() - WAV_HEAD).coerceAtLeast(0) / CustomWakeWord.BYTES_PER_MS

private fun pcmAt(file: File, at: Long, count: Int): ByteArray = file.readAt(WAV_HEAD + at, count)
