package com.macedonga.visor.core.assistant

/** 16-bit PCM as bytes, the lowest byte of each sample first. */
internal fun pcmToBytes(samples: ShortArray): ByteArray = le16(samples)

/** The first [length] bytes as 16-bit PCM, the lowest byte of each sample first; an odd last byte is left out. */
internal fun bytesToPcm(bytes: ByteArray, length: Int = bytes.size): ShortArray {
    val out = ShortArray(length / 2)
    for (i in out.indices) out[i] = ((bytes[2 * i].toInt() and 0xFF) or (bytes[2 * i + 1].toInt() shl 8)).toShort()
    return out
}

/**
 * Stateful linear resampler for streaming 16-bit mono PCM across chunk boundaries without clicks or drift.
 */
internal class PcmResampler(private val from: Int, private val to: Int) {
    private val fromL = from.toLong()
    private val toL = to.toLong()
    private var hasPrev = false
    private var prev: Short = 0
    // Phase in 1/to units of an input sample; always >= -toL after a non-empty chunk.
    private var num = 0L

    fun push(input: ShortArray): ShortArray {
        if (input.isEmpty() || from == to) return input
        if (!hasPrev) {
            prev = input[0]
            hasPrev = true
            num = 0L
        }
        val limit = (input.size - 1).toLong() * toL
        val count = if (num < limit) ((limit - num + fromL - 1) / fromL).toInt() else 0
        val out = ShortArray(count)
        var n = 0
        while (num < limit) {
            val j = num.floorDiv(toL).toInt()
            val rem = num.mod(toL)
            val a = if (j < 0) prev.toLong() else input[j].toLong()
            val b = input[j + 1].toLong()
            out[n++] = (a + (b - a) * rem / toL).toInt().toShort()
            num += fromL
        }
        prev = input[input.size - 1]
        num -= input.size.toLong() * toL
        return out
    }

    fun flush(): ShortArray {
        if (!hasPrev || from == to) return ShortArray(0)
        val out = if (num <= 0L) shortArrayOf(prev) else ShortArray(0)
        hasPrev = false
        num = 0L
        return out
    }
}
