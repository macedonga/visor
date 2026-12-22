@file:OptIn(ExperimentalForeignApi::class)

package com.macedonga.visor.core.media

import kotlinx.cinterop.CPointerVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.UByteVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.convert
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.pin
import kotlinx.cinterop.ptr
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.set
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import platform.CoreFoundation.CFArrayGetValueAtIndex
import platform.CoreFoundation.CFDictionaryAddValue
import platform.CoreFoundation.CFDictionaryCreateMutable
import platform.CoreFoundation.CFDictionarySetValue
import platform.CoreFoundation.CFNumberCreate
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFRetain
import platform.CoreFoundation.CFStringRef
import platform.CoreFoundation.kCFAllocatorDefault
import platform.CoreFoundation.kCFBooleanTrue
import platform.CoreFoundation.kCFNumberSInt32Type
import platform.CoreFoundation.kCFTypeDictionaryKeyCallBacks
import platform.CoreFoundation.kCFTypeDictionaryValueCallBacks
import platform.CoreGraphics.CGImageRelease
import platform.CoreImage.CIContext
import platform.CoreImage.CIImage
import platform.CoreImage.createCGImage
import platform.CoreMedia.CMBlockBufferCreateWithMemoryBlock
import platform.CoreMedia.CMBlockBufferRef
import platform.CoreMedia.CMBlockBufferRefVar
import platform.CoreMedia.CMBlockBufferReplaceDataBytes
import platform.CoreMedia.CMFormatDescriptionRef
import platform.CoreMedia.CMFormatDescriptionRefVar
import platform.CoreMedia.CMSampleBufferCreateReady
import platform.CoreMedia.CMSampleBufferGetSampleAttachmentsArray
import platform.CoreMedia.CMSampleBufferRef
import platform.CoreMedia.CMSampleBufferRefVar
import platform.CoreMedia.CMSampleTimingInfo
import platform.CoreMedia.CMVideoFormatDescriptionCreateFromH264ParameterSets
import platform.CoreMedia.CMVideoFormatDescriptionCreateFromHEVCParameterSets
import platform.CoreMedia.kCMSampleAttachmentKey_DisplayImmediately
import platform.CoreMedia.kCMSampleAttachmentKey_DoNotDisplay
import platform.CoreMedia.kCMTimeFlags_Valid
import platform.CoreVideo.CVImageBufferRef
import platform.CoreVideo.CVPixelBufferGetBaseAddress
import platform.CoreVideo.CVPixelBufferGetBytesPerRow
import platform.CoreVideo.CVPixelBufferGetHeight
import platform.CoreVideo.CVPixelBufferGetPixelFormatType
import platform.CoreVideo.CVPixelBufferGetWidth
import platform.CoreVideo.CVPixelBufferLockBaseAddress
import platform.CoreVideo.CVPixelBufferUnlockBaseAddress
import platform.CoreVideo.kCVPixelBufferHeightKey
import platform.CoreVideo.kCVPixelBufferLock_ReadOnly
import platform.CoreVideo.kCVPixelBufferPixelFormatTypeKey
import platform.CoreVideo.kCVPixelBufferWidthKey
import platform.CoreVideo.kCVPixelFormatType_32BGRA
import platform.UIKit.UIImage
import platform.UIKit.UIImageJPEGRepresentation
import platform.VideoToolbox.VTDecompressionSessionCreate
import platform.VideoToolbox.VTDecompressionSessionDecodeFrameWithOutputHandler
import platform.VideoToolbox.VTDecompressionSessionInvalidate
import platform.VideoToolbox.VTDecompressionSessionRefVar
import platform.VideoToolbox.VTDecompressionSessionWaitForAsynchronousFrames
import platform.posix.size_tVar

/**
 * The format of frames with the parameter sets in [config], Annex-B: an HEVC VPS, SPS and PPS, or an H.264 SPS and
 * PPS. Null when they do not make one.
 */
fun videoFormat(config: ByteArray): CMFormatDescriptionRef? {
    val codec = configCodec(config)
    // In the order the formats want them: VPS, SPS, PPS, or SPS, PPS.
    val sets = annexBUnits(config).filter { codec.isParameterSet(it) }
        .sortedBy { if (codec == VideoCodec.HEVC) hevcNalType(it) else it[0].toInt() and 0x1F }
    if (sets.size < if (codec == VideoCodec.HEVC) 3 else 2) return null
    val pinned = sets.map { it.pin() }
    return try {
        memScoped {
            val pointers = allocArray<CPointerVar<UByteVar>>(sets.size)
            val sizes = allocArray<size_tVar>(sets.size)
            sets.indices.forEach { i ->
                pointers[i] = pinned[i].addressOf(0).reinterpret()
                sizes[i] = sets[i].size.convert()
            }
            val out = alloc<CMFormatDescriptionRefVar>()
            val status = when (codec) {
                VideoCodec.HEVC -> CMVideoFormatDescriptionCreateFromHEVCParameterSets(kCFAllocatorDefault, sets.size.convert(), pointers, sizes, 4, null, out.ptr)
                VideoCodec.AVC -> CMVideoFormatDescriptionCreateFromH264ParameterSets(kCFAllocatorDefault, sets.size.convert(), pointers, sizes, 4, out.ptr)
            }
            if (status == 0) out.value else null
        }
    } finally {
        pinned.forEach { it.unpin() }
    }
}

/** [bytes] in a block buffer of their own; the caller releases it. */
internal fun blockOf(bytes: ByteArray): CMBlockBufferRef? = memScoped {
    if (bytes.isEmpty()) return null
    val block = alloc<CMBlockBufferRefVar>()
    if (CMBlockBufferCreateWithMemoryBlock(kCFAllocatorDefault, null, bytes.size.convert(), kCFAllocatorDefault, null, 0u, bytes.size.convert(), 0u, block.ptr) != 0) {
        return null
    }
    val made = block.value ?: return null
    if (bytes.usePinned { CMBlockBufferReplaceDataBytes(it.addressOf(0), made, 0u, bytes.size.convert()) } != 0) {
        CFRelease(made)
        return null
    }
    made
}

/** A frame's NAL units with four-byte lengths, as a sample carries them; its parameter sets stay with the format. */
private fun lengthPrefixed(codec: VideoCodec, data: ByteArray): ByteArray {
    val out = ByteRun(data.size + 16)
    for (unit in annexBUnits(data)) {
        if (codec.isParameterSet(unit)) continue
        out.write(unit.size ushr 24)
        out.write(unit.size ushr 16)
        out.write(unit.size ushr 8)
        out.write(unit.size)
        out.write(unit)
    }
    return out.toByteArray()
}

/** One Annex-B frame of [codec] as a sample of [format] at [ptsUs], with each of [marks] set on it. The caller releases it. */
fun frameSample(format: CMFormatDescriptionRef, codec: VideoCodec, data: ByteArray, ptsUs: Long, marks: List<CFStringRef?> = emptyList()): CMSampleBufferRef? = memScoped {
    val units = lengthPrefixed(codec, data)
    val blockRef = blockOf(units) ?: return null
    try {
        val timing = alloc<CMSampleTimingInfo>()
        timing.presentationTimeStamp.value = ptsUs
        timing.presentationTimeStamp.timescale = 1_000_000
        timing.presentationTimeStamp.flags = kCMTimeFlags_Valid
        timing.presentationTimeStamp.epoch = 0
        timing.decodeTimeStamp.flags = 0u
        timing.duration.flags = 0u
        val size = alloc<size_tVar>().apply { value = units.size.convert() }
        val sample = alloc<CMSampleBufferRefVar>()
        if (CMSampleBufferCreateReady(kCFAllocatorDefault, blockRef, format, 1, 1, timing.ptr, 1, size.ptr, sample.ptr) != 0) return null
        val made = sample.value ?: return null
        if (marks.isNotEmpty()) {
            CMSampleBufferGetSampleAttachmentsArray(made, true)?.let { attachments ->
                CFArrayGetValueAtIndex(attachments, 0)?.let { first -> marks.forEach { CFDictionarySetValue(first.reinterpret(), it, kCFBooleanTrue) } }
            }
        }
        made
    } finally {
        CFRelease(blockRef)
    }
}

/** A frame for the screen: shown as soon as it is decoded, or with [show] false decoded and not shown. */
fun screenSample(format: CMFormatDescriptionRef, frame: VideoFrame, show: Boolean): CMSampleBufferRef? =
    frameSample(format, frame.codec, frame.data, frame.ptsUs, listOf(if (show) kCMSampleAttachmentKey_DisplayImmediately else kCMSampleAttachmentKey_DoNotDisplay))

/** The picture of [picture], decoded with VideoToolbox from its keyframe on, as a JPEG at [quality] out of 100. */
suspend fun frameJpeg(picture: Replay, quality: Int): ByteArray? = withContext(Dispatchers.Default) {
    val format = videoFormat(picture.config) ?: return@withContext null
    try {
        val image = decodeLast(format, picture.video) ?: return@withContext null
        try {
            val ci = CIImage.imageWithCVImageBuffer(image)
            val cg = CIContext.contextWithOptions(null).createCGImage(ci, fromRect = ci.extent) ?: return@withContext null
            try {
                val jpeg = UIImageJPEGRepresentation(UIImage.imageWithCGImage(cg), quality / 100.0) ?: return@withContext null
                jpeg.bytes?.readBytes(jpeg.length.toInt())
            } finally {
                CGImageRelease(cg)
            }
        } finally {
            CFRelease(image)
        }
    } finally {
        CFRelease(format)
    }
}

/**
 * The colours of [key], a keyframe of [format], as [w] by [h] ARGB pixels row by row, each the mean of its part of
 * the picture. VideoToolbox decodes it small, in BGRA, so little is left to add up.
 */
fun keyColours(format: CMFormatDescriptionRef, key: VideoFrame, w: Int, h: Int): IntArray? = memScoped {
    val attributes = CFDictionaryCreateMutable(null, 3, kCFTypeDictionaryKeyCallBacks.ptr, kCFTypeDictionaryValueCallBacks.ptr)
    val numbers = listOf(
        kCVPixelBufferPixelFormatTypeKey to kCVPixelFormatType_32BGRA.toInt(),
        kCVPixelBufferWidthKey to w * GLOW_SCALE,
        kCVPixelBufferHeightKey to h * GLOW_SCALE,
    ).map { (name, n) -> name to CFNumberCreate(null, kCFNumberSInt32Type, alloc<IntVar>().apply { value = n }.ptr) }
    numbers.forEach { (name, number) -> CFDictionaryAddValue(attributes, name, number) }
    val image = try {
        decodeLast(format, listOf(key), attributes)
    } finally {
        numbers.forEach { (_, number) -> number?.let { CFRelease(it) } }
        attributes?.let { CFRelease(it) }
    } ?: return null
    try {
        if (CVPixelBufferGetPixelFormatType(image) != kCVPixelFormatType_32BGRA) return null
        if (CVPixelBufferLockBaseAddress(image, kCVPixelBufferLock_ReadOnly) != 0) return null
        try {
            val base = CVPixelBufferGetBaseAddress(image)?.reinterpret<UByteVar>() ?: return null
            val stride = CVPixelBufferGetBytesPerRow(image).toInt()
            val width = CVPixelBufferGetWidth(image).toInt()
            val height = CVPixelBufferGetHeight(image).toInt()
            if (width < w || height < h) return null
            IntArray(w * h) { cell ->
                val cx = cell % w
                val cy = cell / w
                var r = 0L
                var g = 0L
                var b = 0L
                var n = 0
                for (y in cy * height / h until (cy + 1) * height / h) {
                    for (x in cx * width / w until (cx + 1) * width / w) {
                        val at = y * stride + x * 4
                        b += base[at].toLong()
                        g += base[at + 1].toLong()
                        r += base[at + 2].toLong()
                        n++
                    }
                }
                if (n == 0) 0 else (0xFF shl 24) or ((r / n).toInt() shl 16) or ((g / n).toInt() shl 8) or (b / n).toInt()
            }
        } finally {
            CVPixelBufferUnlockBaseAddress(image, kCVPixelBufferLock_ReadOnly)
        }
    } finally {
        CFRelease(image)
    }
}

// Each glow pixel is the mean of this many by this many decoded ones.
private const val GLOW_SCALE = 8

// The last picture [frames] decode to, retained for the caller; in the [attributes] given, or as the decoder likes.
private fun decodeLast(format: CMFormatDescriptionRef, frames: List<VideoFrame>, attributes: platform.CoreFoundation.CFDictionaryRef? = null): CVImageBufferRef? = memScoped {
    val session = alloc<VTDecompressionSessionRefVar>()
    if (VTDecompressionSessionCreate(kCFAllocatorDefault, format, null, attributes, null, session.ptr) != 0) return null
    val decoder = session.value ?: return null
    var last: CVImageBufferRef? = null
    try {
        for (frame in frames) {
            val sample = frameSample(format, frame.codec, frame.data, frame.ptsUs) ?: continue
            try {
                // Without asynchronous decoding the handler runs before this returns.
                VTDecompressionSessionDecodeFrameWithOutputHandler(decoder, sample, 0u, null) { status, _, image, _, _ ->
                    if (status == 0 && image != null) {
                        last?.let { CFRelease(it) }
                        last = CFRetain(image)?.reinterpret()
                    }
                }
            } finally {
                CFRelease(sample)
            }
        }
    } finally {
        // A frame the decoder still holds comes out here, before the session goes.
        VTDecompressionSessionWaitForAsynchronousFrames(decoder)
        VTDecompressionSessionInvalidate(decoder)
        CFRelease(decoder)
    }
    last
}
