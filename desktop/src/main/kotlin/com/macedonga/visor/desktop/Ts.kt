package com.macedonga.visor.desktop

import java.io.OutputStream

/**
 * An MPEG transport stream of one video track and, once there is [sound], one AAC track: what OBS, VLC and ffmpeg open
 * from an address. Times are in 90 kHz ticks. One instance writes one stream, from one thread.
 */
internal class Ts(val hevc: Boolean) {
    private var pats = 0
    private var pmts = 0
    private var videos = 0
    private var audios = 0
    private var version = 0

    /** Whether the stream says it has an audio track. A reader learns of a change at the next [tables]. */
    var sound = false
        set(value) {
            if (field != value) version = (version + 1) and 31
            field = value
        }

    /** What says which tracks there are. Before the first picture, and again before each one a reader can start on. */
    fun tables(out: OutputStream) {
        section(out, PAT, byteArrayOf(0x00, 0xB0.toByte(), 13, 0, 1, 0xC1.toByte(), 0, 0, 0, 1, (0xE0 or (PMT shr 8)).toByte(), PMT.toByte()), pats++)
        val tracks = if (sound) 2 else 1
        val pmt = ArrayList<Byte>()
        fun put(vararg bytes: Int) = bytes.forEach { pmt += it.toByte() }
        put(0x02, 0xB0, 9 + 5 * tracks + 4, 0, 1, 0xC1 or (version shl 1), 0, 0, 0xE0 or (VIDEO shr 8), VIDEO and 0xFF, 0xF0, 0)
        put(if (hevc) 0x24 else 0x1B, 0xE0 or (VIDEO shr 8), VIDEO and 0xFF, 0xF0, 0)
        // AAC, each frame with its ADTS header.
        if (sound) put(0x0F, 0xE0 or (AUDIO shr 8), AUDIO and 0xFF, 0xF0, 0)
        section(out, PMT, pmt.toByteArray(), pmts++)
    }

    /** One picture: an access unit with start codes. [key] marks one a reader can start on. */
    fun video(out: OutputStream, unit: ByteArray, pts: Long, key: Boolean) {
        val at = (pts + BASE) and WRAP
        videos = pes(out, VIDEO, 0xE0, unit, at, clock = (at - CLOCK_LEAD) and WRAP, start = key, count = videos)
    }

    /** One AAC frame with its ADTS header. */
    fun audio(out: OutputStream, frame: ByteArray, pts: Long) {
        audios = pes(out, AUDIO, 0xC0, frame, (pts + BASE) and WRAP, clock = null, start = false, count = audios)
    }

    private fun section(out: OutputStream, pid: Int, body: ByteArray, count: Int) {
        val packet = ByteArray(PACKET) { 0xFF.toByte() }
        packet[0] = SYNC
        packet[1] = (0x40 or (pid shr 8)).toByte()
        packet[2] = pid.toByte()
        packet[3] = (0x10 or (count and 15)).toByte()
        // Where the section starts: right here.
        packet[4] = 0
        body.copyInto(packet, 5)
        val sum = crc(body)
        for (i in 0..3) packet[5 + body.size + i] = (sum ushr (24 - 8 * i)).toByte()
        out.write(packet)
    }

    private fun pes(out: OutputStream, pid: Int, stream: Int, payload: ByteArray, pts: Long, clock: Long?, start: Boolean, count: Int): Int {
        val head = ByteArray(14)
        head[2] = 1
        head[3] = stream.toByte()
        // A picture may be longer than the field can say: 0 is "until the next one", which video alone may use.
        val length = payload.size + 8
        if (stream != 0xE0 && length <= 0xFFFF) {
            head[4] = (length shr 8).toByte()
            head[5] = length.toByte()
        }
        head[6] = 0x84.toByte()
        head[7] = 0x80.toByte()
        head[8] = 5
        head[9] = (0x21 or ((pts shr 29).toInt() and 0x0E)).toByte()
        head[10] = (pts shr 22).toByte()
        head[11] = (0x01 or ((pts shr 14).toInt() and 0xFE)).toByte()
        head[12] = (pts shr 7).toByte()
        head[13] = (0x01 or ((pts shl 1).toInt() and 0xFE)).toByte()

        val total = head.size + payload.size
        val packet = ByteArray(PACKET)
        var at = 0
        var n = count
        while (at < total) {
            val first = at == 0
            val left = total - at
            // The bytes of the adaptation field after its length: -1 is no field at all.
            var field = if (first && (clock != null || start)) 1 + (if (clock != null) 6 else 0) else -1
            if (left < ROOM - (field + 1)) field = ROOM - left - 1
            packet[0] = SYNC
            packet[1] = ((if (first) 0x40 else 0) or (pid shr 8)).toByte()
            packet[2] = pid.toByte()
            packet[3] = ((if (field >= 0) 0x30 else 0x10) or (n++ and 15)).toByte()
            var p = 4
            if (field >= 0) {
                packet[p++] = field.toByte()
                if (field > 0) {
                    val end = p + field
                    packet[p++] = ((if (first && start) 0x40 else 0) or (if (first && clock != null) 0x10 else 0)).toByte()
                    if (first && clock != null) {
                        packet[p++] = (clock shr 25).toByte()
                        packet[p++] = (clock shr 17).toByte()
                        packet[p++] = (clock shr 9).toByte()
                        packet[p++] = (clock shr 1).toByte()
                        packet[p++] = (((clock and 1) shl 7).toInt() or 0x7E).toByte()
                        packet[p++] = 0
                    }
                    while (p < end) packet[p++] = 0xFF.toByte()
                }
            }
            while (p < PACKET) {
                packet[p++] = if (at < head.size) head[at] else payload[at - head.size]
                at++
            }
            out.write(packet)
        }
        return n
    }

    companion object {
        const val PACKET = 188
        private const val ROOM = 184
        private const val SYNC: Byte = 0x47
        private const val PAT = 0
        private const val PMT = 0x1000
        private const val VIDEO = 0x100
        private const val AUDIO = 0x101

        // The stream's clock runs this far behind its pictures, so each is whole before it is due.
        private const val CLOCK_LEAD = 18_000L

        // Added to every time, so the clock is never before zero; and times are 33 bits wide.
        private const val BASE = 90_000L
        private const val WRAP = 0x1FFFFFFFFL

        /** Microseconds as the stream's ticks. */
        fun ticks(us: Long): Long = us * 9 / 100

        private val TABLE = IntArray(256) { n ->
            var c = n shl 24
            repeat(8) { c = if (c < 0) (c shl 1) xor 0x04C11DB7 else c shl 1 }
            c
        }

        /** The checksum at the end of each table. */
        fun crc(bytes: ByteArray): Int {
            var c = -1
            for (b in bytes) c = (c shl 8) xor TABLE[((c ushr 24) xor (b.toInt() and 0xFF)) and 0xFF]
            return c
        }

        /** [frame], one raw AAC frame, with the header a stream needs before each, from the track's [config]. */
        fun adts(config: ByteArray, frame: ByteArray): ByteArray? {
            if (config.size < 2) return null
            val a = config[0].toInt() and 0xFF
            val b = config[1].toInt() and 0xFF
            val profile = (a shr 3) - 1
            val rate = ((a and 7) shl 1) or (b shr 7)
            val channels = (b shr 3) and 15
            // An escaped rate or a profile the header cannot say: this stream cannot carry it.
            if (profile !in 0..3 || rate >= 13) return null
            val length = frame.size + 7
            val out = ByteArray(length)
            out[0] = 0xFF.toByte()
            out[1] = 0xF1.toByte()
            out[2] = ((profile shl 6) or (rate shl 2) or (channels shr 2)).toByte()
            out[3] = (((channels and 3) shl 6) or (length shr 11)).toByte()
            out[4] = (length shr 3).toByte()
            out[5] = (((length and 7) shl 5) or 0x1F).toByte()
            out[6] = 0xFC.toByte()
            frame.copyInto(out, 7)
            return out
        }

        /** Whether [bytes] start with a start code, as a stream's units do. */
        fun startCoded(bytes: ByteArray): Boolean =
            bytes.size > 4 && bytes[0].toInt() == 0 && bytes[1].toInt() == 0 && (bytes[2].toInt() == 1 || (bytes[2].toInt() == 0 && bytes[3].toInt() == 1))

        /**
         * A picture as the stream wants it: a delimiter first, and before a [key] picture the parameter [sets], so a
         * reader that starts there can decode it.
         */
        fun unit(picture: ByteArray, key: Boolean, sets: ByteArray?, hevc: Boolean): ByteArray {
            val mark = if (hevc) HEVC_MARK else AVC_MARK
            val at = if (picture.size > 4 && picture[2].toInt() == 1) 3 else 4
            val type = if (picture.size > at) picture[at].toInt() and 0xFF else 0
            val marked = startCoded(picture) && if (hevc) (type shr 1) and 0x3F == 35 else type and 0x1F == 9
            if (!key || sets == null) return if (marked) picture else mark + picture
            if (!marked) return mark + sets + picture
            // Its own delimiter stays first: the sets go in after it.
            var end = at
            while (end + 2 < picture.size && !(picture[end].toInt() == 0 && picture[end + 1].toInt() == 0 && (picture[end + 2].toInt() == 1 || picture[end + 2].toInt() == 0))) end++
            if (end + 2 >= picture.size) return picture
            return picture.copyOfRange(0, end) + sets + picture.copyOfRange(end, picture.size)
        }

        private val AVC_MARK = byteArrayOf(0, 0, 0, 1, 0x09, 0xF0.toByte())
        private val HEVC_MARK = byteArrayOf(0, 0, 0, 1, 0x46, 0x01, 0x50)
    }
}
