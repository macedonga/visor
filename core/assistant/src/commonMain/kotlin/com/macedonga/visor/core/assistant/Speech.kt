package com.macedonga.visor.core.assistant

// The phone's own hearing and voice. Both directions of a turn's audio are Opus on the assistant's stream channel, on
// either phone, so neither needs the phone's audio routes. The glasses hear a "Hey Meta" question and speak its answer
// themselves; the phone's hearing and voice serve the turns they leave to the server.

/** One Opus packet and how long it plays. */
class OpusPacket(val data: ByteArray, val durationUs: Long)

/** 16-bit mono PCM and its sample rate. */
class SpeechPcm(val samples: ShortArray, val rate: Int)

/** Why a cloud speech service gave no audio, in its own words where it gave any. */
class SpeechError(message: String) : Exception(message)

/**
 * The phone's hearing of the glasses' microphone: an Opus decoder, and a speech recogniser fed the decoded PCM.
 * Android's is GlassesEars over SpeechRecognizer and MediaCodec. An iPhone's takes an Opus decoder for [opusDecoder]
 * and a recogniser that reads PCM buffers for [ears]; [MicOpusDecoder] unpacks the stream for both.
 */
interface SpeechIn {
    /**
     * Ears for one microphone stream, in [locale]. Each utterance goes to [onUtterance] with when it began and ended
     * on the glasses' audio clock; [onDone] once the stream has ended and its words are out. With [keepAudio] the PCM
     * is kept for [Ears.wav], even where the phone cannot recognise speech. [onDeaf] when no more words will come
     * though the stream goes on.
     */
    fun ears(
        locale: Locale,
        onUtterance: (text: String, startMs: Long, endMs: Long) -> Unit,
        onProblem: (String) -> Unit,
        onDone: () -> Unit = {},
        keepAudio: Boolean = false,
        onDeaf: () -> Unit = {},
    ): Ears

    /** Fetches what recognising [locale] needs, ahead of the first question; asked once per language. */
    fun prepare(locale: Locale, note: (String) -> Unit)

    /** A decoder for the microphone's Opus: SILK wideband, one channel. Throws when the phone gives none. */
    fun opusDecoder(): OpusDecoder

    /**
     * [ms] from the glasses' microphone as the Bluetooth headset at [address], 16 kHz 16-bit mono PCM; null when they
     * are none to this phone. [peak] gets the loudest sample of each piece. Only the wake word's recordings fall back
     * to it, when the glasses' own stream brings next to no audio.
     */
    suspend fun headsetTake(address: String?, ms: Long, note: (String) -> Unit, peak: (Int) -> Unit): ByteArray?
}

/** The ears for one microphone stream. */
interface Ears {
    /** From now on audio is taken. */
    fun start()

    /** One chunk from the glasses' s0 microphone stream. */
    fun hear(chunk: ByteArray)

    /** 16 kHz 16-bit mono PCM, from the glasses' microphone as a headset rather than from s0. */
    fun hearPcm(samples: ShortArray)

    /** The stream ended: what is still to be recognised is, then the result comes. */
    fun finish()

    /** Everything stops now, results or not. */
    fun stop()

    /**
     * The recorded audio as 16 kHz 16-bit mono WAV: from [fromMs] to [toMs] when an utterance's span is given, else
     * everything heard since the last take. Null when shorter than [minMs] or silent.
     */
    fun wav(fromMs: Long? = null, toMs: Long? = null, minMs: Long = 200L): ByteArray?

    /** How long no speech has been heard after some, or null. */
    fun quietMs(): Long?

    /** Speech is being heard whose utterance has not been given yet. */
    val talking: Boolean
}

/** Opus packets, one at a time, to 16 kHz 16-bit mono PCM. */
interface OpusDecoder {
    /**
     * One packet in, at [ptsUs] on the stream's clock; the PCM that came out, which may be none yet. [onDropped] when
     * the decoder took no input.
     */
    fun decode(packet: ByteArray, ptsUs: Long = 0, onDropped: () -> Unit = {}): List<ShortArray>

    /** The end of the stream, at [ptsUs]: the PCM still held, to [onPcm]. */
    fun drain(ptsUs: Long, onPcm: (ShortArray) -> Unit)

    /** What comes out before it is made 16 kHz, in words for the log ("48000 Hz, 1 ch, 16-bit"); null when unknown. */
    fun format(): String?
    fun close()
}

/**
 * The phone's voice as audio the glasses play: 48 kHz mono Opus in 20 ms packets. Android's is Voice, over TextToSpeech
 * and MediaCodec. An iPhone's takes a synthesiser that writes PCM buffers and an Opus encoder.
 */
interface SpeechOut {
    /** [text] said in [locale]. */
    suspend fun speak(text: String, locale: Locale): List<OpusPacket>

    /** Audio synthesised elsewhere, such as by a cloud voice, as the same packets. */
    suspend fun encode(pcm: SpeechPcm): List<OpusPacket>

    /** An encoder for audio that comes in pieces at [rate], as a live model's does. Throws when the phone gives none. */
    fun encoder(rate: Int): OpusEncoder

    /** The language [text] is written in when it clearly differs from [fallback], so a reply is said in its own tongue. */
    suspend fun languageOf(text: String, fallback: Locale): Locale
}

/** Opus packets from PCM that comes in pieces. */
interface OpusEncoder {
    fun encode(samples: ShortArray): List<OpusPacket>

    /** The end of the audio: the packets still held. */
    fun finish(): List<OpusPacket>
    fun close()
}

/** 16-bit PCM WAV, mixed down to mono. Some engines and services leave the data size unset, so it runs to the end. */
internal fun parseWav(bytes: ByteArray): SpeechPcm {
    fun name(at: Int) = bytes.decodeToString(at, at + 4)
    fun short(at: Int): Int = (bytes[at].toInt() and 0xFF) or (bytes[at + 1].toInt() shl 8)
    check(bytes.size > 12 && name(0) == "RIFF" && name(8) == "WAVE") { "not a WAV file" }
    var at = 12
    var rate = 0
    var channels = 1
    var bits = 16
    while (at + 8 <= bytes.size) {
        val id = name(at)
        val size = bytes.le32At(at + 4)
        val body = at + 8
        if (id == "fmt " && body + 16 <= bytes.size) {
            channels = short(body + 2).coerceAtLeast(1)
            rate = bytes.le32At(body + 4)
            bits = short(body + 14)
        } else if (id == "data") {
            check(bits == 16 && rate > 0) { "the speech is $bits-bit at $rate Hz" }
            val end = if (size <= 0 || body + size > bytes.size) bytes.size else body + size
            val frames = (end - body) / (2 * channels)
            val out = ShortArray(frames)
            for (i in 0 until frames) {
                var sum = 0
                for (c in 0 until channels) sum += short(body + (i * channels + c) * 2)
                out[i] = (sum / channels).toShort()
            }
            return SpeechPcm(out, rate)
        }
        if (size < 0) break
        at = body + size + (size and 1)
    }
    error("the WAV has no data")
}

/** 16-bit mono PCM at 16 kHz in a RIFF WAVE container, for providers that take WAV audio input. */
internal fun wav16k(samples: ShortArray): ByteArray = wav16kHead(samples.size * 2) + le16(samples)

/** What stands before [dataBytes] of such PCM: 44 bytes. */
internal fun wav16kHead(dataBytes: Int): ByteArray =
    "RIFF".encodeToByteArray() + le32(36 + dataBytes) + "WAVEfmt ".encodeToByteArray() + le32(16) +
        le16(shortArrayOf(1, 1)) + le32(16_000) + le32(32_000) + le16(shortArrayOf(2, 16)) +
        "data".encodeToByteArray() + le32(dataBytes)

/** [samples] as bytes, each the lowest byte first. */
internal fun le16(samples: ShortArray): ByteArray {
    val out = ByteArray(samples.size * 2)
    for (i in samples.indices) {
        out[2 * i] = samples[i].toByte()
        out[2 * i + 1] = (samples[i].toInt() shr 8).toByte()
    }
    return out
}
