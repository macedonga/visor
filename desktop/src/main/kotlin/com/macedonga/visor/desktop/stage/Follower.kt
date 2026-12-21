package com.macedonga.visor.desktop.stage

import com.macedonga.visor.core.link.HomePose
import kotlin.math.abs
import kotlin.math.min

/**
 * The phone's poses as they arrive, played back a moment late: frames come unevenly over a network, and shown as they
 * land the pair would stutter. Each is due [DELAY_MS] after the phone drew it, and between two the pair is where it
 * was on its way from one to the other.
 */
class Follower {
    private val frames = ArrayDeque<HomePose>()

    // This computer's clock less the phone's, as the quickest frame so far says.
    private var ahead = Double.NaN
    private var heard = 0L

    @Synchronized
    fun add(pose: HomePose, nowNanos: Long) {
        val trip = nowNanos / 1e6 - pose.at
        // Clocks drift apart: the least is let go a little with every frame, so a quicker one is found again.
        ahead = if (ahead.isNaN() || abs(trip - ahead) > RESET_MS) trip else min(ahead + DRIFT_MS, trip)
        // A frame from before the last one: the phone started over.
        if (frames.isNotEmpty() && pose.at <= frames.last().at) frames.clear()
        frames.addLast(pose)
        while (frames.size > KEEP) frames.removeFirst()
        heard = nowNanos
    }

    /** Where the phone's pair stood, for the frame drawn at [nowNanos]. Null once the phone has gone quiet. */
    @Synchronized
    fun at(nowNanos: Long): HomePose? {
        if (frames.isEmpty() || nowNanos - heard > QUIET_NANOS) return null
        val wanted = nowNanos / 1e6 - ahead - DELAY_MS
        val after = frames.indexOfFirst { it.at >= wanted }
        if (after < 0) return frames.last()
        if (after == 0) return frames.first()
        val a = frames[after - 1]
        val b = frames[after]
        val part = ((wanted - a.at) / (b.at - a.at)).toFloat().coerceIn(0f, 1f)
        return between(a, b, part)
    }

    @Synchronized
    fun clear() {
        frames.clear()
        ahead = Double.NaN
        heard = 0L
    }

    companion object {
        const val DELAY_MS = 50.0
        const val DRIFT_MS = 0.002
        const val RESET_MS = 2_000.0
        const val QUIET_NANOS = 200_000_000L
        const val KEEP = 64

        fun between(a: HomePose, b: HomePose, part: Float): HomePose {
            fun mix(x: Float, y: Float) = x + (y - x) * part
            return HomePose(
                b.at, mix(a.left, b.left), mix(a.right, b.right), mix(a.framing, b.framing), mix(a.yaw, b.yaw), mix(a.pitch, b.pitch),
                mix(a.roll, b.roll), mix(a.x, b.x), mix(a.y, b.y), mix(a.slide, b.slide), mix(a.led, b.led),
            )
        }
    }
}
