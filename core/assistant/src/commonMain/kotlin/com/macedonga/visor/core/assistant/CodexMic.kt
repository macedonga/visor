package com.macedonga.visor.core.assistant

import com.macedonga.visor.core.protocol.currentTimeMillis
import kotlin.io.encoding.Base64
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** The page asks for one batch at a time, as its audio clock advances. */
internal class CodexMic(private val scope: CoroutineScope, private val send: (String) -> Unit) {
    private val frames = ArrayDeque<ShortArray>()
    private val bytes = ByteArray(BATCH * 2)
    private var offset = 0
    private var queued = 0
    private var startup = 0
    private var progress = 0L
    private var credit = false
    private var stalled = false

    // Keep the latest question, not the wait for the connection or a clipped command.
    fun prime(buffered: List<ShortArray>, clipped: Boolean): Unit = synchronized(frames) {
        if (!scope.isActive) return
        var first = buffered.size
        var lastVoice = -1
        var rest = 0
        for (i in buffered.indices.reversed()) {
            val frame = buffered[i]
            if (silent(frame)) {
                rest += frame.size
                if (lastVoice >= 0 && rest >= NEW_QUESTION) break
            } else {
                if (lastVoice < 0) lastVoice = i
                rest = 0
            }
            if (rest <= PAUSE) first = i
        }
        if (clipped && lastVoice >= 0 && rest < NEW_QUESTION) return
        var tail = 0
        for (i in first until buffered.size) {
            val frame = buffered[i]
            if (i > lastVoice) {
                if (tail >= PAUSE) break
                tail += frame.size
            }
            if (queued + frame.size > START_LIMIT) return discard()
            append(frame)
        }
        startup = queued
        progress = currentTimeMillis()
        pump()
    }

    fun hear(samples: ShortArray): Unit = synchronized(frames) {
        if (stalled || !scope.isActive) return
        val now = currentTimeMillis()
        if (queued == 0) progress = now
        if (now - progress >= STALL_MS || queued + samples.size > startup + LIVE_LIMIT) return discard()
        append(samples)
        pump()
    }

    fun ready() = synchronized(frames) {
        stalled = false
        credit = true
        pump()
    }

    private fun append(samples: ShortArray) {
        if (samples.isEmpty()) return
        frames.addLast(samples)
        queued += samples.size
    }

    // Don't replay fragments collected while the page or the main thread was stuck.
    private fun discard() {
        stalled = !credit
        frames.clear()
        offset = 0
        queued = 0
        startup = 0
    }

    // Keep a little sound before the first loud syllable, even on a slow start.
    private fun trimSilence() {
        if (queued <= PAUSE) return
        var lead = -offset
        for (frame in frames) {
            if (!silent(frame)) break
            lead += frame.size
        }
        while (lead > PAUSE) {
            val count = frames.removeFirst().size - offset
            offset = 0
            lead -= count
            queued -= count
        }
    }

    private fun silent(frame: ShortArray) = frame.sumOf { it.toLong() * it } <= frame.size * 400L * 400

    private fun pump() {
        if (!credit || queued < BATCH) return
        credit = false
        scope.launch(Dispatchers.Main) {
            val now = currentTimeMillis()
            val fast = synchronized(frames) {
                if (now - progress >= STALL_MS) discard()
                trimSilence()
                if (queued < BATCH) {
                    stalled = false
                    credit = true
                    return@launch
                }
                progress = now
                val catchUp = queued > PAUSE
                takeBatch()
                catchUp
            }
            send("""{"type":"mic","pcm":"${Base64.encode(bytes)}","fast":$fast,"until":${now + STALL_MS}}""")
        }
    }

    private fun takeBatch() {
        var n = 0
        while (n < bytes.size) {
            val frame = frames.first()
            while (offset < frame.size && n < bytes.size) {
                val sample = frame[offset++].toInt()
                bytes[n++] = sample.toByte()
                bytes[n++] = (sample shr 8).toByte()
            }
            if (offset == frame.size) {
                frames.removeFirst()
                offset = 0
            }
        }
        queued -= BATCH
        // Once caught up, never let ordinary live traffic use the startup allowance.
        startup = minOf(startup, queued)
    }

    private companion object {
        const val BATCH = 16 * 60
        const val PAUSE = 16 * 180
        const val NEW_QUESTION = 16 * 700
        const val START_LIMIT = 16 * 4_500
        const val STALL_MS = 400
        const val LIVE_LIMIT = 16 * STALL_MS
    }
}
