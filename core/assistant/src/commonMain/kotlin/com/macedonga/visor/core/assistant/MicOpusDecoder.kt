package com.macedonga.visor.core.assistant

import kotlin.concurrent.Volatile

/**
 * Unpacks and decodes the glasses' s0 Opus microphone stream to 16 kHz 16-bit mono PCM: [MicRecords] cuts the chunks
 * into packets, and a packet that carries two microphones as two Opus streams plays the first.
 */
internal class MicOpusDecoder(private val codec: OpusDecoder, private val onProblem: (String) -> Unit) {
    private val records = MicRecords()
    private var formatSaid = false
    private var dropped = 0

    // The Opus streams in each packet: 0 until the stream's first packets, held meanwhile, have told.
    private var streams = 0
    private val held = ArrayList<MicPacket>()
    @Volatile
    private var closed = false

    @Volatile
    var clockMs = 0L
        private set

    fun decode(chunk: ByteArray, onSamples: (samples: ShortArray, clockMs: Long) -> Unit): Unit = synchronized(this) {
        if (!closed) decode(records.packets(chunk), onSamples)
    }

    fun decode(packets: List<MicPacket>, onSamples: (samples: ShortArray, clockMs: Long) -> Unit): Unit = synchronized(this) {
        if (closed) return
        for (packet in packets) {
            if (streams == 0) {
                held += packet
                val two = firstOpusStream(packet.opus) != null
                if (two && held.size < PROBES) continue
                streams = if (two) 2 else 1
                if (two) onProblem("the glasses' microphone sends two streams; the first is heard")
                playHeld(onSamples)
            } else {
                play(packet, onSamples)
            }
        }
    }

    private fun playHeld(onSamples: (samples: ShortArray, clockMs: Long) -> Unit) {
        held.forEach { play(it, onSamples) }
        held.clear()
    }

    private fun play(packet: MicPacket, onSamples: (samples: ShortArray, clockMs: Long) -> Unit) {
        val opus = if (streams == 2) firstOpusStream(packet.opus) ?: packet.opus else packet.opus
        if (packet.ms != null) clockMs = packet.ms
        decodePacket(opus, clockMs, onSamples)
        if (packet.ms == null) clockMs += opusDurationUs(opus) / 1000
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
        playHeld(onSamples)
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
        records.takeOdd()?.let { c ->
            onProblem("a microphone chunk of ${c.size} bytes did not parse: " + c.toHexString(0, minOf(64, c.size)))
        }
    }

    fun close(): Unit = synchronized(this) {
        if (closed) return
        closed = true
        codec.close()
    }

    private companion object {
        const val PROBES = 4
    }
}

/** One Opus packet of the microphone's, and the glasses' time for it when its record gives one. */
internal class MicPacket(val opus: ByteArray, val ms: Long?)

/**
 * Cuts the microphone's chunks into Opus packets. Chunks carry repeated records of either
 * `[u32 LE len][u32 LE ms][u32 BE opus len][u32 BE range][opus]` (a follow-up or Live AI) or `[u32 BE len][opus]`
 * (a plain question, with no time: each packet's own length is counted). A bare record can also be
 * `[u32 BE len][u32 range][opus]`, len counting both, or on 2024 firmware only the Opus (#288). Audio-only glasses
 * group their packets: `[u32 LE len][u32 LE ms][5 bytes]`, then `[u32 LE opus len][opus]` up to len (#80), or
 * `[u32 LE len][u32 LE ms][1 byte][u32 BE rest]`, then `[u32 BE opus len][u32 BE range][opus]` up to len (#201). A record
 * cut at a chunk's end goes on in the next one, and after bytes that are no record the next record is looked for.
 */
internal class MicRecords {
    // A record cut at the last chunk's end, waiting for the rest of it.
    private var rest = ByteArray(0)
    private var odd: ByteArray? = null

    // Where a bare record's Opus starts: 0 until the stream's first records choose, then 0 or past the range word.
    private var bareSkip = -1
    private var bareProbes = 0
    private var lastConfig = NO_CONFIG
    private var lastRangedConfig = NO_CONFIG
    // The bare records' length leaves out the range word before their Opus.
    private var rangeApart = false

    /** At the stream's end: the first bytes that were of no known record, or of one that never went on. */
    fun takeOdd(): ByteArray? = (odd ?: rest.takeIf { it.isNotEmpty() }).also { odd = null }

    fun packets(chunk: ByteArray): List<MicPacket> {
        val data = joined(chunk)
        val out = ArrayList<MicPacket>()
        var at = 0
        while (at < data.size) {
            val end = recordEnd(data, at)
            if (end == CUT) {
                rest = data.copyOfRange(at, data.size)
                break
            }
            if (end != BAD) {
                read(data, at, end, out)
                at = end
                continue
            }
            if (odd == null) odd = chunk
            at = nextRecord(data, at + 1)
        }
        return out
    }

    /** [chunk] behind the cut record before it, or alone when that one never went on. */
    private fun joined(chunk: ByteArray): ByteArray {
        if (rest.isEmpty()) return chunk
        val joined = rest + chunk
        rest = ByteArray(0)
        val end = recordEnd(joined, 0)
        // A timed record cut before its Opus length goes on like a bare record would start.
        val alone = end == BAD || sureRecord(chunk, 0) || (isBare(joined, 0) && isBare(chunk, 0))
        if (alone && odd == null) odd = joined
        return if (alone) chunk else joined
    }

    /** Where the record at [at] ends; [CUT] when the bytes end before it does, [BAD] when no record starts there. */
    private fun recordEnd(b: ByteArray, at: Int): Int {
        val left = b.size - at
        if (left < 4) return CUT
        // A little-endian length read big-endian is far larger than any record, so this tells the two apart.
        val bare = b.be32At(at)
        if (bare in 1..MAX_RECORD) return bareEnd(b, at + 4 + bare).let { if (it <= b.size) it else CUT }
        if (left >= TIMED_HEAD && b.be32At(at + 8) in 1..left - TIMED_HEAD) return at + TIMED_HEAD + b.be32At(at + 8)
        val len = b.le32At(at)
        return when {
            len !in GROUP_HEAD..MAX_RECORD -> BAD
            len > left - 4 -> CUT
            group(b, at) != null -> at + 4 + len
            else -> BAD
        }
    }

    /** Where a bare record ends whose length says [end]: there, or a range word later when only there the next one starts. */
    private fun bareEnd(b: ByteArray, end: Int): Int {
        fun next(at: Int) = b.size - at >= 4 && b.be32At(at) in 1..MAX_RECORD
        if (next(end)) rangeApart = false else if (next(end + RANGE) || end + RANGE == b.size) rangeApart = true
        return if (rangeApart) end + RANGE else end
    }

    private fun isBare(b: ByteArray, at: Int): Boolean = b.size - at >= 5 && b.be32At(at) in 1..minOf(MAX_RECORD, b.size - at - 4)

    /** A whole timed or grouped record with audio starts at [at], by both of its lengths. */
    private fun sureRecord(b: ByteArray, at: Int): Boolean {
        val left = b.size - at
        if (left <= TIMED_HEAD) return false
        val len = b.le32At(at)
        if (len !in GROUP_HEAD..minOf(MAX_RECORD, left - 4)) return false
        return b.be32At(at + 8) == len - (TIMED_HEAD - 4) || !group(b, at).isNullOrEmpty()
    }

    /** The packets of the whole grouped record at [at]: none for a head on its own, null when they do not fill it. */
    private fun group(b: ByteArray, at: Int): List<ByteArray>? {
        val end = at + 4 + b.le32At(at)
        var next = at + 4 + GROUP_HEAD
        if (next < end && b.be32At(next - 4) == end - next) return ranged(b, next, end)
        val packets = ArrayList<ByteArray>()
        while (next + 4 <= end) {
            val n = b.le32At(next)
            next += 4
            if (n <= 0 || n > end - next) return null
            packets += b.copyOfRange(next, next + n)
            next += n
        }
        return packets.takeIf { next == end }
    }

    /** The packets of `[u32 BE opus len][u32 BE range][opus]` from [from] to [end]; null when they do not fill it. */
    private fun ranged(b: ByteArray, from: Int, end: Int): List<ByteArray>? {
        var next = from
        val packets = ArrayList<ByteArray>()
        while (next + 4 + RANGE <= end) {
            val n = b.be32At(next)
            next += 4 + RANGE
            if (n <= 0 || n > end - next) return null
            packets += b.copyOfRange(next, next + n)
            next += n
        }
        return packets.takeIf { next == end }
    }

    /** The next record from [from] on; the end when there is none. A bare one has only its length, so it must read as Opus too. */
    private fun nextRecord(b: ByteArray, from: Int): Int =
        (from..b.size).firstOrNull { sureRecord(b, it) }
            ?: (from..b.size).firstOrNull { at ->
                isOpus(b, at) && (at + 4 + b.be32At(at)).let { it == b.size || isOpus(b, it) }
            }
            ?: b.size

    private fun isOpus(b: ByteArray, at: Int): Boolean =
        isBare(b, at) && opusConfig(b.copyOfRange(at + 4, at + 4 + b.be32At(at))) != NO_CONFIG

    private fun read(b: ByteArray, at: Int, end: Int, out: MutableList<MicPacket>) {
        if (isBare(b, at)) {
            val apart = end - at > 4 + b.be32At(at)
            out += MicPacket(if (apart) b.copyOfRange(at + 4 + RANGE, end) else bareOpus(b.copyOfRange(at + 4, end)), null)
            return
        }
        var ms = b.le32At(at + 4).toLong() and 0xFFFFFFFFL
        if (end - at > TIMED_HEAD && b.be32At(at + 8) == end - at - TIMED_HEAD) {
            out += MicPacket(b.copyOfRange(at + TIMED_HEAD, end), ms)
            return
        }
        for (packet in group(b, at).orEmpty()) {
            out += MicPacket(packet, ms)
            ms += opusDurationUs(packet) / 1000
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

    private companion object {
        const val CUT = -1
        const val BAD = -2
        // Far over the largest seen: a length above it is no length.
        const val MAX_RECORD = 4096
        const val TIMED_HEAD = 16
        // A grouped record's head after its length: the time and five bytes.
        const val GROUP_HEAD = 9
        // The encoder's range word, before the Opus.
        const val RANGE = 4
        const val PROBES = 4
        const val NO_CONFIG = -1
    }
}

/**
 * The first Opus stream of a packet that carries two, as a packet of its own; null when [packet] does not read as two
 * streams of the same length and channels. Every stream but the last says its own size (RFC 6716, appendix B).
 */
internal fun firstOpusStream(packet: ByteArray): ByteArray? {
    if (packet.size < 4) return null
    var at = 1
    var bad = false
    fun byte(): Int = if (at < packet.size) packet[at++].toInt() and 0xFF else 0.also { bad = true }
    fun size(): Int = byte().let { if (it < 252) it else it + 4 * byte() }
    // The bytes of the stream after its lengths, and where the length a lone packet leaves out lies.
    val own: Int
    val ownEnd: Int
    val body: Int
    when (packet[0].toInt() and 3) {
        0, 1 -> {
            own = at
            body = size() * (1 + (packet[0].toInt() and 1))
            ownEnd = at
        }
        2 -> {
            val first = size()
            own = at
            body = first + size()
            ownEnd = at
        }
        else -> {
            val head = byte()
            val frames = head and 0x3F
            var padding = 0
            if (head and 0x40 != 0) do {
                val more = byte()
                padding += if (more == 255) 254 else more
            } while (more == 255 && !bad)
            var sum = 0
            if (head and 0x80 != 0) repeat(frames - 1) { sum += size() }
            own = at
            val last = size()
            ownEnd = at
            body = padding + if (head and 0x80 != 0) sum + last else last * frames
        }
    }
    val end = ownEnd + body
    if (bad || end >= packet.size) return null
    val first = packet.copyOfRange(0, own) + packet.copyOfRange(ownEnd, end)
    val second = packet.copyOfRange(end, packet.size)
    val alike = (first[0].toInt() xor second[0].toInt()) and 7 == 0 && opusDurationUs(first) == opusDurationUs(second)
    return first.takeIf { alike && opusConfig(first) >= 0 && opusConfig(second) >= 0 }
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
