package com.macedonga.visor.core.protocol

/** Ed25519 signatures (RFC 8032), after TweetNaCl on [X25519]'s field: Android's own needs API 33 and iOS offers it to Swift only. */
object Ed25519 {

    /** The public half of the 32-byte secret [seed]. */
    fun publicKey(seed: ByteArray): ByteArray = pack(baseTimes(clamped(sha512(seed))))

    /** The 64-byte signature of [message] with the secret [seed]. */
    fun sign(seed: ByteArray, message: ByteArray): ByteArray {
        require(seed.size == 32) { "an Ed25519 secret is 32 bytes" }
        val h = sha512(seed)
        val a = clamped(h)
        val public = pack(baseTimes(a))
        val r = reduce(sha512(h.copyOfRange(32, 64), message))
        val out = pack(baseTimes(r)) + ByteArray(32)
        val k = reduce(sha512(out.copyOf(32), public, message))
        val x = LongArray(64) { if (it < 32) r[it].toLong() and 0xFF else 0 }
        for (i in 0..31) for (j in 0..31) x[i + j] += (k[i].toLong() and 0xFF) * (a[j].toLong() and 0xFF)
        modL(x).copyInto(out, 32)
        return out
    }

    private fun clamped(hash: ByteArray): ByteArray = hash.copyOf(32).also {
        it[0] = (it[0].toInt() and 248).toByte()
        it[31] = ((it[31].toInt() and 127) or 64).toByte()
    }

    // A point as x, y, z and t.
    private fun baseTimes(scalar: ByteArray): Array<LongArray> {
        val p = arrayOf(LongArray(16), one(), one(), LongArray(16))
        val q = arrayOf(BASE_X.copyOf(), BASE_Y.copyOf(), one(), LongArray(16).also { X25519.mul(it, BASE_X, BASE_Y) })
        for (i in 255 downTo 0) {
            val bit = (scalar[i shr 3].toInt() ushr (i and 7)) and 1
            for (n in 0..3) X25519.swap(p[n], q[n], bit)
            add(q, p)
            add(p, p)
            for (n in 0..3) X25519.swap(p[n], q[n], bit)
        }
        return p
    }

    private fun add(p: Array<LongArray>, q: Array<LongArray>) {
        val (a, b, c, d) = List(4) { LongArray(16) }
        val t = LongArray(16)
        X25519.sub(a, p[1], p[0])
        X25519.sub(t, q[1], q[0])
        X25519.mul(a, a, t)
        X25519.add(b, p[0], p[1])
        X25519.add(t, q[0], q[1])
        X25519.mul(b, b, t)
        X25519.mul(c, p[3], q[3])
        X25519.mul(c, c, D2)
        X25519.mul(d, p[2], q[2])
        X25519.add(d, d, d)
        val (e, f, g, h) = List(4) { LongArray(16) }
        X25519.sub(e, b, a)
        X25519.sub(f, d, c)
        X25519.add(g, d, c)
        X25519.add(h, b, a)
        X25519.mul(p[0], e, f)
        X25519.mul(p[1], h, g)
        X25519.mul(p[2], g, f)
        X25519.mul(p[3], e, h)
    }

    private fun pack(p: Array<LongArray>): ByteArray {
        val z = X25519.inverse(p[2])
        val x = LongArray(16).also { X25519.mul(it, p[0], z) }
        val y = LongArray(16).also { X25519.mul(it, p[1], z) }
        return X25519.pack(y).also { it[31] = (it[31].toInt() xor ((X25519.pack(x)[0].toInt() and 1) shl 7)).toByte() }
    }

    private fun reduce(hash: ByteArray): ByteArray = modL(LongArray(64) { hash[it].toLong() and 0xFF })

    /** [x], 64 digits in base 256, modulo the group's order. */
    private fun modL(x: LongArray): ByteArray {
        for (i in 63 downTo 32) {
            var carry = 0L
            for (j in i - 32 until i - 12) {
                x[j] += carry - 16 * x[i] * L[j - (i - 32)]
                carry = (x[j] + 128) shr 8
                x[j] -= carry shl 8
            }
            x[i - 12] += carry
            x[i] = 0
        }
        var carry = 0L
        for (j in 0..31) {
            x[j] += carry - (x[31] shr 4) * L[j]
            carry = x[j] shr 8
            x[j] = x[j] and 255
        }
        for (j in 0..31) x[j] -= carry * L[j]
        return ByteArray(32) { i ->
            x[i + 1] += x[i] shr 8
            x[i].toByte()
        }
    }

    private fun one() = LongArray(16).also { it[0] = 1 }

    private val D2 = longArrayOf(
        0xf159, 0x26b2, 0x9b94, 0xebd6, 0xb156, 0x8283, 0x149a, 0x00e0, 0xd130, 0xeef3, 0x80f2, 0x198e, 0xfce7, 0x56df, 0xd9dc, 0x2406,
    )
    private val BASE_X = longArrayOf(
        0xd51a, 0x8f25, 0x2d60, 0xc956, 0xa7b2, 0x9525, 0xc760, 0x692c, 0xdc5c, 0xfdd6, 0xe231, 0xc0a4, 0x53fe, 0xcd6e, 0x36d3, 0x2169,
    )
    private val BASE_Y = LongArray(16) { if (it == 0) 0x6658 else 0x6666 }
    private val L = longArrayOf(
        0xed, 0xd3, 0xf5, 0x5c, 0x1a, 0x63, 0x12, 0x58, 0xd6, 0x9c, 0xf7, 0xa2, 0xde, 0xf9, 0xde, 0x14, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0x10,
    )
}
