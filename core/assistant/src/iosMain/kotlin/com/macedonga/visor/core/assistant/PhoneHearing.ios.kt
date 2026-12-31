@file:OptIn(ExperimentalForeignApi::class)

package com.macedonga.visor.core.assistant

import kotlin.concurrent.Volatile
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.get
import kotlinx.cinterop.set
import platform.AVFAudio.AVAudioFormat
import platform.AVFAudio.AVAudioPCMBuffer
import platform.AVFAudio.AVAudioPCMFormatFloat32
import platform.Foundation.NSDate
import platform.Foundation.NSLocale
import platform.Foundation.currentLocale
import platform.Foundation.localeIdentifier
import platform.Foundation.countryCode
import platform.Foundation.timeIntervalSince1970
import platform.Speech.SFSpeechAudioBufferRecognitionRequest
import platform.Speech.SFSpeechRecognitionResult
import platform.Speech.SFSpeechRecognitionTask
import platform.Speech.SFSpeechRecognizer
import platform.Speech.SFSpeechRecognizerAuthorizationStatus
import platform.Speech.SFTranscriptionSegment
import platform.darwin.dispatch_after
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue
import platform.darwin.dispatch_time
import platform.darwin.DISPATCH_TIME_NOW

/**
 * The iPhone's hearing of the glasses' microphone: [AppleOpusDecoder] for the Opus, SFSpeechRecognizer for the words,
 * as Android's GlassesEars does with MediaCodec and SpeechRecognizer.
 */
class PhoneHearing : SpeechIn {
    override fun ears(
        locale: Locale,
        onUtterance: (text: String, startMs: Long, endMs: Long) -> Unit,
        onProblem: (String) -> Unit,
        onDone: () -> Unit,
        keepAudio: Boolean,
        onDeaf: () -> Unit,
    ): Ears = RecognizerEars(locale, onUtterance, onProblem, onDone, keepAudio, onDeaf)

    // iOS holds its speech models itself: nothing is fetched, only said when the language has none.
    override fun prepare(locale: Locale, note: (String) -> Unit) {
        if (recognizerFor(locale) == null) note("this phone has no speech recognition for ${locale.toLanguageTag()}")
    }

    override fun opusDecoder(): OpusDecoder = AppleOpusDecoder()

    override suspend fun headsetTake(address: String?, ms: Long, note: (String) -> Unit, peak: (Int) -> Unit): ByteArray? =
        headsetTake(ms, note, peak)
}

/** The recogniser for [locale]: its own region, else the phone's, else any the phone has for the language. */
internal fun recognizerFor(locale: Locale): SFSpeechRecognizer? {
    val tag = locale.toLanguageTag()
    val held = SFSpeechRecognizer.supportedLocales().mapNotNull { (it as? NSLocale)?.localeIdentifier?.replace('_', '-') }
    val language = locale.language
    val pick = held.firstOrNull { it.equals(tag, ignoreCase = true) }
        ?: NSLocale.currentLocale.countryCode?.let { region -> held.firstOrNull { it.equals("$language-$region", ignoreCase = true) } }
        ?: held.firstOrNull { it.substringBefore('-').equals(language, ignoreCase = true) }
        ?: return null
    return SFSpeechRecognizer(locale = NSLocale(localeIdentifier = pick))
}

internal fun speechAllowed(): Boolean = SFSpeechRecognizer.authorizationStatus() == SFSpeechRecognizerAuthorizationStatus.SFSpeechRecognizerAuthorizationStatusAuthorized

private fun nowMs(): Long = (NSDate().timeIntervalSince1970 * 1000).toLong()

private fun onMain(block: () -> Unit) = dispatch_async(dispatch_get_main_queue(), block)

/**
 * One microphone stream heard: the decoded 16 kHz audio fed to a recognition request, one request an utterance. An
 * utterance ends once its words have not changed for [PAUSE_MS], or with the stream; the next opens a new request.
 * The requests are handled on the main queue, where the recogniser answers.
 */
private class RecognizerEars(
    private val locale: Locale,
    private val onUtterance: (text: String, startMs: Long, endMs: Long) -> Unit,
    private val onProblem: (String) -> Unit,
    private val onDone: () -> Unit,
    private val keepAudio: Boolean,
    private val onDeaf: () -> Unit,
) : Ears {
    private val recorded = Recording()
    @Volatile private var decoder: MicOpusDecoder? = null
    private var recognizer: SFSpeechRecognizer? = null
    private val format = AVAudioFormat(commonFormat = AVAudioPCMFormatFloat32, sampleRate = RATE.toDouble(), channels = 1u, interleaved = false)

    // The request being fed, where on the glasses' clock its audio began, and its words so far.
    private var request: SFSpeechAudioBufferRecognitionRequest? = null
    private var task: SFSpeechRecognitionTask? = null
    private var requestFromMs = 0L
    private var words = ""
    private var spanMs: LongRange? = null
    private var failed = false

    @Volatile private var accepting = false
    @Volatile private var recognizing = false
    @Volatile private var closed = false
    @Volatile private var headsetMs = 0L
    private val clockMs: Long get() = (decoder?.clockMs ?: 0L) + headsetMs
    // When the words last changed, while there are some.
    @Volatile private var changedAt = 0L

    override fun quietMs(): Long? = changedAt.takeIf { it > 0 }?.let { nowMs() - it }

    override val talking: Boolean get() = changedAt > 0

    override fun start() {
        if (accepting || closed) return
        val r = if (speechAllowed()) recognizerFor(locale)?.takeIf { it.isAvailable() } else null
        if (r == null) onDeaf()
        if (r == null && !keepAudio) {
            onProblem(if (!speechAllowed()) "speech recognition is not allowed; allow it under Meta AI" else "this phone has no speech recognition for ${locale.toLanguageTag()}")
            return
        }
        decoder = runCatching { MicOpusDecoder(AppleOpusDecoder(), onProblem) }.getOrElse {
            onProblem("no Opus decoder: ${it.message}")
            return
        }
        recognizer = r
        accepting = true
        recognizing = r != null
    }

    override fun hear(chunk: ByteArray) {
        if (!accepting) return
        decoder?.decode(chunk, ::take)
    }

    override fun hearPcm(samples: ShortArray) {
        if (!accepting) return
        take(samples, headsetMs)
        headsetMs += samples.size * 1000L / RATE
    }

    private fun take(samples: ShortArray, ms: Long) {
        if (samples.isEmpty()) return
        if (keepAudio) recorded.keep(samples, ms)
        if (!recognizing) return
        val buffer = AVAudioPCMBuffer(pCMFormat = format, frameCapacity = samples.size.toUInt())
        buffer.frameLength = samples.size.toUInt()
        val channel = buffer.floatChannelData?.get(0) ?: return
        for (i in samples.indices) channel[i] = samples[i] / 32768f
        onMain {
            if (!closed && recognizing) (request ?: open(ms)).appendAudioPCMBuffer(buffer)
        }
    }

    /** A request for the next utterance, its audio from [ms] on the glasses' clock. */
    private fun open(ms: Long): SFSpeechAudioBufferRecognitionRequest {
        val r = checkNotNull(recognizer)
        val req = SFSpeechAudioBufferRecognitionRequest().apply {
            shouldReportPartialResults = true
            // On the phone when it holds the language, else Apple's recogniser.
            if (r.supportsOnDeviceRecognition) requiresOnDeviceRecognition = true
        }
        request = req
        requestFromMs = ms
        words = ""
        spanMs = null
        task = r.recognitionTaskWithRequest(req) { result: SFSpeechRecognitionResult?, error ->
            if (request === req) {
                if (result != null) heard(req, result)
                if (result?.isFinal() == true || error != null) {
                    // Silence ends a request with an error and no words; any other error is said once.
                    if (error != null && words.isEmpty() && !failed && error.code != NO_SPEECH) {
                        failed = true
                        onProblem("speech recognition for ${locale.toLanguageTag()}: ${error.localizedDescription}")
                    }
                    utterance()
                }
            }
        }
        return req
    }

    private fun heard(req: SFSpeechAudioBufferRecognitionRequest, result: SFSpeechRecognitionResult) {
        val text = result.bestTranscription.formattedString.trim()
        if (text.isEmpty() || text == words) return
        words = text
        val at = nowMs()
        changedAt = at
        val segments = result.bestTranscription.segments.mapNotNull { it as? SFTranscriptionSegment }
        spanMs = if (segments.isEmpty()) null else {
            val from = requestFromMs + (segments.first().timestamp * 1000).toLong()
            val to = requestFromMs + ((segments.last().timestamp + segments.last().duration) * 1000).toLong()
            from..maxOf(from, to)
        }
        // The utterance ends when its words stop changing.
        dispatch_after(dispatch_time(DISPATCH_TIME_NOW, PAUSE_MS * 1_000_000), dispatch_get_main_queue()) {
            if (changedAt == at && request === req) req.endAudio()
        }
    }

    /** The request's words, if any, as one utterance; the next audio opens the next request. */
    private fun utterance() {
        val text = words
        val span = spanMs
        request = null
        task = null
        words = ""
        spanMs = null
        changedAt = 0L
        val end = clockMs
        if (text.isNotEmpty()) onUtterance(text, span?.first ?: end, span?.last ?: end)
        if (!accepting) close()
    }

    override fun finish() {
        if (!accepting) return
        accepting = false
        decoder?.drain(::take)
        decoder?.reportOdd()
        // After the audio still queued for the request.
        onMain { request?.endAudio() ?: close() }
    }

    override fun stop() {
        accepting = false
        onMain {
            task?.cancel()
            close()
        }
    }

    override fun wav(fromMs: Long?, toMs: Long?, minMs: Long): ByteArray? = recorded.wav(fromMs, toMs, minMs)

    private fun close() {
        if (closed) return
        closed = true
        recognizing = false
        request = null
        task = null
        decoder?.close()
        decoder = null
        onDone()
    }

    private companion object {
        const val RATE = 16_000
        const val PAUSE_MS = 1_200L
        // The recogniser's "no speech detected".
        const val NO_SPEECH = 1110L
    }
}

/** The audio of one stream, kept for [wav] as Android's GlassesEars keeps it. */
internal class Recording {
    private class Piece(val atMs: Long, val samples: ShortArray)
    private val recorded = ArrayDeque<Piece>()
    private var recordedSamples = 0
    private var takenUntilMs = Long.MIN_VALUE

    fun keep(samples: ShortArray, ms: Long) = synchronized(this) {
        recorded.addLast(Piece(ms, samples))
        recordedSamples += samples.size
        while (recordedSamples > MAX_RECORDED_SAMPLES && recorded.size > 1) recordedSamples -= recorded.removeFirst().samples.size
    }

    fun wav(fromMs: Long?, toMs: Long?, minMs: Long): ByteArray? {
        val samples = synchronized(this) {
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

    private companion object {
        const val RATE = 16_000
        const val PRE_ROLL_MS = 500L
        const val MAX_UTTERANCE_MS = 15_000L
        const val MAX_RECORDED_SAMPLES = 30 * RATE
        const val SILENCE_FLOOR = 150
    }
}
