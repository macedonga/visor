package com.macedonga.visor.core.media

/** Bytes appended one piece after another, as a ByteArrayOutputStream gathers them. */
class ByteRun(capacity: Int = 64) {
    private var bytes = ByteArray(capacity.coerceAtLeast(16))

    var size = 0
        private set

    private fun room(more: Int) {
        if (size + more <= bytes.size) return
        var next = bytes.size * 2
        while (next < size + more) next *= 2
        bytes = bytes.copyOf(next)
    }

    /** The low byte of [b]. */
    fun write(b: Int) {
        room(1)
        bytes[size++] = b.toByte()
    }

    fun write(data: ByteArray, from: Int = 0, count: Int = data.size - from) {
        room(count)
        data.copyInto(bytes, size, from, from + count)
        size += count
    }

    fun reset() {
        size = 0
    }

    fun toByteArray(): ByteArray = bytes.copyOf(size)
}

/** The eight bytes at [at] as a little-endian number. */
fun ByteArray.longLe(at: Int): Long {
    var v = 0L
    for (i in 7 downTo 0) v = (v shl 8) or (this[at + i].toLong() and 0xFF)
    return v
}
