@file:OptIn(ExperimentalForeignApi::class)

package com.macedonga.visor.core.media

import kotlin.concurrent.AtomicInt
import kotlin.concurrent.Volatile
import kotlinx.cinterop.CPointerVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.UByteVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.readValue
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.useContents
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import platform.CoreFoundation.CFArrayGetValueAtIndex
import platform.CoreFoundation.CFDictionaryGetValue
import platform.CoreFoundation.CFNumberCreate
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFStringRef
import platform.CoreFoundation.CFTypeRef
import platform.CoreFoundation.kCFBooleanFalse
import platform.CoreFoundation.kCFBooleanTrue
import platform.CoreFoundation.kCFNumberSInt32Type
import platform.CoreMedia.CMBlockBufferCopyDataBytes
import platform.CoreMedia.CMBlockBufferGetDataLength
import platform.CoreMedia.CMFormatDescriptionRef
import platform.CoreMedia.CMSampleBufferGetDataBuffer
import platform.CoreMedia.CMSampleBufferGetFormatDescription
import platform.CoreMedia.CMSampleBufferGetPresentationTimeStamp
import platform.CoreMedia.CMSampleBufferGetSampleAttachmentsArray
import platform.CoreMedia.CMSampleBufferRef
import platform.CoreMedia.CMVideoFormatDescriptionGetH264ParameterSetAtIndex
import platform.CoreMedia.kCMSampleAttachmentKey_NotSync
import platform.CoreMedia.kCMTimeInvalid
import platform.CoreMedia.kCMVideoCodecType_H264
import platform.Foundation.NSLock
import platform.VideoToolbox.VTCompressionSessionCompleteFrames
import platform.VideoToolbox.VTCompressionSessionCreate
import platform.VideoToolbox.VTCompressionSessionEncodeFrameWithOutputHandler
import platform.VideoToolbox.VTCompressionSessionInvalidate
import platform.VideoToolbox.VTCompressionSessionPrepareToEncodeFrames
import platform.VideoToolbox.VTCompressionSessionRef
import platform.VideoToolbox.VTCompressionSessionRefVar
import platform.VideoToolbox.VTDecompressionSessionCreate
import platform.VideoToolbox.VTDecompressionSessionDecodeFrameWithOutputHandler
import platform.VideoToolbox.VTDecompressionSessionInvalidate
import platform.VideoToolbox.VTDecompressionSessionRef
import platform.VideoToolbox.VTDecompressionSessionRefVar
import platform.VideoToolbox.VTDecompressionSessionWaitForAsynchronousFrames
import platform.VideoToolbox.VTSessionSetProperty
import platform.VideoToolbox.kVTCompressionPropertyKey_AllowFrameReordering
import platform.VideoToolbox.kVTCompressionPropertyKey_AverageBitRate
import platform.VideoToolbox.kVTCompressionPropertyKey_ExpectedFrameRate
import platform.VideoToolbox.kVTCompressionPropertyKey_MaxKeyFrameIntervalDuration
import platform.VideoToolbox.kVTCompressionPropertyKey_ProfileLevel
import platform.VideoToolbox.kVTCompressionPropertyKey_RealTime
import platform.VideoToolbox.kVTInvalidSessionErr
import platform.VideoToolbox.kVTProfileLevel_H264_High_4_1
import platform.posix.size_tVar

/**
 * The glasses' HEVC re-encoded to H.264 on an iPhone: VideoToolbox decodes each frame and hands the picture straight
 * to its H.264 encoder, High profile at level 4.1, a keyframe every two seconds, with no frames reordered.
 */
actual class AvcTranscoder actual constructor(
    width: Int,
    height: Int,
    hevcConfig: ByteArray,
    bitrate: Int,
    frameRate: Int,
    private val onConfig: (ByteArray) -> Unit,
    private val onFrame: (AvcFrame) -> Unit,
) {
    private val format: CMFormatDescriptionRef = checkNotNull(videoFormat(hevcConfig)) { "the stream's parameter sets do not parse" }
    private var decoder: VTDecompressionSessionRef? = null
    private var encoder: VTCompressionSessionRef? = null
    private var sentConfig: ByteArray? = null
    private val released = AtomicInt(0)
    // Held across a frame's decode and across the release, so no frame goes to a session let go.
    private val lock = NSLock()

    @Volatile
    private var broken = false

    actual val failed: Boolean get() = broken

    init {
        try {
            val e = memScoped {
                val out = alloc<VTCompressionSessionRefVar>()
                val status = VTCompressionSessionCreate(null, width, height, kCMVideoCodecType_H264, null, null, null, null, null, out.ptr)
                check(status == 0) { "the phone's H.264 encoder did not start ($status)" }
                checkNotNull(out.value)
            }
            encoder = e
            set(e, kVTCompressionPropertyKey_RealTime, kCFBooleanTrue)
            set(e, kVTCompressionPropertyKey_ProfileLevel, kVTProfileLevel_H264_High_4_1)
            set(e, kVTCompressionPropertyKey_AllowFrameReordering, kCFBooleanFalse)
            number(bitrate) { set(e, kVTCompressionPropertyKey_AverageBitRate, it) }
            number(frameRate) { set(e, kVTCompressionPropertyKey_ExpectedFrameRate, it) }
            number(KEY_INTERVAL_S) { set(e, kVTCompressionPropertyKey_MaxKeyFrameIntervalDuration, it) }
            VTCompressionSessionPrepareToEncodeFrames(e)
            decoder = memScoped {
                val out = alloc<VTDecompressionSessionRefVar>()
                val status = VTDecompressionSessionCreate(null, format, null, null, null, out.ptr)
                check(status == 0) { "the phone's HEVC decoder did not start ($status)" }
                checkNotNull(out.value)
            }
        } catch (e: Throwable) {
            release()
            throw e
        }
    }

    private fun set(session: VTCompressionSessionRef, key: CFStringRef?, value: CFTypeRef?) {
        VTSessionSetProperty(session, key, value)
    }

    private fun number(n: Int, use: (CFTypeRef?) -> Unit) = memScoped {
        val v = alloc<IntVar>().apply { value = n }
        val cf = CFNumberCreate(null, kCFNumberSInt32Type, v.ptr)
        try {
            use(cf)
        } finally {
            cf?.let { CFRelease(it) }
        }
    }

    actual fun feed(frame: VideoFrame) {
        if (broken || released.value != 0) return
        lock.lock()
        try {
            if (released.value != 0) return
            val d = decoder ?: return
            val sample = frameSample(format, VideoCodec.HEVC, frame.data, frame.ptsUs) ?: return
            try {
                // Without asynchronous decoding the picture is handed on before this returns.
                val status = VTDecompressionSessionDecodeFrameWithOutputHandler(d, sample, 0u, null) { status, _, image, pts, _ ->
                    val e = encoder
                    if (status == 0 && image != null && e != null) {
                        val encoded = VTCompressionSessionEncodeFrameWithOutputHandler(e, image, pts, kCMTimeInvalid.readValue(), null, null) { done, _, out ->
                            // Nothing may be thrown back into VideoToolbox: a frame the broadcast could not take ends it as a failure.
                            if (done != 0) broken = true else if (out != null) runCatching { emit(out) }.onFailure { broken = true }
                        }
                        if (encoded != 0) broken = true
                    }
                }
                if (status == kVTInvalidSessionErr) broken = true
            } finally {
                CFRelease(sample)
            }
        } finally {
            lock.unlock()
        }
    }

    private fun emit(sample: CMSampleBufferRef) {
        // Frames the encoder finishes while it is let go are dropped.
        if (released.value != 0) return
        val described = CMSampleBufferGetFormatDescription(sample) ?: return
        val config = parameterSets(described) ?: return
        if (!config.contentEquals(sentConfig)) {
            sentConfig = config
            onConfig(config)
        }
        val block = CMSampleBufferGetDataBuffer(sample) ?: return
        val size = CMBlockBufferGetDataLength(block).toInt()
        if (size <= 0) return
        val bytes = ByteArray(size)
        if (bytes.usePinned { CMBlockBufferCopyDataBytes(block, 0u, size.convert(), it.addressOf(0)) } != 0) return
        val pts = CMSampleBufferGetPresentationTimeStamp(sample).useContents { if (timescale > 0) value * 1_000_000L / timescale else 0L }
        onFrame(AvcFrame(pts, !notSync(sample), annexB(bytes)))
    }

    actual fun release() {
        if (!released.compareAndSet(0, 1)) return
        lock.lock()
        try {
            // Each session finishes what it holds before it goes, so no output handler runs on one let go.
            decoder?.let {
                VTDecompressionSessionWaitForAsynchronousFrames(it)
                VTDecompressionSessionInvalidate(it)
                CFRelease(it)
            }
            decoder = null
            encoder?.let {
                VTCompressionSessionCompleteFrames(it, kCMTimeInvalid.readValue())
                VTCompressionSessionInvalidate(it)
                CFRelease(it)
            }
            encoder = null
            CFRelease(format)
        } finally {
            lock.unlock()
        }
    }

    private companion object {
        const val KEY_INTERVAL_S = 2
    }
}

// The SPS and PPS of an H.264 format, Annex-B.
private fun parameterSets(format: CMFormatDescriptionRef): ByteArray? = memScoped {
    val count = alloc<size_tVar>()
    if (CMVideoFormatDescriptionGetH264ParameterSetAtIndex(format, 0u, null, null, count.ptr, null) != 0) return null
    val out = ByteRun(64)
    for (i in 0 until count.value.toInt()) {
        val pointer = alloc<CPointerVar<UByteVar>>()
        val size = alloc<size_tVar>()
        if (CMVideoFormatDescriptionGetH264ParameterSetAtIndex(format, i.convert(), pointer.ptr, size.ptr, null, null) != 0) return null
        val set = pointer.value?.readBytes(size.value.toInt()) ?: return null
        out.write(START)
        out.write(set)
    }
    out.toByteArray()
}

private fun notSync(sample: CMSampleBufferRef): Boolean {
    val attachments = CMSampleBufferGetSampleAttachmentsArray(sample, false) ?: return false
    val first = CFArrayGetValueAtIndex(attachments, 0) ?: return false
    return CFDictionaryGetValue(first.reinterpret(), kCMSampleAttachmentKey_NotSync) == kCFBooleanTrue
}

// Four-byte lengths, as VideoToolbox writes H.264, to start codes.
private fun annexB(units: ByteArray): ByteArray {
    val out = ByteRun(units.size + 16)
    var at = 0
    while (at + 4 <= units.size) {
        val n = ((units[at].toInt() and 0xFF) shl 24) or ((units[at + 1].toInt() and 0xFF) shl 16) or
            ((units[at + 2].toInt() and 0xFF) shl 8) or (units[at + 3].toInt() and 0xFF)
        at += 4
        if (n <= 0 || at + n > units.size) break
        out.write(START)
        out.write(units, at, n)
        at += n
    }
    return out.toByteArray()
}

private val START = byteArrayOf(0, 0, 0, 1)
