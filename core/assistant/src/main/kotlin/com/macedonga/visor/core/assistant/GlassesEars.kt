package com.macedonga.visor.core.assistant

import android.content.Context
import android.content.Intent
import android.icu.util.ULocale
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.concurrent.LinkedBlockingQueue
import kotlin.concurrent.thread

/**
 * The server's ears. When the glasses leave recognition to the server (a follow-up after an answer, or a whole
 * Live AI session) they stream their microphone as Opus on s0; here it is decoded and fed to the phone's speech
 * recogniser as its audio source. One recogniser session runs across utterances until [finish] or [stop]. Each
 * utterance goes to [onUtterance] with when it began and ended on the glasses' audio clock.
 */
class GlassesEars(
    private val context: Context,
    private val locale: Locale,
    private val onUtterance: (text: String, startMs: Long, endMs: Long) -> Unit,
    private val onProblem: (String) -> Unit,
    private val onDone: () -> Unit = {},
    /** The text so far of the utterance being spoken; asked of the recogniser only when given. */
    private val onPartial: ((String) -> Unit)? = null,
    /** The recogniser's confidence in the utterance [onUtterance] gets next, from 0 to 1, when it says. */
    private val onConfidence: (Float) -> Unit = {},
    /** Keep the decoded 16 kHz audio for [wav], even if the phone cannot run speech recognition. */
    private val keepAudio: Boolean = false,
) {
    private val main = Handler(Looper.getMainLooper())

    // On-device models go by language and region: the glasses say "en", the phone may hold "en-GB" only.
    private var tag = speechTag(locale)
    private var recognizer: SpeechRecognizer? = null
    private var pipe: Array<ParcelFileDescriptor>? = null
    private var writer: Thread? = null
    private val queue = LinkedBlockingQueue<ShortArray>(800)
    private var decoder: MicOpusDecoder? = null

    private class Piece(val atMs: Long, val samples: ShortArray)
    private val recorded = ArrayDeque<Piece>()
    private var recordedSamples = 0
    private var takenUntilMs = Long.MIN_VALUE

    @Volatile
    private var accepting = false
    @Volatile
    private var recognizing = false
    private var usingOnDevice = false
    private var reconnected = false
    @Volatile
    private var closed = false

    // The glasses' audio clock: the newest packet's time, and where the current utterance began. An ears hears s0 or
    // the headset, never both, so one of the two clocks stays 0.
    @Volatile
    private var headsetMs = 0L
    private val clockMs: Long get() = (decoder?.clockMs ?: 0L) + headsetMs
    @Volatile
    private var speechFrom = 0L
    // When the recogniser last heard speech end, 0 while it is speech or before any.
    @Volatile
    private var quietSince = 0L

    /** How long the recogniser has heard no speech after some, or null. */
    fun quietMs(): Long? = quietSince.takeIf { it > 0 }?.let { SystemClock.elapsedRealtime() - it }

    /** From now on audio is taken; the recogniser starts on the main thread and reads what was queued meanwhile. */
    fun start() {
        if (accepting || closed) return
        val canRecognize = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            SpeechRecognizer.isRecognitionAvailable(context) &&
            context.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED
        if (!canRecognize && !keepAudio) {
            when {
                Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU -> onProblem("hearing the glasses needs Android 13 or newer")
                !SpeechRecognizer.isRecognitionAvailable(context) -> onProblem("this phone has no speech recognition")
                else -> onProblem("speech recognition needs the microphone permission; allow it under Meta AI")
            }
            return
        }
        decoder = runCatching { MicOpusDecoder(onProblem) }.getOrElse {
            onProblem("no Opus decoder: ${it.message}")
            return
        }
        accepting = true
        recognizing = canRecognize
        if (canRecognize) main.post { listen() }
    }

    /** One chunk from the glasses' s0 microphone stream. */
    fun hear(chunk: ByteArray) {
        if (!accepting) return
        decoder?.decode(chunk, ::take)
    }

    private fun take(samples: ShortArray, ms: Long) {
        if (keepAudio) keep(samples, ms)
        if (recognizing) queue.offer(samples)
    }

    /** 16 kHz 16-bit mono PCM, from the glasses' microphone as a headset rather than from s0. */
    fun hearPcm(samples: ShortArray) {
        if (!accepting) return
        take(samples, headsetMs)
        headsetMs += samples.size * 1000L / RATE
    }

    /** The stream ended: what is queued still goes to the recogniser, then it hears the end and gives its result. */
    fun finish() {
        if (!accepting) return
        accepting = false
        decoder?.drain(::take)
        decoder?.reportOdd()
        if (recognizing) queue.offer(END) else main.post { close() }
    }

    /** Everything stops now, results or not. */
    fun stop() {
        accepting = false
        main.post { close() }
    }

    /**
     * The recorded audio as 16 kHz 16-bit mono WAV: from [fromMs] to [toMs] when an utterance's span is given, else
     * everything heard since the last take. Null when shorter than [minMs] or silent.
     */
    fun wav(fromMs: Long? = null, toMs: Long? = null, minMs: Long = MIN_AUDIO_MS): ByteArray? {
        val samples = synchronized(recorded) {
            if (recorded.isEmpty()) return null
            val last = recorded.last()
            val end = toMs ?: (last.atMs + last.samples.size * 1000L / RATE)
            val start = when {
                fromMs != null && fromMs < end -> maxOf(takenUntilMs, fromMs - PRE_ROLL_MS)
                fromMs != null -> maxOf(takenUntilMs, end - MAX_UTTERANCE_MS)
                else -> takenUntilMs
            }
            val pieces = recorded.filter { it.atMs + it.samples.size * 1000L / RATE > start && it.atMs <= end }
            val total = pieces.sumOf { it.samples.size }
            if (total < minMs * RATE / 1000) return null
            val all = ShortArray(total).also { out ->
                var at = 0
                for (p in pieces) {
                    p.samples.copyInto(out, at)
                    at += p.samples.size
                }
            }
            val firstLoud = all.indexOfFirst { kotlin.math.abs(it.toInt()) >= SILENCE_FLOOR }
            if (firstLoud < 0) return null
            val trimFrom = if (fromMs == null) (firstLoud - (PRE_ROLL_MS * RATE / 1000).toInt()).coerceAtLeast(0) else 0
            val trimmed = if (trimFrom > 0) all.copyOfRange(trimFrom, all.size) else all
            if (trimmed.size < minMs * RATE / 1000) return null
            takenUntilMs = maxOf(takenUntilMs, end)
            trimmed
        }
        return wav16k(samples)
    }

    private fun keep(samples: ShortArray, ms: Long) {
        if (samples.isEmpty()) return
        synchronized(recorded) {
            recorded.addLast(Piece(ms, samples))
            recordedSamples += samples.size
            while (recordedSamples > MAX_RECORDED_SAMPLES && recorded.size > 1) {
                recordedSamples -= recorded.removeFirst().samples.size
            }
        }
    }

    private fun listen() {
        if (closed) return
        // The glasses' language, or a held model of the same language while its own downloads (SpeechModels, at launch).
        tag = SpeechModels.pick(locale)
        val (read, write) = ParcelFileDescriptor.createPipe().also { pipe = it }
        // On the phone if it holds the language, else the phone's usual recogniser.
        val onDevice = tag !in notOnDevice && SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
        val r = recognizer ?: (
            if (onDevice) SpeechRecognizer.createOnDeviceSpeechRecognizer(context) else SpeechRecognizer.createSpeechRecognizer(context)
            ).also {
            recognizer = it
            usingOnDevice = onDevice
            it.setRecognitionListener(Listener())
        }
        val intent = recognizeIntent(tag).apply {
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, read)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, RATE)
            // One session for as long as the pipe is open; each utterance comes back as a segment.
            putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_AUDIO_SOURCE)
            if (onPartial != null) putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        }
        r.startListening(intent)
        val out = FileOutputStream(write.fileDescriptor)
        // The writer of the last pipe would race this one for the queue.
        writer?.interrupt()
        writer = thread(name = "glasses-ears") {
            try {
                while (true) {
                    val chunk = queue.take()
                    if (chunk === END) break
                    val bytes = ByteArray(chunk.size * 2)
                    for (i in chunk.indices) {
                        bytes[i * 2] = chunk[i].toByte()
                        bytes[i * 2 + 1] = (chunk[i].toInt() shr 8).toByte()
                    }
                    out.write(bytes)
                }
            } catch (_: IOException) {
            } catch (_: InterruptedException) {
            } finally {
                // The end of the pipe is the end of the session to the recogniser.
                runCatching { write.close() }
            }
        }
    }

    /** Recognition failed for good: with the audio kept for the model, only the recogniser goes (#196). */
    private fun giveUp() = if (keepAudio) stopRecognizing() else close()

    /** The recogniser goes and the audio stays, as on a phone without recognition: [finish] closes the rest. */
    private fun stopRecognizing() {
        if (closed || !recognizing) return
        recognizing = false
        queue.clear()
        queue.offer(END)
        writer?.interrupt()
        pipe?.forEach { runCatching { it.close() } }
        pipe = null
        recognizer?.let { r ->
            runCatching { r.stopListening() }
            r.destroy()
        }
        recognizer = null
        if (!accepting) close()
    }

    private fun close() {
        if (closed) return
        closed = true
        accepting = false
        queue.clear()
        queue.offer(END)
        writer?.interrupt()
        pipe?.forEach { runCatching { it.close() } }
        pipe = null
        recognizer?.let { r ->
            runCatching { r.stopListening() }
            r.destroy()
        }
        recognizer = null
        decoder?.close()
        decoder = null
        onDone()
    }

    // When the last few sessions began: a recogniser that ends at once every time is not listening.
    private val starts = ArrayDeque<Long>()

    /** A session that ended starts again on a fresh pipe while audio is taken. */
    private fun ended() {
        main.post {
            if (!accepting) return@post close()
            val now = System.currentTimeMillis()
            starts.addLast(now)
            while (starts.size > RESTARTS) starts.removeFirst()
            if (starts.size == RESTARTS && now - starts.first() < RESTART_WINDOW_MS) {
                onProblem("speech recognition keeps ending at once; stopped listening")
                return@post giveUp()
            }
            relisten(fresh = false)
        }
    }

    /** Listening again on a fresh pipe; [fresh] on a new recogniser too. */
    private fun relisten(fresh: Boolean) {
        if (fresh) {
            recognizer?.destroy()
            recognizer = null
        }
        if (!closed) {
            pipe?.forEach { runCatching { it.close() } }
            listen()
        }
    }

    private inner class Listener : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) = Unit
        override fun onBeginningOfSpeech() {
            speechFrom = clockMs
            quietSince = 0L
        }
        override fun onRmsChanged(rmsdB: Float) = Unit
        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onEndOfSpeech() {
            quietSince = SystemClock.elapsedRealtime()
        }
        override fun onPartialResults(partialResults: Bundle?) {
            val text = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim()
            if (!text.isNullOrEmpty()) onPartial?.invoke(text)
        }
        override fun onEvent(eventType: Int, params: Bundle?) = Unit

        override fun onError(error: Int) {
            // The phone has no model for this language yet: ask it to fetch one, and hear on its usual recogniser.
            if (usingOnDevice && (error == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED || error == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE)) {
                notOnDevice += tag
                onProblem("no on-device speech model for ${tag}; asking the phone to download it, using its usual recogniser meanwhile")
                main.post {
                    SpeechModels.prepare(context, locale, onProblem)
                    relisten(fresh = true)
                }
                return
            }
            // Refused for want of the microphone, as with Visor in the background: with direct audio on, the model still
            // gets the recording, so only the recogniser stops.
            if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS && keepAudio) {
                onProblem("speech recognition for $tag was refused (no microphone in the background); the audio goes to the model")
                main.post { stopRecognizing() }
                return
            }
            // Silence ends a session and the next one listens on; anything else stops listening for good.
            if (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) return ended()
            // The recognition service dropped its connection: once, a fresh recogniser picks up where it was.
            if (error == SpeechRecognizer.ERROR_SERVER_DISCONNECTED && !reconnected) {
                reconnected = true
                main.post { relisten(fresh = true) }
                return
            }
            onProblem(when (error) {
                SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED -> "the phone has no speech recognition for $tag; stopped listening"
                SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> "speech recognition for $tag is unavailable; download its speech model or check the network"
                else -> "speech recognition error $error for $tag; stopped listening"
            })
            main.post { giveUp() }
        }

        override fun onResults(results: Bundle?) {
            heard(results)
            ended()
        }

        override fun onSegmentResults(segmentResults: Bundle) = heard(segmentResults)

        override fun onEndOfSegmentedSession() {
            ended()
        }
    }

    private fun heard(bundle: Bundle?) {
        val text = bundle?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim()
        if (!text.isNullOrEmpty()) {
            // Recognisers that do not score send no array, or 0 for every result.
            bundle.getFloatArray(SpeechRecognizer.CONFIDENCE_SCORES)?.firstOrNull()?.takeIf { it > 0f }?.let(onConfidence)
            onUtterance(text, speechFrom.takeIf { it > 0 } ?: clockMs, clockMs)
        }
        speechFrom = 0
    }

    private companion object {
        const val RATE = 16_000
        const val RESTARTS = 5
        const val RESTART_WINDOW_MS = 5_000L
        const val MIN_AUDIO_MS = 200L
        const val PRE_ROLL_MS = 500L
        const val MAX_UTTERANCE_MS = 15_000L
        const val MAX_RECORDED_SAMPLES = 30 * RATE
        const val SILENCE_FLOOR = 150
        val END = ShortArray(0)
        /** Languages the on-device recogniser turned out not to hold, for the life of the process. */
        val notOnDevice: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    }
}

/** 16-bit mono PCM at 16 kHz in a RIFF WAVE container, for providers that take WAV audio input. */
internal fun wav16k(samples: ShortArray): ByteArray {
    val dataBytes = samples.size * 2
    val b = ByteBuffer.allocate(44 + dataBytes).order(ByteOrder.LITTLE_ENDIAN)
    b.put("RIFF".toByteArray()).putInt(36 + dataBytes).put("WAVE".toByteArray())
    b.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1).putInt(16_000).putInt(32_000).putShort(2).putShort(16)
    b.put("data".toByteArray()).putInt(dataBytes)
    for (s in samples) b.putShort(s)
    return b.array()
}

/**
 * Unpacks and decodes the glasses' s0 Opus microphone stream to 16 kHz 16-bit mono PCM. Chunks carry repeated records
 * of either `[u32 LE len][u32 LE ms][u32 BE opus len][u32 BE range][opus]` (a follow-up or Live AI) or `[u32 BE len][opus]`
 * (a plain question, with no time: each packet's own length is counted). Audio-only glasses group their packets:
 * `[u32 LE len][u32 LE ms][5 bytes]`, then `[u32 LE opus len][opus]` up to len (#80).
 */
internal class MicOpusDecoder(private val onProblem: (String) -> Unit) {
    private val codec = opusDecoder()
    private val info = MediaCodec.BufferInfo()
    private var odd: ByteArray? = null
    private var formatSaid = false
    private var dropped = 0
    @Volatile
    private var closed = false

    @Volatile
    var clockMs = 0L
        private set

    @Synchronized
    fun decode(chunk: ByteArray, onSamples: (samples: ShortArray, clockMs: Long) -> Unit) {
        if (closed) return
        val b = ByteBuffer.wrap(chunk)
        // A little-endian length read big-endian is far larger than the chunk, so this tells the two apart.
        if (b.remaining() >= 5 && b.getInt(0) in 1..b.remaining() - 4) {
            while (b.remaining() >= 5) {
                val n = b.int
                if (n <= 0 || n > b.remaining()) {
                    if (odd == null) odd = chunk
                    return
                }
                val packet = ByteArray(n).also { b.get(it) }
                decodePacket(packet, clockMs, onSamples)
                clockMs += opusDurationUs(packet) / 1000
            }
            return
        }
        while (b.remaining() >= 16) {
            val at = b.position()
            b.order(ByteOrder.LITTLE_ENDIAN)
            val len = b.int
            val ms = b.int.toLong() and 0xFFFFFFFFL
            b.order(ByteOrder.BIG_ENDIAN)
            val opusLen = b.int
            b.int
            if (opusLen in 1..b.remaining()) {
                val packet = ByteArray(opusLen).also { b.get(it) }
                clockMs = ms
                decodePacket(packet, ms, onSamples)
            } else if (!grouped(b, at, len, ms, onSamples)) {
                if (odd == null) odd = chunk
                return
            }
        }
    }

    private fun grouped(
        b: ByteBuffer, at: Int, len: Int, ms: Long, onSamples: (samples: ShortArray, clockMs: Long) -> Unit,
    ): Boolean {
        val end = at + 4 + len
        if (len < GROUP_HEAD + 5 || end > b.limit()) return false
        b.order(ByteOrder.LITTLE_ENDIAN).position(at + 4 + GROUP_HEAD)
        val packets = ArrayList<ByteArray>()
        while (b.position() + 4 <= end) {
            val n = b.int
            if (n <= 0 || n > end - b.position()) return false
            packets += ByteArray(n).also { b.get(it) }
        }
        if (b.position() != end) return false
        var t = ms
        for (packet in packets) {
            clockMs = t
            decodePacket(packet, t, onSamples)
            t += opusDurationUs(packet) / 1000
        }
        return true
    }

    private fun decodePacket(packet: ByteArray, ms: Long, onSamples: (samples: ShortArray, clockMs: Long) -> Unit) {
        var t = ms
        runCatching {
            codec.decode16k(packet, ms * 1000, info, onDropped = { dropped++ }).forEach {
                onSamples(it, t)
                t += it.size * 1000L / 16_000
            }
        }
        // The real output format is known only once the codec has given audio.
        if (!formatSaid && t > ms) {
            formatSaid = true
            runCatching { pcmWords(codec.outputFormat) }.getOrNull()?.let { words ->
                if (words != "48000 Hz, 1 ch, 16-bit") onProblem("the phone's Opus decoder gives $words; converting it to 16 kHz")
            }
        }
    }

    /** The end of the stream: the frames the codec still holds. */
    @Synchronized
    fun drain(onSamples: (samples: ShortArray, clockMs: Long) -> Unit) {
        if (closed) return
        var t = clockMs
        runCatching {
            val i = codec.dequeueInputBuffer(2_000)
            if (i >= 0) codec.queueInputBuffer(i, 0, 0, clockMs * 1000, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            while (true) {
                val o = codec.dequeueOutputBuffer(info, 1_000)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) continue
                if (o < 0) break
                codec.pcm16k(o, info)?.let { pcm ->
                    onSamples(pcm, t)
                    t += pcm.size * 1000L / 16_000
                }
                codec.releaseOutputBuffer(o, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            }
        }
    }

    fun reportOdd() {
        if (dropped > 0) onProblem("$dropped microphone packets were dropped: the Opus decoder took no input")
        dropped = 0
        odd?.let { c ->
            odd = null
            onProblem("a microphone chunk of ${c.size} bytes did not parse: " + c.toHexString(0, minOf(64, c.size)))
        }
    }

    @Synchronized
    fun close() {
        if (closed) return
        closed = true
        runCatching { codec.stop() }
        codec.release()
    }

    private companion object {
        // A grouped record's head after its length: the time and five bytes not decoded yet.
        const val GROUP_HEAD = 9
    }
}

/** A recogniser language tag with a region, which the on-device models need. */
fun speechTag(locale: Locale): String = when {
    locale.country.isNotEmpty() -> locale.toLanguageTag()
    locale.language.isEmpty() -> "en-US"
    else -> ULocale.addLikelySubtags(ULocale.forLocale(locale)).country.let { if (it.isEmpty()) locale.language else "${locale.language}-$it" }
}

internal fun recognizeIntent(tag: String): Intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
    .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
    .putExtra(RecognizerIntent.EXTRA_LANGUAGE, tag)

/** One Opus packet through [opusDecoder], out as 16 kHz mono. A packet with no free input buffer is dropped: [onDropped]. */
internal fun MediaCodec.decode16k(packet: ByteArray, ptsUs: Long, info: MediaCodec.BufferInfo, onDropped: () -> Unit = {}): List<ShortArray> {
    val i = dequeueInputBuffer(5_000)
    if (i >= 0) {
        getInputBuffer(i)!!.apply { clear(); put(packet) }
        queueInputBuffer(i, 0, packet.size, ptsUs, 0)
    } else {
        onDropped()
    }
    val decoded = ArrayList<ShortArray>()
    while (true) {
        val o = dequeueOutputBuffer(info, 0)
        // A format change comes before the first buffer in the new format: read on.
        if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) continue
        if (o < 0) break
        pcm16k(o, info)?.let { decoded += it }
        releaseOutputBuffer(o, false)
    }
    return decoded
}

/**
 * Output buffer [o] as 16 kHz mono 16-bit, from whatever rate, channel count and sample format the codec reports:
 * decoders differ, and one read as the wrong format is noise to the model (#177).
 */
internal fun MediaCodec.pcm16k(o: Int, info: MediaCodec.BufferInfo): ShortArray? {
    val out = getOutputBuffer(o) ?: return null
    if (info.size <= 0) return null
    val format = getOutputFormat(o)
    val rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE, 48_000)
    val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT, 1).coerceAtLeast(1)
    val float = format.getInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT) == AudioFormat.ENCODING_PCM_FLOAT
    val b = out.duplicate().order(ByteOrder.nativeOrder())
    val width = if (float) 4 else 2
    val frames = info.size / width / channels
    fun sample(frame: Int, ch: Int): Float {
        val at = info.offset + (frame * channels + ch) * width
        return if (float) b.getFloat(at) * 32767f else b.getShort(at).toFloat()
    }
    // Each 16 kHz sample is the mean of the input frames it covers, all channels mixed.
    val step = rate / 16_000.0
    val n = (frames / step).toInt()
    return ShortArray(n) { k ->
        val from = (k * step).toInt()
        val to = ((k + 1) * step).toInt().coerceIn(from + 1, frames)
        var sum = 0f
        for (f in from until to) for (c in 0 until channels) sum += sample(f, c)
        (sum / ((to - from) * channels)).coerceIn(-32768f, 32767f).toInt().toShort()
    }
}

/** A decoder output format in words, for the log. */
internal fun pcmWords(f: MediaFormat): String {
    val encoding = when (f.getInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)) {
        AudioFormat.ENCODING_PCM_FLOAT -> "float"
        AudioFormat.ENCODING_PCM_16BIT -> "16-bit"
        else -> "encoding ${f.getInteger(MediaFormat.KEY_PCM_ENCODING)}"
    }
    return "${f.getInteger(MediaFormat.KEY_SAMPLE_RATE, 0)} Hz, ${f.getInteger(MediaFormat.KEY_CHANNEL_COUNT, 0)} ch, $encoding"
}

/** SILK wideband in an Opus decoder: an OpusHead for one channel at 16 kHz, no pre-skip, the usual pre-roll. */
internal fun opusDecoder(): MediaCodec {
    val head = ByteBuffer.allocate(19).order(ByteOrder.LITTLE_ENDIAN)
        .put("OpusHead".toByteArray()).put(1).put(1).putShort(0).putInt(16_000).putShort(0).put(0)
    head.flip()
    val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_OPUS, 48_000, 1).apply {
        setByteBuffer("csd-0", head)
        setByteBuffer("csd-1", ByteBuffer.allocate(8).order(ByteOrder.nativeOrder()).putLong(0).apply { flip() })
        setByteBuffer("csd-2", ByteBuffer.allocate(8).order(ByteOrder.nativeOrder()).putLong(80_000_000).apply { flip() })
        setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
    }
    return MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS).apply {
        configure(format, null, null, 0)
        start()
    }
}
