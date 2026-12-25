@file:OptIn(ExperimentalForeignApi::class)

package com.macedonga.visor.core.assistant

import com.macedonga.visor.core.media.PhoneAudio
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.get
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import platform.AVFAudio.AVAudioBuffer
import platform.AVFAudio.AVAudioPCMBuffer
import platform.AVFAudio.AVAudioPCMFormatFloat32
import platform.AVFAudio.AVAudioPCMFormatInt16
import platform.AVFAudio.AVSpeechBoundary
import platform.AVFAudio.AVSpeechSynthesisVoice
import platform.AVFAudio.AVSpeechSynthesizer
import platform.AVFAudio.AVSpeechUtterance
import platform.Foundation.NSDate
import platform.Foundation.NSNumber
import platform.Foundation.timeIntervalSince1970
import platform.NaturalLanguage.NLLanguageRecognizer

/**
 * Text to what the glasses play: the iPhone's own voice (AVSpeechSynthesizer) written to PCM, then 48 kHz mono Opus
 * through [AppleOpusEncoder], as Android's Voice does with TextToSpeech and MediaCodec.
 */
class PhoneVoice : SpeechOut {
    private val lock = Mutex()
    private var synthesizer: AVSpeechSynthesizer? = null

    override suspend fun speak(text: String, locale: Locale): List<OpusPacket> = lock.withLock {
        // The voice is written, not played, but the session is kept so nothing ends it midway.
        PhoneAudio.keep()
        val pcm = try {
            synthesize(text, locale)
        } finally {
            PhoneAudio.give()
        }
        withContext(Dispatchers.Default) { appleOpus(pcm) }
    }

    override suspend fun encode(pcm: SpeechPcm): List<OpusPacket> = withContext(Dispatchers.Default) { appleOpus(pcm) }

    override fun encoder(rate: Int): OpusEncoder = AppleOpusEncoder(rate)

    override suspend fun languageOf(text: String, fallback: Locale): Locale = withContext(Dispatchers.Default) {
        if (text.isBlank()) return@withContext fallback
        scriptLanguage(text, fallback)?.let { return@withContext it }
        if (text.length < 12) return@withContext fallback
        val recognizer = NLLanguageRecognizer()
        recognizer.processString(text)
        val (language, score) = recognizer.languageHypothesesWithMaximum(1u).entries.firstOrNull()
            ?.let { (it.key as? String) to ((it.value as? NSNumber)?.doubleValue ?: 0.0) } ?: return@withContext fallback
        if (language != null && score >= 0.75) localeOf(language) else fallback
    }

    /** [text] in [locale]'s voice, or the phone's usual one when it has none for it. */
    private suspend fun synthesize(text: String, locale: Locale): SpeechPcm {
        val pieces = ArrayList<ShortArray>()
        var rate = 0
        var lastAt = 0L
        val done = CompletableDeferred<Unit>()
        withContext(Dispatchers.Main) {
            val engine = synthesizer ?: AVSpeechSynthesizer().also { synthesizer = it }
            val utterance = AVSpeechUtterance(string = text)
            (AVSpeechSynthesisVoice.voiceWithLanguage(locale.toLanguageTag())
                ?: AVSpeechSynthesisVoice.voiceWithLanguage(locale.language))?.let { utterance.voice = it }
            // Each buffer as it is made; an empty one is the end.
            engine.writeUtterance(utterance) { buffer: AVAudioBuffer? ->
                val pcm = buffer as? AVAudioPCMBuffer
                if (pcm == null || pcm.frameLength == 0u) {
                    done.complete(Unit)
                } else {
                    val samples = pcm.samples()
                    synchronized(pieces) {
                        rate = pcm.format.sampleRate.toInt()
                        pieces += samples
                        lastAt = clockMs()
                    }
                }
            }
        }
        // The end is an empty buffer; should it not come, a pause after the last buffer ends it too.
        try {
            withTimeoutOrNull(SYNTH_MS) {
                while (!done.isCompleted && synchronized(pieces) { lastAt == 0L || clockMs() - lastAt < IDLE_MS }) delay(50)
            }
        } finally {
            // Given up: it would finish this before it says anything else.
            if (!done.isCompleted) withContext(NonCancellable + Dispatchers.Main) { synthesizer?.stopSpeakingAtBoundary(AVSpeechBoundary.AVSpeechBoundaryImmediate) }
        }
        return synchronized(pieces) {
            val all = ShortArray(pieces.sumOf { it.size })
            var at = 0
            for (p in pieces) {
                p.copyInto(all, at)
                at += p.size
            }
            check(all.isNotEmpty() && rate > 0) { "the phone's text to speech failed" }
            SpeechPcm(all, rate)
        }
    }

    private companion object {
        const val SYNTH_MS = 15_000L
        const val IDLE_MS = 1_500L
    }
}

/** The first channel of a PCM buffer as 16-bit samples. */
internal fun AVAudioPCMBuffer.samples(): ShortArray {
    val n = frameLength.toInt()
    return when (format.commonFormat) {
        AVAudioPCMFormatFloat32 -> floatChannelData?.get(0)?.let { ch ->
            ShortArray(n) { (ch[it] * 32767f).coerceIn(-32768f, 32767f).toInt().toShort() }
        }
        AVAudioPCMFormatInt16 -> int16ChannelData?.get(0)?.let { ch -> ShortArray(n) { ch[it] } }
        else -> null
    } ?: ShortArray(0)
}

/** The language a script alone gives away, as Android's Voice reads it; null for the rest. */
private fun scriptLanguage(text: String, fallback: Locale): Locale? {
    fun has(vararg ranges: IntRange) = text.any { c -> ranges.any { c.code in it } }
    fun keep(code: String, other: String) = if (fallback.language == code) fallback else localeOf(other)
    return when {
        has(0x3040..0x30FF, 0x31F0..0x31FF) -> keep("ja", "ja")
        has(0xAC00..0xD7AF, 0x1100..0x11FF, 0x3130..0x318F) -> keep("ko", "ko")
        has(0x4E00..0x9FFF, 0x3400..0x4DBF) -> keep("zh", "zh-CN")
        has(0x0400..0x04FF) -> if (fallback.language !in setOf("ru", "uk")) localeOf("ru-RU") else null
        has(0x0600..0x06FF) -> keep("ar", "ar-SA")
        has(0x0590..0x05FF) -> keep("he", "he-IL")
        has(0x0900..0x097F) -> keep("hi", "hi-IN")
        has(0x0E00..0x0E7F) -> keep("th", "th-TH")
        has(0x0370..0x03FF) -> keep("el", "el-GR")
        else -> null
    }
}

private fun clockMs(): Long = (NSDate().timeIntervalSince1970 * 1000).toLong()
