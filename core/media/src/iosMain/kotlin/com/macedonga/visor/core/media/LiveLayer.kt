@file:OptIn(ExperimentalForeignApi::class)

package com.macedonga.visor.core.media

import kotlin.concurrent.Volatile
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import platform.AVFoundation.AVLayerVideoGravityResizeAspectFill
import platform.AVFoundation.AVQueuedSampleBufferRenderingStatusFailed
import platform.AVFoundation.AVSampleBufferDisplayLayer
import platform.AVFoundation.enqueueSampleBuffer
import platform.AVFoundation.flush
import platform.AVFoundation.flushAndRemoveImage
import platform.AVFoundation.status
import platform.CoreFoundation.CFRelease
import platform.CoreMedia.CMFormatDescriptionRef
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue

/**
 * The stream's picture on an iPhone: each frame at its turn into a layer that decodes it with VideoToolbox, rebuilt on
 * a new stream, size or parameter sets. [onShown] runs on the main thread for each frame shown.
 */
class LiveLayer(private val live: LiveStream) {
    val layer = AVSampleBufferDisplayLayer().apply { videoGravity = AVLayerVideoGravityResizeAspectFill }
    var onShown: () -> Unit = {}

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1))

    init {
        scope.launch { feed() }
    }

    // The light around the window: the colours of the last keyframe, decoded small, at the size last asked for.
    @Volatile private var glow: IntArray? = null
    @Volatile private var glowSize: Pair<Int, Int>? = null
    private var glowing: Job? = null
    private var glowAt = 0L

    /** The picture's colours, [w] by [h] ARGB pixels; null before the first keyframe is in. */
    fun colours(w: Int, h: Int): IntArray? {
        glowSize = w to h
        return glow?.takeIf { it.size == w * h }
    }

    private fun glowFrom(key: VideoFrame, config: ByteArray?) {
        val (w, h) = glowSize ?: return
        val now = streamClockNs()
        if (config == null || glowing?.isActive == true || now - glowAt < GLOW_GAP_NS) return
        glowAt = now
        glowing = scope.launch(Dispatchers.Default) {
            val format = videoFormat(config) ?: return@launch
            try {
                keyColours(format, key, w, h)?.let { glow = it }
            } finally {
                CFRelease(format)
            }
        }
    }

    private suspend fun feed() {
        var format: CMFormatDescriptionRef? = null
        var playout = Playout()
        var generation = -1
        var lastSeq = -1L
        var needKey = true
        var needKeySince = streamClockNs()
        var fedConfig: ByteArray? = null
        var shown = 0L
        var shownBase = 0L
        var shownAt = streamClockNs()

        fun wantKey() {
            if (!needKey) needKeySince = streamClockNs()
            needKey = true
        }

        fun use(config: ByteArray?) {
            format?.let { CFRelease(it) }
            format = config?.let(::videoFormat)
            fedConfig = config
            config?.let(::videoSize)?.let { (w, h) -> live.decodedSize.value = VideoSize(w, h) }
            layer.flush()
            wantKey()
        }

        try {
            live.receiver.frames.collect { frame ->
                val failed = layer.status == AVQueuedSampleBufferRenderingStatusFailed
                if (live.generation.value != generation || failed) {
                    if (failed) live.note("The decoder failed; starting a new one")
                    playout = Playout()
                    shownBase = shown
                    generation = live.generation.value
                    use(live.receiver.codecConfig.value)
                }
                val config = live.receiver.codecConfig.value
                if (config != null && !config.contentEquals(fedConfig)) use(config)

                if (lastSeq >= 0 && frame.seq != lastSeq + 1) wantKey()
                lastSeq = frame.seq
                val due = playout.due(frame.ptsUs, frame.arrivedNs)

                if (needKey && !frame.isKey) {
                    live.skipped.value += 1
                    val now = streamClockNs()
                    if ((now - needKeySince) / 1_000_000 > KEY_WAIT_MS) {
                        live.requestKeyframe()
                        needKeySince = now
                    }
                    return@collect
                }
                val early = (due - streamClockNs()) / 1_000_000
                if (early > 0) delay(early)
                val now = streamClockNs()
                live.waitMs.value = (now - frame.arrivedNs) / 1_000_000
                val show = (now - due) / 1_000_000 <= CATCH_UP_MS
                val sample = format?.let { screenSample(it, frame, show) }
                if (sample == null) {
                    wantKey()
                } else {
                    layer.enqueueSampleBuffer(sample)
                    CFRelease(sample)
                    needKey = false
                    if (frame.isKey) glowFrom(frame, fedConfig)
                    if (show) {
                        shown++
                        dispatch_async(dispatch_get_main_queue()) { onShown() }
                    }
                }

                if (now - shownAt >= 1_000_000_000L) {
                    live.shownFps.value = ((shown - shownBase) * 1_000_000_000L / (now - shownAt)).toInt()
                    shownBase = shown
                    shownAt = now
                }
            }
        } finally {
            format?.let { CFRelease(it) }
        }
    }

    fun release() {
        scope.cancel()
        layer.flushAndRemoveImage()
    }

    private companion object {
        // Later than this past its turn, a frame is decoded but not shown, so the decoder catches up without a keyframe.
        const val CATCH_UP_MS = 250L

        // Waiting this long for a keyframe, configure the stream again: that restarts the encoder on one.
        const val KEY_WAIT_MS = 2_000L

        // The glow is decoded from a keyframe at most this often.
        const val GLOW_GAP_NS = 250_000_000L
    }
}
