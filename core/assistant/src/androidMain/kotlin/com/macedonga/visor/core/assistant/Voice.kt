package com.macedonga.visor.core.assistant

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.view.textclassifier.TextClassificationManager
import android.view.textclassifier.TextLanguage
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Text to what the glasses play: the phone's own TextToSpeech, resampled to 48 kHz mono, encoded
 * to raw Opus packets by the platform encoder.
 */
class Voice(private val context: Context) : SpeechOut {

    private val lock = Mutex()
    private var tts: TextToSpeech? = null
    private val pending = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()

    suspend fun checkLanguage(locale: Locale) = lock.withLock {
        selectLanguage(ready(), locale)
    }

    override suspend fun speak(text: String, locale: Locale): List<OpusPacket> = lock.withLock {
        val wav = File(context.cacheDir, "assistant-tts.wav")
        synthesize(text, locale, wav)
        withContext(Dispatchers.Default) {
            val pcm = parseWav(wav.readBytes())
            encodeOpus(resample(pcm.samples, pcm.rate, 48_000))
        }
    }

    /** Audio synthesised elsewhere, such as by a cloud voice, as the same packets. */
    override suspend fun encode(pcm: SpeechPcm): List<OpusPacket> =
        withContext(Dispatchers.Default) { encodeOpus(resample(pcm.samples, pcm.rate, 48_000)) }

    override fun encoder(rate: Int): OpusEncoder = StreamingOpusEncoder(rate)

    /** The language [text] is written in when it clearly differs from [fallback], so a multilingual reply speaks in its own tongue. */
    override suspend fun languageOf(text: String, fallback: Locale): Locale = withContext(Dispatchers.Default) {
        if (text.isBlank()) return@withContext fallback
        val scripts = text.codePoints().mapToObj(Character.UnicodeScript::of).toArray()
        when {
            scripts.any { it == Character.UnicodeScript.HIRAGANA || it == Character.UnicodeScript.KATAKANA } ->
                return@withContext if (fallback.language == "ja") fallback else Locale.JAPANESE
            scripts.any { it == Character.UnicodeScript.HANGUL } ->
                return@withContext if (fallback.language == "ko") fallback else Locale.KOREAN
            scripts.any { it == Character.UnicodeScript.HAN } ->
                return@withContext if (fallback.language == "zh") fallback else Locale.SIMPLIFIED_CHINESE
            scripts.any { it == Character.UnicodeScript.CYRILLIC } ->
                if (fallback.language !in setOf("ru", "uk")) return@withContext Locale.forLanguageTag("ru-RU")
            scripts.any { it == Character.UnicodeScript.ARABIC } ->
                return@withContext if (fallback.language == "ar") fallback else Locale.forLanguageTag("ar-SA")
            scripts.any { it == Character.UnicodeScript.HEBREW } ->
                return@withContext if (fallback.language == "he") fallback else Locale.forLanguageTag("he-IL")
            scripts.any { it == Character.UnicodeScript.DEVANAGARI } ->
                return@withContext if (fallback.language == "hi") fallback else Locale.forLanguageTag("hi-IN")
            scripts.any { it == Character.UnicodeScript.THAI } ->
                return@withContext if (fallback.language == "th") fallback else Locale.forLanguageTag("th-TH")
            scripts.any { it == Character.UnicodeScript.GREEK } ->
                return@withContext if (fallback.language == "el") fallback else Locale.forLanguageTag("el-GR")
        }
        if (text.length < 12) return@withContext fallback
        runCatching {
            val detected = context.getSystemService(TextClassificationManager::class.java)?.textClassifier
                ?.detectLanguage(TextLanguage.Request.Builder(text).build()) ?: return@withContext fallback
            if (detected.localeHypothesisCount == 0) return@withContext fallback
            val top = detected.getLocale(0)
            if (detected.getConfidenceScore(top) >= 0.75f) top.toLocale() else fallback
        }.getOrDefault(fallback)
    }

    private suspend fun synthesize(text: String, locale: Locale, out: File) {
        val engine = ready()
        if (engine.isLanguageAvailable(locale) >= TextToSpeech.LANG_AVAILABLE) engine.language = locale
        val id = UUID.randomUUID().toString()
        val done = CompletableDeferred<Boolean>().also { pending[id] = it }
        out.delete()
        val ok = try {
            check(engine.synthesizeToFile(text, Bundle(), out, id) == TextToSpeech.SUCCESS) { "the phone's text to speech refused the sentence" }
            withTimeout(15_000) { done.await() }
        } finally {
            pending.remove(id)
            // Given up: the engine would finish it before it says anything else.
            if (!done.isCompleted) engine.stop()
        }
        check(ok && out.length() > 44) { "the phone's text to speech failed" }
    }

    private fun selectLanguage(engine: TextToSpeech, locale: Locale) {
        val required = if (locale.language == "zh") TextToSpeech.LANG_COUNTRY_AVAILABLE else TextToSpeech.LANG_AVAILABLE
        if (engine.isLanguageAvailable(locale) < required || engine.setLanguage(locale) < required) {
            throw PhoneSpeechException(PhoneSpeech.NO_VOICE, "the phone has no text-to-speech voice for ${locale.toLanguageTag()}")
        }
    }

    private suspend fun ready(): TextToSpeech {
        tts?.let { return it }
        val initialized = CompletableDeferred<Int>()
        val engine = TextToSpeech(context) { initialized.complete(it) }
        try {
            val status = withTimeoutOrNull(10_000) { initialized.await() }
                ?: error("the phone's text to speech did not start")
            check(status == TextToSpeech.SUCCESS) { "the phone has no working text to speech" }
        } catch (error: Exception) {
            engine.shutdown()
            throw error
        }
        engine.setOnUtteranceProgressListener(
            object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String) = Unit
                override fun onDone(utteranceId: String) {
                    pending[utteranceId]?.complete(true)
                }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String) {
                    pending[utteranceId]?.complete(false)
                }

                override fun onError(utteranceId: String, errorCode: Int) {
                    pending[utteranceId]?.complete(false)
                }
            },
        )
        tts = engine
        return engine
    }

    fun close() {
        tts?.shutdown()
        tts = null
    }

    private fun resample(input: ShortArray, from: Int, to: Int): ShortArray {
        if (from == to) return input
        val n = (input.size.toLong() * to / from).toInt()
        val out = ShortArray(n)
        for (i in 0 until n) {
            val pos = i.toDouble() * from / to
            val j = pos.toInt()
            val frac = pos - j
            val a = input[minOf(j, input.size - 1)]
            val c = input[minOf(j + 1, input.size - 1)]
            out[i] = (a + (c - a) * frac).toInt().toShort()
        }
        return out
    }

    /** The platform Opus encoder, codec config left out. It drains every ready packet each pass and waits only once all input is in. */
    private fun encodeOpus(pcm: ShortArray): List<OpusPacket> {
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_OPUS, 48_000, 1).apply {
            setInteger(MediaFormat.KEY_BIT_RATE, 32_000)
        }
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS)
        val packets = ArrayList<OpusPacket>()
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            val bytes = ByteBuffer.allocate(pcm.size * 2).order(ByteOrder.LITTLE_ENDIAN)
            pcm.forEach { bytes.putShort(it) }
            val raw = bytes.array()
            var fed = 0
            var inputDone = false
            val info = MediaCodec.BufferInfo()
            var finished = false
            while (!finished) {
                if (!inputDone) {
                    val index = codec.dequeueInputBuffer(1_000)
                    if (index >= 0) {
                        val buffer = checkNotNull(codec.getInputBuffer(index))
                        val take = minOf(buffer.capacity(), raw.size - fed) and 1.inv()
                        val pts = fed / 2 * 1_000_000L / 48_000
                        if (take <= 0) {
                            codec.queueInputBuffer(index, 0, 0, pts, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            buffer.clear()
                            buffer.put(raw, fed, take)
                            codec.queueInputBuffer(index, 0, take, pts, 0)
                            fed += take
                        }
                    }
                }
                // Waiting up to 10 ms for each 20 ms packet made encoding run at about real time.
                while (true) {
                    val out = codec.dequeueOutputBuffer(info, if (inputDone) 10_000 else 0)
                    if (out < 0) break
                    val buffer = checkNotNull(codec.getOutputBuffer(out))
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && info.size > 0) {
                        val data = ByteArray(info.size)
                        buffer.position(info.offset)
                        buffer.get(data)
                        packets += OpusPacket(data, opusDurationUs(data))
                    }
                    codec.releaseOutputBuffer(out, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                        finished = true
                        break
                    }
                }
            }
        } finally {
            runCatching { codec.stop() }
            codec.release()
        }
        return packets
    }
}

/** Says [line] in the chosen answer voice on this phone's speaker: no model and no glasses. */
suspend fun previewSpeech(config: AssistantConfig, line: String) {
    val token = SpeechPreviewGate.bindPreview(kotlin.coroutines.coroutineContext[kotlinx.coroutines.Job])
    try {
        val pcm = previewAnswerSpeech(config, line, token)
        playAloud(pcm, token)
    } finally {
        clearSpeechPreview(token)
    }
}

/** Previous cloud voice on this phone's speaker, separate from answer-speech preview. */
suspend fun previewCloudSpeech(config: AssistantConfig, line: String) {
    if (SpeechPreviewGate.answerActive) throw kotlinx.coroutines.CancellationException("answer speaking")
    val token = SpeechPreviewGate.bindPreview(kotlin.coroutines.coroutineContext[kotlinx.coroutines.Job])
    try {
        playAloud(cloudSpeech(config, line), token)
    } finally {
        clearSpeechPreview(token)
    }
}

/** [pcm] on this phone's own speaker, until it has played. */
suspend fun playAloud(pcm: SpeechPcm, previewToken: Int = 0) {
    check(pcm.samples.isNotEmpty()) { "the speech is empty" }
    val track = AudioTrack.Builder()
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
        .setAudioFormat(
            AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(pcm.rate)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build(),
        )
        .setTransferMode(AudioTrack.MODE_STATIC)
        .setBufferSizeInBytes(pcm.samples.size * 2)
        .build()
    if (previewToken != 0) bindSpeechPreviewStop(previewToken) { runCatching { track.pause(); track.flush(); track.stop() } }
    try {
        track.write(pcm.samples, 0, pcm.samples.size)
        if (previewToken != 0 && !startSpeechPreviewPlayback(previewToken) { track.play() }) {
            throw kotlinx.coroutines.CancellationException("preview cancelled")
        } else if (previewToken == 0) {
            track.play()
        }
        delay(pcm.samples.size * 1000L / pcm.rate + 300)
    } finally {
        runCatching { track.stop() }
        track.release()
    }
}

/**
 * Incremental Opus encoder for streaming model audio onto s0 as 20 ms 48 kHz mono packets while chunks still arrive.
 */
internal class StreamingOpusEncoder(fromRate: Int) : OpusEncoder {
    private val resampler = PcmResampler(fromRate, RATE)
    private val info = MediaCodec.BufferInfo()
    private val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS).apply {
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_OPUS, RATE, 1).apply {
            setInteger(MediaFormat.KEY_BIT_RATE, 32_000)
        }
        configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        start()
    }
    private var pending = ByteArray(0)
    private var fedBytes = 0L
    private var closed = false

    @Synchronized
    override fun encode(samples: ShortArray): List<OpusPacket> {
        if (closed || samples.isEmpty()) return emptyList()
        val resampled = resampler.push(samples)
        if (resampled.isEmpty()) return emptyList()
        pending += pcmToBytes(resampled)
        val packets = ArrayList<OpusPacket>()
        var offset = 0
        while (pending.size - offset >= FRAME_BYTES) {
            feed(pending, offset, FRAME_BYTES, eos = false, packets)
            offset += FRAME_BYTES
        }
        if (offset > 0) pending = pending.copyOfRange(offset, pending.size)
        drain(packets, 0)
        return packets
    }

    @Synchronized
    override fun finish(): List<OpusPacket> {
        if (closed) return emptyList()
        val tail = resampler.flush()
        if (tail.isNotEmpty()) pending += pcmToBytes(tail)
        val packets = ArrayList<OpusPacket>()
        var offset = 0
        while (offset < pending.size) {
            val take = minOf(FRAME_BYTES, pending.size - offset) and 1.inv()
            if (take <= 0) break
            feed(pending, offset, take, eos = false, packets)
            offset += take
        }
        pending = ByteArray(0)
        feed(ByteArray(0), 0, 0, eos = true, packets)
        var spins = 0
        while (spins++ < 40) {
            if (drain(packets, 5_000)) break
        }
        return packets
    }

    private fun feed(bytes: ByteArray, offset: Int, length: Int, eos: Boolean, packets: MutableList<OpusPacket>) {
        var tries = 0
        while (tries++ < 40) {
            val index = codec.dequeueInputBuffer(5_000)
            if (index >= 0) {
                val buffer = checkNotNull(codec.getInputBuffer(index))
                buffer.clear()
                val take = minOf(buffer.capacity(), length) and 1.inv()
                if (take > 0) buffer.put(bytes, offset, take)
                val pts = fedBytes / 2 * 1_000_000L / RATE
                fedBytes += take
                codec.queueInputBuffer(index, 0, take, pts, if (eos) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                drain(packets, 0)
                return
            }
            drain(packets, 5_000)
        }
    }

    /** True once the encoder signals end of stream. */
    private fun drain(packets: MutableList<OpusPacket>, timeoutUs: Long): Boolean {
        while (true) {
            val out = codec.dequeueOutputBuffer(info, timeoutUs)
            if (out < 0) return false
            val buffer = codec.getOutputBuffer(out)
            if (buffer != null && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && info.size > 0) {
                val data = ByteArray(info.size)
                buffer.position(info.offset)
                buffer.get(data)
                packets += OpusPacket(data, opusDurationUs(data))
            }
            val done = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
            codec.releaseOutputBuffer(out, false)
            if (done) return true
        }
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        runCatching { codec.stop() }
        codec.release()
    }

    private companion object {
        const val RATE = 48_000
        // 20 ms of 16-bit mono PCM at 48 kHz.
        const val FRAME_BYTES = 960 * 2
    }
}
