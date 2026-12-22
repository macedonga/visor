package com.macedonga.visor.core.assistant

import kotlin.concurrent.Volatile

/**
 * Unpacks and decodes the glasses' s0 Opus microphone stream to 16 kHz 16-bit mono PCM. Chunks carry repeated records
 * of either `[u32 LE len][u32 LE ms][u32 BE opus len][u32 BE range][opus]` (a follow-up or Live AI) or `[u32 BE len][opus]`
 * (a plain question, with no time: each packet's own length is counted). A bare record can also be
 * `[u32 BE len][u32 range][opus]`, len counting both. Audio-only glasses group their packets:
 * `[u32 LE len][u32 LE ms][5 bytes]`, then `[u32 LE opus len][opus]` up to len (#80).
 */
internal class MicOpusDecoder(private val codec: OpusDecoder, private val onProblem: (String) -> Unit) {
    private var odd: ByteArray? = null
    private var formatSaid = false
    private var dropped = 0

    // Where a bare record's Opus starts: 0 until the stream's first records choose, then 0 or past the range word.
    private var bareSkip = -1
    private var bareProbes = 0
    private var lastConfig = NO_CONFIG
    private var lastRangedConfig = NO_CONFIG
    @Volatile
    private var closed = false

    @Volatile
    var clockMs = 0L
        private set

    fun decode(chunk: ByteArray, onSamples: (samples: ShortArray, clockMs: Long) -> Unit): Unit = synchronized(this) {
        if (closed) return
        var at = 0
        // A little-endian length read big-endian is far larger than the chunk, so this tells the two apart.
        if (chunk.size >= 5 && chunk.be32At(0) in 1..chunk.size - 4) {
            while (chunk.size - at >= 5) {
                val n = chunk.be32At(at)
                at += 4
                if (n <= 0 || n > chunk.size - at) {
                    if (odd == null) odd = chunk
                    return
                }
                val packet = bareOpus(chunk.copyOfRange(at, at + n))
                at += n
                decodePacket(packet, clockMs, onSamples)
                clockMs += opusDurationUs(packet) / 1000
            }
            return
        }
        while (chunk.size - at >= 16) {
            val record = at
            val len = chunk.le32At(at)
            val ms = chunk.le32At(at + 4).toLong() and 0xFFFFFFFFL
            val opusLen = chunk.be32At(at + 8)
            at += 16
            if (opusLen in 1..chunk.size - at) {
                val packet = chunk.copyOfRange(at, at + opusLen)
                at += opusLen
                clockMs = ms
                decodePacket(packet, ms, onSamples)
            } else if (grouped(chunk, record, len, ms, onSamples)) {
                at = record + 4 + len
            } else {
                if (odd == null) odd = chunk
                return
            }
        }
    }

    /**
     * A bare record's Opus packet: the record, or what follows its range word. A stream's packets share one Opus
     * configuration, and a range word read as Opus has a new one each time. So the record stays as it is whenever it
     * reads as a packet like the one before; past the range word is taken only when it does not, and what follows
     * the range word reads as a packet like the one before did. The first [PROBES] records choose for the stream.
     */
    private fun bareOpus(record: ByteArray): ByteArray {
        if (bareSkip < 0) {
            val plain = opusConfig(record)
            val ranged = if (record.size > RANGE) opusConfig(record.copyOfRange(RANGE, record.size)) else NO_CONFIG
            when {
                plain != NO_CONFIG && (lastConfig == NO_CONFIG || plain == lastConfig) -> if (++bareProbes == PROBES) bareSkip = 0
                ranged != NO_CONFIG && ranged == lastRangedConfig -> bareSkip = RANGE
            }
            lastConfig = plain
            lastRangedConfig = ranged
        }
        return if (bareSkip == RANGE) record.copyOfRange(RANGE, record.size) else record
    }

    private fun grouped(
        chunk: ByteArray, record: Int, len: Int, ms: Long, onSamples: (samples: ShortArray, clockMs: Long) -> Unit,
    ): Boolean {
        val end = record + 4 + len
        if (len < GROUP_HEAD + 5 || end > chunk.size) return false
        var at = record + 4 + GROUP_HEAD
        val packets = ArrayList<ByteArray>()
        while (at + 4 <= end) {
            val n = chunk.le32At(at)
            at += 4
            if (n <= 0 || n > end - at) return false
            packets += chunk.copyOfRange(at, at + n)
            at += n
        }
        if (at != end) return false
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
            codec.decode(packet, ms * 1000, onDropped = { dropped++ }).forEach {
                onSamples(it, t)
                t += it.size * 1000L / 16_000
            }
        }
        // The real output format is known only once the codec has given audio.
        if (!formatSaid && t > ms) {
            formatSaid = true
            runCatching { codec.format() }.getOrNull()?.let { words ->
                if (words != "48000 Hz, 1 ch, 16-bit") onProblem("the phone's Opus decoder gives $words; converting it to 16 kHz")
            }
        }
    }

    /** The end of the stream: the frames the codec still holds. */
    fun drain(onSamples: (samples: ShortArray, clockMs: Long) -> Unit): Unit = synchronized(this) {
        if (closed) return
        var t = clockMs
        runCatching {
            codec.drain(clockMs * 1000) { pcm ->
                onSamples(pcm, t)
                t += pcm.size * 1000L / 16_000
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

    fun close(): Unit = synchronized(this) {
        if (closed) return
        closed = true
        codec.close()
    }

    private companion object {
        // A grouped record's head after its length: the time and five bytes not decoded yet.
        const val GROUP_HEAD = 9
        // A bare record's range word, before its Opus.
        const val RANGE = 4
        const val PROBES = 4
        const val NO_CONFIG = -1
    }
}

/**
 * The configuration and channels of [packet]'s TOC byte when it is a well-formed Opus packet (RFC 6716, 3.4) of 2.5 to
 * 120 ms, else -1.
 */
internal fun opusConfig(packet: ByteArray): Int {
    if (packet.isEmpty()) return -1
    val toc = packet[0].toInt() and 0xFF
    val size = packet.size
    val ok = when (toc and 3) {
        0 -> size - 1 <= MAX_FRAME
        1 -> (size - 1) % 2 == 0 && (size - 1) / 2 <= MAX_FRAME
        2 -> size >= 2 && run {
            val b = packet[1].toInt() and 0xFF
            val (first, head) = if (b < 252) b to 2 else if (size >= 3) (b + 4 * (packet[2].toInt() and 0xFF)) to 3 else return -1
            first <= size - head && size - head - first <= MAX_FRAME
        }
        else -> size >= 2 && (packet[1].toInt() and 0x3F) >= 1
    }
    val us = opusDurationUs(packet)
    return if (ok && us in 2_500..120_000) toc and 0xFC else -1
}

private const val MAX_FRAME = 1275

/** How long an Opus packet plays, from its TOC byte (RFC 6716, 3.1). */
internal fun opusDurationUs(packet: ByteArray): Long {
    if (packet.isEmpty()) return 0
    val toc = packet[0].toInt() and 0xFF
    val config = toc shr 3
    val frameUs = when {
        config < 12 -> longArrayOf(10_000, 20_000, 40_000, 60_000)[config and 3]
        config < 16 -> longArrayOf(10_000, 20_000)[config and 1]
        else -> longArrayOf(2_500, 5_000, 10_000, 20_000)[config and 3]
    }
    val frames = when (toc and 3) {
        0 -> 1
        1, 2 -> 2
        else -> if (packet.size > 1) packet[1].toInt() and 0x3F else 1
    }
    return frameUs * frames
}
