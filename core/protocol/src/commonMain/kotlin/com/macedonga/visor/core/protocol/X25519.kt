package com.macedonga.visor.core.protocol

/**
 * X25519 (RFC 7748), after TweetNaCl: sixteen 16-bit limbs and no branch on a secret. Android's own needs API 33 and
 * iOS offers it to Swift only.
 */
object X25519 {

    /** A key pair from the system's random source: the 32-byte secret and its public half. */
    fun generate(): Pair<ByteArray, ByteArray> = secureRandomBytes(32).let { it to scalarMult(it, BASE) }

    /** The secret shared with [peer]. Throws for a peer key of low order, which gives nothing but zeros. */
    fun shared(secret: ByteArray, peer: ByteArray): ByteArray =
        scalarMult(secret, peer).also { out -> require(out.any { it != 0.toByte() }) { "the peer's X25519 key is not usable" } }

    internal fun scalarMult(secret: ByteArray, point: ByteArray): ByteArray {
        require(secret.size == 32 && point.size == 32) { "X25519 keys are 32 bytes" }
        val z = secret.copyOf()
        z[31] = ((z[31].toInt() and 127) or 64).toByte()
        z[0] = (z[0].toInt() and 248).toByte()
        val x = LongArray(16) { i -> (point[2 * i].toLong() and 0xFF) or ((point[2 * i + 1].toLong() and 0xFF) shl 8) }
        x[15] = x[15] and 0x7FFF
        val a = LongArray(16).also { it[0] = 1 }
        val b = x.copyOf()
        val c = LongArray(16)
        val d = LongArray(16).also { it[0] = 1 }
        val e = LongArray(16)
        val f = LongArray(16)
        for (i in 254 downTo 0) {
            val bit = (z[i shr 3].toInt() ushr (i and 7)) and 1
            swap(a, b, bit)
            swap(c, d, bit)
            add(e, a, c)
            sub(a, a, c)
            add(c, b, d)
            sub(b, b, d)
            mul(d, e, e)
            mul(f, a, a)
            mul(a, c, a)
            mul(c, b, e)
            add(e, a, c)
            sub(a, a, c)
            mul(b, a, a)
            sub(c, d, f)
            mul(a, c, A24)
            add(a, a, d)
            mul(c, c, a)
            mul(a, d, f)
            mul(d, b, x)
            mul(b, e, e)
            swap(a, b, bit)
            swap(c, d, bit)
        }
        mul(a, a, inverse(c))
        return pack(a)
    }

    private val BASE = ByteArray(32).also { it[0] = 9 }
    private val A24 = LongArray(16).also { it[0] = 0xDB41; it[1] = 1 }

    internal fun add(o: LongArray, a: LongArray, b: LongArray) {
        for (i in 0..15) o[i] = a[i] + b[i]
    }

    internal fun sub(o: LongArray, a: LongArray, b: LongArray) {
        for (i in 0..15) o[i] = a[i] - b[i]
    }

    internal fun swap(p: LongArray, q: LongArray, bit: Int) {
        val mask = (bit - 1).toLong().inv()
        for (i in 0..15) {
            val t = mask and (p[i] xor q[i])
            p[i] = p[i] xor t
            q[i] = q[i] xor t
        }
    }

    private fun carry(o: LongArray) {
        for (i in 0..15) {
            o[i] += 1L shl 16
            val c = o[i] shr 16
            if (i < 15) o[i + 1] += c - 1 else o[0] += 38 * (c - 1)
            o[i] -= c shl 16
        }
    }

    internal fun mul(o: LongArray, a: LongArray, b: LongArray) {
        val t = LongArray(31)
        for (i in 0..15) for (j in 0..15) t[i + j] += a[i] * b[j]
        for (i in 0..14) t[i] += 38 * t[i + 16]
        t.copyInto(o, 0, 0, 16)
        carry(o)
        carry(o)
    }

    internal fun inverse(i: LongArray): LongArray {
        val c = i.copyOf()
        for (a in 253 downTo 0) {
            mul(c, c, c)
            if (a != 2 && a != 4) mul(c, c, i)
        }
        return c
    }

    internal fun pack(n: LongArray): ByteArray {
        val t = n.copyOf()
        val m = LongArray(16)
        repeat(3) { carry(t) }
        repeat(2) {
            m[0] = t[0] - 0xFFED
            for (i in 1..14) {
                m[i] = t[i] - 0xFFFF - ((m[i - 1] shr 16) and 1)
                m[i - 1] = m[i - 1] and 0xFFFF
            }
            m[15] = t[15] - 0x7FFF - ((m[14] shr 16) and 1)
            val borrowed = ((m[15] shr 16) and 1).toInt()
            m[14] = m[14] and 0xFFFF
            swap(t, m, 1 - borrowed)
        }
        return ByteArray(32) { i -> (t[i / 2] shr (8 * (i and 1))).toByte() }
    }
}
