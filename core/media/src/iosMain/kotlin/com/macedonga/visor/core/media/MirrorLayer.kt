@file:OptIn(ExperimentalForeignApi::class)

package com.macedonga.visor.core.media

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.launch
import platform.AVFoundation.AVLayerVideoGravityResizeAspect
import platform.AVFoundation.AVQueuedSampleBufferRenderingStatusFailed
import platform.AVFoundation.AVSampleBufferDisplayLayer
import platform.AVFoundation.enqueueSampleBuffer
import platform.AVFoundation.flush
import platform.AVFoundation.flushAndRemoveImage
import platform.AVFoundation.status
import platform.CoreFoundation.CFRelease
import platform.CoreMedia.CMFormatDescriptionRef
import platform.CoreMedia.kCMSampleAttachmentKey_DisplayImmediately

/**
 * The Display's screen on an iPhone: its H.264 frames, each shown as it comes, into a layer that decodes them with
 * VideoToolbox. It starts on parameter sets and a key frame, and starts again on new parameter sets or a decoder error.
 */
class MirrorLayer(frames: SharedFlow<ScreencastFrame>) {
    val layer = AVSampleBufferDisplayLayer().apply { videoGravity = AVLayerVideoGravityResizeAspect }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1))

    init {
        scope.launch {
            var format: CMFormatDescriptionRef? = null
            var sets: ByteArray? = null
            var needKey = true
            var lastPts = -1L
            try {
                frames.collect { frame ->
                    // Parameter sets come alone, as a config frame, or in band before a key frame.
                    val inBand = annexBUnits(frame.data).filter { VideoCodec.AVC.isParameterSet(it) }
                    if (inBand.isNotEmpty()) {
                        val next = ByteRun(64).apply { inBand.forEach { write(START); write(it) } }.toByteArray()
                        if (!next.contentEquals(sets)) {
                            format?.let { CFRelease(it) }
                            format = videoFormat(next)
                            sets = next
                            layer.flush()
                            needKey = true
                        }
                    }
                    if (layer.status == AVQueuedSampleBufferRenderingStatusFailed) {
                        layer.flush()
                        needKey = true
                    }
                    if (frame.config) return@collect
                    val f = format ?: return@collect
                    val key = frame.key || VideoCodec.AVC.isKeyFrame(frame.data)
                    if (needKey && !key) return@collect
                    lastPts = maxOf(frame.timestampMs * 1000, lastPts + 1)
                    val sample = frameSample(f, VideoCodec.AVC, frame.data, lastPts, listOf(kCMSampleAttachmentKey_DisplayImmediately)) ?: return@collect
                    layer.enqueueSampleBuffer(sample)
                    CFRelease(sample)
                    needKey = false
                }
            } finally {
                format?.let { CFRelease(it) }
            }
        }
    }

    fun release() {
        scope.cancel()
        layer.flushAndRemoveImage()
    }

    private companion object {
        val START = byteArrayOf(0, 0, 0, 1)
    }
}
