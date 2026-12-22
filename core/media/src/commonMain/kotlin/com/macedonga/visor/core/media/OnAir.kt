package com.macedonga.visor.core.media

/** Where a broadcast goes: a server address like rtmp://a.rtmp.youtube.com/live2 and its stream key. */
data class BroadcastTarget(val url: String, val key: String, val codec: BroadcastCodec)

enum class BroadcastPhase { OFF, CONNECTING, LIVE, RECONNECTING, FAILED }

data class BroadcastState(
    val phase: BroadcastPhase = BroadcastPhase.OFF,
    /** When it went live, by the wall clock; 0 before. */
    val since: Long = 0,
    val kbps: Int = 0,
    val problem: String = "",
) {
    /** Starting, on air or getting back on: not off, not given up. */
    val airing: Boolean get() = phase != BroadcastPhase.OFF && phase != BroadcastPhase.FAILED
}
