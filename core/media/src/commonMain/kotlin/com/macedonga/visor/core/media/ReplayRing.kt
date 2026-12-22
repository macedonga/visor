package com.macedonga.visor.core.media

import com.macedonga.visor.core.protocol.Monitor
import kotlin.concurrent.Volatile

/**
 * The last minutes of the stream, kept in memory so a moment can be saved after it happened. It always starts
 * on a keyframe, and a change of picture size starts it over.
 */
class ReplayRing(windowUs: Long) {
    private val monitor = Monitor()

    @Volatile
    var windowUs: Long = windowUs

    private val video = ArrayDeque<VideoFrame>()
    private val audio = ArrayDeque<AudioPacket>()
    private var config: ByteArray? = null

    fun config(next: ByteArray): Unit = monitor.locked {
        val size = { c: ByteArray? -> c?.let(::videoSize) }
        if (size(config) != size(next)) {
            video.clear()
            audio.clear()
        }
        config = next
    }

    fun add(frame: VideoFrame): Unit = monitor.locked {
        if (video.isEmpty() && !frame.isKey) return@locked
        video.addLast(frame)
        while (video.size > 1 && frame.ptsUs - video.first().ptsUs > windowUs) video.removeFirst()
        while (video.isNotEmpty() && !video.first().isKey) video.removeFirst()
        val start = video.firstOrNull()?.ptsUs ?: return@locked
        while (audio.isNotEmpty() && audio.first().ptsUs < start) audio.removeFirst()
    }

    fun add(packet: AudioPacket): Unit = monitor.locked {
        if (video.isNotEmpty()) audio.addLast(packet)
    }

    fun clear(): Unit = monitor.locked {
        video.clear()
        audio.clear()
    }

    /** How much is held, in microseconds. */
    val heldUs: Long
        get() = monitor.locked { if (video.size < 2) 0 else video.last().ptsUs - video.first().ptsUs }

    fun take(): Replay? = monitor.locked {
        val c = config ?: return@locked null
        if (video.isEmpty()) return@locked null
        Replay(c, video.toList(), audio.toList())
    }

    /** The frames from the latest keyframe on: what it takes to decode the picture now. */
    fun lastPicture(): Replay? = monitor.locked {
        val c = config ?: return@locked null
        val key = video.indexOfLast { it.isKey }
        if (key < 0) return@locked null
        Replay(c, video.subList(key, video.size).toList(), emptyList())
    }
}

class Replay(val config: ByteArray, val video: List<VideoFrame>, val audio: List<AudioPacket>)
