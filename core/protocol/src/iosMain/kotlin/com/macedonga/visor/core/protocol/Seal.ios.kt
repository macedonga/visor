@file:OptIn(ExperimentalForeignApi::class)

package com.macedonga.visor.core.protocol

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.UByteVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import platform.CoreCrypto.CCCrypt
import platform.CoreCrypto.CCKeyDerivationPBKDF
import platform.CoreCrypto.kCCAlgorithmAES
import platform.CoreCrypto.kCCEncrypt
import platform.CoreCrypto.kCCOptionECBMode
import platform.CoreCrypto.kCCPBKDF2
import platform.CoreCrypto.kCCPRFHmacAlgSHA256
import platform.CoreCrypto.kCCSuccess
import platform.posix.size_tVar

actual fun pbkdf2Sha256(passphrase: CharArray, salt: ByteArray, iterations: Int, bytes: Int): ByteArray {
    val password = passphrase.concatToString().encodeToByteArray()
    val key = ByteArray(bytes)
    try {
        val status = password.usePinned { p ->
            salt.usePinned { s ->
                key.usePinned { k ->
                    CCKeyDerivationPBKDF(
                        kCCPBKDF2.convert(), if (password.isEmpty()) null else p.addressOf(0).reinterpret<ByteVar>(), password.size.convert(),
                        if (salt.isEmpty()) null else s.addressOf(0).reinterpret<UByteVar>(), salt.size.convert(),
                        kCCPRFHmacAlgSHA256.convert(), iterations.convert(), k.addressOf(0).reinterpret<UByteVar>(), bytes.convert(),
                    )
                }
            }
        }
        check(status == kCCSuccess) { "CCKeyDerivationPBKDF failed with $status" }
        return key
    } finally {
        password.fill(0)
    }
}

// CommonCrypto has no public GCM: AES on its own (ECB, block by block) under GCM's counter and GHASH, as NIST SP 800-38D.

private fun aesBlocks(key: ByteArray, blocks: ByteArray): ByteArray {
    if (blocks.isEmpty()) return blocks
    val out = ByteArray(blocks.size)
    memScoped {
        val moved = alloc<size_tVar>()
        val status = key.usePinned { k ->
            blocks.usePinned { input ->
                out.usePinned { o ->
                    CCCrypt(
                        kCCEncrypt.convert(), kCCAlgorithmAES.convert(), kCCOptionECBMode.convert(),
                        k.addressOf(0), key.size.convert(), null,
                        input.addressOf(0), blocks.size.convert(), o.addressOf(0), out.size.convert(), moved.ptr,
                    )
                }
            }
        }
        check(status == kCCSuccess) { "CCCrypt failed with $status" }
    }
    return out
}

private fun long(b: ByteArray, at: Int): Long {
    var v = 0L
    for (i in 0 until 8) v = (v shl 8) or (b[at + i].toLong() and 0xff)
    return v
}

private fun put(b: ByteArray, at: Int, v: Long) {
    for (i in 0 until 8) b[at + i] = (v ushr (56 - 8 * i)).toByte()
}

/** GHASH under [h] over [aad] and [cipher], each zero-padded to blocks, then their lengths in bits. */
private fun ghash(h: ByteArray, aad: ByteArray, cipher: ByteArray): ByteArray {
    val hHi = long(h, 0)
    val hLo = long(h, 8)
    var yHi = 0L
    var yLo = 0L
    fun absorb(block: ByteArray) {
        val xHi = yHi xor long(block, 0)
        val xLo = yLo xor long(block, 8)
        // Y = X · H in GF(2^128), bit 0 the most significant.
        var zHi = 0L
        var zLo = 0L
        var vHi = hHi
        var vLo = hLo
        for (i in 0 until 128) {
            val bit = if (i < 64) (xHi ushr (63 - i)) and 1L else (xLo ushr (127 - i)) and 1L
            if (bit == 1L) {
                zHi = zHi xor vHi
                zLo = zLo xor vLo
            }
            val carry = vLo and 1L
            vLo = (vLo ushr 1) or (vHi shl 63)
            vHi = vHi ushr 1
            if (carry == 1L) vHi = vHi xor -0x1f00000000000000L
        }
        yHi = zHi
        yLo = zLo
    }
    for (data in listOf(aad, cipher)) {
        var at = 0
        while (at < data.size) {
            val block = ByteArray(16)
            data.copyInto(block, 0, at, minOf(at + 16, data.size))
            absorb(block)
            at += 16
        }
    }
    val lengths = ByteArray(16)
    put(lengths, 0, aad.size.toLong() * 8)
    put(lengths, 8, cipher.size.toLong() * 8)
    absorb(lengths)
    val out = ByteArray(16)
    put(out, 0, yHi)
    put(out, 8, yLo)
    return out
}

/** [data] XOR the key stream from the counter block after [j0]. */
private fun ctr(key: ByteArray, j0: ByteArray, data: ByteArray): ByteArray {
    val count = (data.size + 15) / 16
    val counters = ByteArray(count * 16)
    val start = ((j0[12].toLong() and 0xff) shl 24) or ((j0[13].toLong() and 0xff) shl 16) or ((j0[14].toLong() and 0xff) shl 8) or (j0[15].toLong() and 0xff)
    for (i in 0 until count) {
        j0.copyInto(counters, i * 16, 0, 12)
        val c = (start + 1 + i) and 0xffffffffL
        for (k in 0 until 4) counters[i * 16 + 12 + k] = (c ushr (24 - 8 * k)).toByte()
    }
    val stream = aesBlocks(key, counters)
    return ByteArray(data.size) { (data[it].toInt() xor stream[it].toInt()).toByte() }
}

private fun j0(iv: ByteArray): ByteArray {
    require(iv.size == 12) { "GCM needs a 12-byte IV" }
    return iv.copyOf(16).also { it[15] = 1 }
}

private fun tag(key: ByteArray, j0: ByteArray, aad: ByteArray, cipher: ByteArray): ByteArray {
    val h = aesBlocks(key, ByteArray(16))
    val s = ghash(h, aad, cipher)
    val e = aesBlocks(key, j0)
    return ByteArray(16) { (s[it].toInt() xor e[it].toInt()).toByte() }
}

actual fun aesGcmSeal(key: ByteArray, iv: ByteArray, aad: ByteArray, plain: ByteArray): ByteArray {
    val j0 = j0(iv)
    val cipher = ctr(key, j0, plain)
    return cipher + tag(key, j0, aad, cipher)
}

actual fun aesGcmOpen(key: ByteArray, iv: ByteArray, aad: ByteArray, sealed: ByteArray): ByteArray? {
    if (sealed.size < 16 || iv.size != 12) return null
    val j0 = j0(iv)
    val cipher = sealed.copyOfRange(0, sealed.size - 16)
    if (!constantTimeEquals(tag(key, j0, aad, cipher), sealed.copyOfRange(sealed.size - 16, sealed.size))) return null
    return ctr(key, j0, cipher)
}
