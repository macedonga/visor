@file:OptIn(ExperimentalForeignApi::class)

package com.macedonga.visor.core.media

import kotlinx.cinterop.CPointer
import kotlinx.cinterop.DoubleVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.useContents
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import platform.AVFoundation.AVAssetImageGenerator
import platform.AVFoundation.AVAssetReader
import platform.AVFoundation.AVAssetReaderTrackOutput
import platform.AVFoundation.AVAssetTrack
import platform.AVFoundation.AVMediaTypeVideo
import platform.AVFoundation.AVURLAsset
import platform.AVFoundation.tracksWithMediaType
import platform.CoreFoundation.CFDataCreateMutable
import platform.CoreFoundation.CFDataGetBytePtr
import platform.CoreFoundation.CFDataGetLength
import platform.CoreFoundation.CFDictionaryCreateMutable
import platform.CoreFoundation.CFDictionaryCreateMutableCopy
import platform.CoreFoundation.CFDictionaryGetValue
import platform.CoreFoundation.CFDictionaryRef
import platform.CoreFoundation.CFDictionarySetValue
import platform.CoreFoundation.CFMutableDictionaryRef
import platform.CoreFoundation.CFNumberCreate
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFStringCreateWithCString
import platform.CoreFoundation.CFStringRef
import platform.CoreFoundation.CFURLRef
import platform.CoreFoundation.kCFBooleanTrue
import platform.CoreFoundation.kCFNumberDoubleType
import platform.CoreFoundation.kCFNumberIntType
import platform.CoreFoundation.kCFStringEncodingUTF8
import platform.CoreFoundation.kCFTypeDictionaryKeyCallBacks
import platform.CoreFoundation.kCFTypeDictionaryValueCallBacks
import platform.CoreGraphics.CGBitmapContextCreate
import platform.CoreGraphics.CGColorSpaceCreateWithName
import platform.CoreGraphics.CGColorSpaceRelease
import platform.CoreGraphics.CGContextDrawImage
import platform.CoreGraphics.CGContextRelease
import platform.CoreGraphics.CGContextSetInterpolationQuality
import platform.CoreGraphics.CGImageAlphaInfo
import platform.CoreGraphics.CGImageCreateWithImageInRect
import platform.CoreGraphics.CGImageGetHeight
import platform.CoreGraphics.CGImageGetWidth
import platform.CoreGraphics.CGImageRef
import platform.CoreGraphics.CGImageRelease
import platform.CoreGraphics.CGRectMake
import platform.CoreGraphics.CGSizeMake
import platform.CoreGraphics.kCGColorSpaceSRGB
import platform.CoreGraphics.kCGInterpolationHigh
import platform.CoreMedia.CMSampleBufferGetNumSamples
import platform.CoreMedia.CMSampleBufferGetPresentationTimeStamp
import platform.CoreMedia.CMTimeMake
import platform.Foundation.CFBridgingRetain
import platform.Foundation.NSDate
import platform.Foundation.NSDateFormatter
import platform.Foundation.NSLocale
import platform.Foundation.NSTimeZone
import platform.Foundation.NSURL
import platform.Foundation.dateWithTimeIntervalSince1970
import platform.Foundation.localTimeZone
import platform.ImageIO.CGImageDestinationAddImage
import platform.ImageIO.CGImageDestinationCreateWithData
import platform.ImageIO.CGImageDestinationFinalize
import platform.ImageIO.CGImageSourceCopyPropertiesAtIndex
import platform.ImageIO.CGImageSourceCreateThumbnailAtIndex
import platform.ImageIO.CGImageSourceCreateWithURL
import platform.ImageIO.CGImageSourceRef
import platform.ImageIO.kCGImageDestinationLossyCompressionQuality
import platform.ImageIO.kCGImagePropertyExifDateTimeDigitized
import platform.ImageIO.kCGImagePropertyExifDateTimeOriginal
import platform.ImageIO.kCGImagePropertyExifDictionary
import platform.ImageIO.kCGImagePropertyExifOffsetTime
import platform.ImageIO.kCGImagePropertyExifOffsetTimeDigitized
import platform.ImageIO.kCGImagePropertyExifOffsetTimeOriginal
import platform.ImageIO.kCGImagePropertyExifPixelXDimension
import platform.ImageIO.kCGImagePropertyExifPixelYDimension
import platform.ImageIO.kCGImagePropertyOrientation
import platform.ImageIO.kCGImagePropertyPixelHeight
import platform.ImageIO.kCGImagePropertyPixelWidth
import platform.ImageIO.kCGImagePropertyTIFFDateTime
import platform.ImageIO.kCGImagePropertyTIFFDictionary
import platform.ImageIO.kCGImagePropertyTIFFOrientation
import platform.ImageIO.kCGImagePropertyTIFFSoftware
import platform.ImageIO.kCGImageSourceCreateThumbnailFromImageAlways
import platform.ImageIO.kCGImageSourceCreateThumbnailWithTransform
import platform.ImageIO.kCGImageSourceThumbnailMaxPixelSize
import platform.posix.memcpy

// The iPhone's half of Android's Develop.kt: a still upright, matched to its clip, as a JPEG with the camera's metadata.

/** A photo as the gallery keeps it: the JPEG, and where in its clip it was taken, as the frame's index and time. */
class DevelopedStill(val jpeg: ByteArray, val key: Pair<Int, Long>?)

/**
 * The glasses' [still] upright, matched against the frames of [clip] when there is one, cut to the middle 4:3 band
 * for a [landscape] capture, and written as a JPEG carrying the HEIC's metadata, upright, dated [takenAt] in the
 * phone's own time. Null when ImageIO cannot read the still.
 */
fun developStill(still: DiskFile, clip: DiskFile?, landscape: Boolean, takenAt: Long): DevelopedStill? {
    val url = NSURL.fileURLWithPath(still.getPath())
    val source = imageSource(url) ?: return null
    val facts = CGImageSourceCopyPropertiesAtIndex(source, 0u, null)
    try {
        val whole = uprightImage(source, facts) ?: return null
        try {
            // The clip is matched against the whole frame, which it shows.
            val key = clip?.let { matchFrame(NSURL.fileURLWithPath(it.getPath()), whole) }
            val picture = if (landscape) landscapeCrop(whole) else null
            try {
                val jpeg = jpegOf(picture ?: whole, facts, takenAt) ?: return null
                return DevelopedStill(jpeg, key)
            } finally {
                picture?.let(::CGImageRelease)
            }
        } finally {
            CGImageRelease(whole)
        }
    } finally {
        facts?.let(::CFRelease)
        CFRelease(source)
    }
}

/** The image source of the file at [url], or null. */
fun imageSource(url: NSURL): CGImageSourceRef? {
    @Suppress("UNCHECKED_CAST")
    val file = CFBridgingRetain(url) as CFURLRef? ?: return null
    return CGImageSourceCreateWithURL(file, null).also { CFRelease(file) }
}

/** The whole picture of [source], decoded the right way up, at its full size. */
fun uprightImage(source: CGImageSourceRef, facts: CFDictionaryRef?): CGImageRef? = memScoped {
    val width = measure(facts, kCGImagePropertyPixelWidth) ?: return null
    val height = measure(facts, kCGImagePropertyPixelHeight) ?: return null
    val side = alloc<IntVar>().apply { value = maxOf(width, height) }
    val size = CFNumberCreate(null, kCFNumberIntType, side.ptr)
    val options = CFDictionaryCreateMutable(null, 3, kCFTypeDictionaryKeyCallBacks.ptr, kCFTypeDictionaryValueCallBacks.ptr)
    CFDictionarySetValue(options, kCGImageSourceCreateThumbnailFromImageAlways, kCFBooleanTrue)
    CFDictionarySetValue(options, kCGImageSourceCreateThumbnailWithTransform, kCFBooleanTrue)
    CFDictionarySetValue(options, kCGImageSourceThumbnailMaxPixelSize, size)
    CGImageSourceCreateThumbnailAtIndex(source, 0u, options).also {
        CFRelease(options)
        CFRelease(size)
    }
}

/** A landscape capture's picture: the middle 4:3 band of the portrait frame, the whole width across. */
private fun landscapeCrop(image: CGImageRef): CGImageRef? {
    val w = CGImageGetWidth(image).toInt()
    val h = CGImageGetHeight(image).toInt()
    if (w >= h) return null
    val band = w * 3 / 4
    return CGImageCreateWithImageInRect(image, CGRectMake(0.0, ((h - band) / 2).toDouble(), w.toDouble(), band.toDouble()))
}

/** [image] as a JPEG with [facts] (the HEIC's), upright and of its own size, its times [takenAt] in the phone's zone. */
fun jpegOf(image: CGImageRef, facts: CFDictionaryRef?, takenAt: Long?): ByteArray? {
    val data = CFDataCreateMutable(null, 0) ?: return null
    try {
        val type = CFStringCreateWithCString(null, "public.jpeg", kCFStringEncodingUTF8)
        val destination = CGImageDestinationCreateWithData(data, type, 1u, null)
        type?.let(::CFRelease)
        destination ?: return null
        val meta = if (facts != null) CFDictionaryCreateMutableCopy(null, 0, facts)
        else CFDictionaryCreateMutable(null, 0, kCFTypeDictionaryKeyCallBacks.ptr, kCFTypeDictionaryValueCallBacks.ptr)
        val width = CGImageGetWidth(image).toInt()
        val height = CGImageGetHeight(image).toInt()
        setNumber(meta, kCGImagePropertyOrientation, 1)
        // The glasses write UTC with no offset, which galleries read as local time or not at all: the capture's own
        // time goes in instead, as local time with its offset, as Android writes it.
        val stamp = takenAt?.let { exifTime(it, "yyyy:MM:dd HH:mm:ss") }
        val offset = takenAt?.let { exifTime(it, "xxx") }
        inner(meta, facts, kCGImagePropertyTIFFDictionary) {
            setNumber(it, kCGImagePropertyTIFFOrientation, 1)
            setText(it, kCGImagePropertyTIFFSoftware, "Visor")
            stamp?.let { s -> setText(it, kCGImagePropertyTIFFDateTime, s) }
        }
        inner(meta, facts, kCGImagePropertyExifDictionary) {
            setNumber(it, kCGImagePropertyExifPixelXDimension, width)
            setNumber(it, kCGImagePropertyExifPixelYDimension, height)
            if (stamp != null && offset != null) {
                for (key in listOf(kCGImagePropertyExifDateTimeOriginal, kCGImagePropertyExifDateTimeDigitized)) setText(it, key, stamp)
                for (key in listOf(kCGImagePropertyExifOffsetTimeOriginal, kCGImagePropertyExifOffsetTime, kCGImagePropertyExifOffsetTimeDigitized)) setText(it, key, offset)
            }
        }
        memScoped {
            val quality = alloc<DoubleVar>().apply { value = JPEG_QUALITY }
            val number = CFNumberCreate(null, kCFNumberDoubleType, quality.ptr)
            CFDictionarySetValue(meta, kCGImageDestinationLossyCompressionQuality, number)
            CFRelease(number)
        }
        CGImageDestinationAddImage(destination, image, meta)
        val done = CGImageDestinationFinalize(destination)
        meta?.let(::CFRelease)
        CFRelease(destination)
        if (!done) return null
        val out = ByteArray(CFDataGetLength(data).toInt())
        if (out.isNotEmpty()) out.usePinned { memcpy(it.addressOf(0), CFDataGetBytePtr(data), out.size.convert()) }
        return out
    } finally {
        CFRelease(data)
    }
}

private fun exifTime(at: Long, format: String): String = NSDateFormatter().apply {
    locale = NSLocale("en_US_POSIX")
    timeZone = NSTimeZone.localTimeZone
    dateFormat = format
}.stringFromDate(NSDate.dateWithTimeIntervalSince1970(at / 1000.0))

/** Every frame's presentation time in the clip at [url], in order, in microseconds: the first microsecond each shows. */
fun clipFrameTimesUs(url: NSURL): List<Long> {
    val asset = AVURLAsset.URLAssetWithURL(url, options = null)
    val track = asset.tracksWithMediaType(AVMediaTypeVideo).firstOrNull() as? AVAssetTrack ?: return emptyList()
    val reader = AVAssetReader.assetReaderWithAsset(asset, error = null) ?: return emptyList()
    val output = AVAssetReaderTrackOutput.assetReaderTrackOutputWithTrack(track, outputSettings = null)
    output.alwaysCopiesSampleData = false
    if (!reader.canAddOutput(output)) return emptyList()
    reader.addOutput(output)
    if (!reader.startReading()) return emptyList()
    val out = ArrayList<Long>()
    while (true) {
        val sample = output.copyNextSampleBuffer() ?: break
        if (CMSampleBufferGetNumSamples(sample) > 0) {
            CMSampleBufferGetPresentationTimeStamp(sample).useContents {
                // Rounded up: a frame asked for at its own time, with no tolerance, is that frame and not the one before.
                if (timescale > 0 && value >= 0) out += (value * 1_000_000 + timescale - 1) / timescale
            }
        }
        CFRelease(sample)
    }
    reader.cancelReading()
    return out.sorted()
}

/** The frame of the clip at [url] that shows at [us], upright, within [maxSide] pixels when given. The caller releases it. */
fun clipFrame(url: NSURL, us: Long, maxSide: Int? = null): CGImageRef? = clipFrames(url, listOf(us), maxSide?.let { it to it }).firstOrNull()

/** The frames of the clip at [url] at each of [timesUs], upright, within [maxSize] pixels when given; null where one could not be read. */
fun clipFrames(url: NSURL, timesUs: List<Long>, maxSize: Pair<Int, Int>? = null): List<CGImageRef?> {
    val generator = AVAssetImageGenerator(asset = AVURLAsset.URLAssetWithURL(url, options = null))
    generator.appliesPreferredTrackTransform = true
    generator.requestedTimeToleranceBefore = CMTimeMake(0, 1)
    generator.requestedTimeToleranceAfter = CMTimeMake(0, 1)
    if (maxSize != null) generator.maximumSize = CGSizeMake(maxSize.first.toDouble(), maxSize.second.toDouble())
    return timesUs.map { generator.copyCGImageAtTime(CMTimeMake(it, 1_000_000), actualTime = null, error = null) }
}

/** The clip's frame that looks most like [still]: where in the clip the photo was taken, as the frame's index and time. */
private fun matchFrame(clip: NSURL, still: CGImageRef): Pair<Int, Long>? {
    val times = clipFrameTimesUs(clip)
    if (times.isEmpty()) return null
    val target = grey(still) ?: return null
    // The still is one of the clip's first frames.
    val frames = clipFrames(clip, times.take(MATCH_FRAMES), MATCH_SIZE to MATCH_SIZE).map { frame ->
        frame?.let { grey(it).also { _ -> CGImageRelease(it) } }
    }
    if (frames.any { it == null }) return null
    val best = nearestFrame(target, frames.filterNotNull())
    return if (best < 0) null else best to times[best]
}

/** [image] as the small grey picture frames are compared by ([matchGrey]). */
private fun grey(image: CGImageRef): DoubleArray? {
    val bytes = ByteArray(MATCH_WIDTH * MATCH_HEIGHT * 4)
    val space = CGColorSpaceCreateWithName(kCGColorSpaceSRGB)
    val drawn = bytes.usePinned { pinned ->
        val context = CGBitmapContextCreate(
            pinned.addressOf(0), MATCH_WIDTH.convert(), MATCH_HEIGHT.convert(), 8u, (MATCH_WIDTH * 4).convert(), space,
            CGImageAlphaInfo.kCGImageAlphaNoneSkipLast.value,
        ) ?: return@usePinned false
        CGContextSetInterpolationQuality(context, kCGInterpolationHigh)
        CGContextDrawImage(context, CGRectMake(0.0, 0.0, MATCH_WIDTH.toDouble(), MATCH_HEIGHT.toDouble()), image)
        CGContextRelease(context)
        true
    }
    CGColorSpaceRelease(space)
    if (!drawn) return null
    val px = IntArray(MATCH_WIDTH * MATCH_HEIGHT) { i ->
        ((bytes[i * 4].toInt() and 0xFF) shl 16) or ((bytes[i * 4 + 1].toInt() and 0xFF) shl 8) or (bytes[i * 4 + 2].toInt() and 0xFF)
    }
    return matchGrey(px)
}

/** A copy of the dictionary [key] holds in [facts], changed by [change] and put in [meta]. */
private fun inner(meta: CFMutableDictionaryRef?, facts: CFDictionaryRef?, key: CFStringRef?, change: (CFMutableDictionaryRef?) -> Unit) {
    val held = facts?.let { CFDictionaryGetValue(it, key) }
    @Suppress("UNCHECKED_CAST")
    val copy = if (held != null) CFDictionaryCreateMutableCopy(null, 0, held as CFDictionaryRef)
    else CFDictionaryCreateMutable(null, 0, kCFTypeDictionaryKeyCallBacks.ptr, kCFTypeDictionaryValueCallBacks.ptr)
    change(copy)
    CFDictionarySetValue(meta, key, copy)
    copy?.let(::CFRelease)
}

private fun setNumber(dictionary: CFMutableDictionaryRef?, key: CFStringRef?, value: Int) = memScoped {
    val n = alloc<IntVar>().apply { this.value = value }
    val number = CFNumberCreate(null, kCFNumberIntType, n.ptr)
    CFDictionarySetValue(dictionary, key, number)
    CFRelease(number)
}

private fun setText(dictionary: CFMutableDictionaryRef?, key: CFStringRef?, value: String) {
    val text = CFStringCreateWithCString(null, value, kCFStringEncodingUTF8)
    CFDictionarySetValue(dictionary, key, text)
    text?.let(::CFRelease)
}

private fun measure(facts: CFDictionaryRef?, key: CFStringRef?): Int? = memScoped {
    val held: CPointer<*> = facts?.let { CFDictionaryGetValue(it, key) } ?: return null
    val value = alloc<IntVar>()
    if (platform.CoreFoundation.CFNumberGetValue(held.reinterpret(), kCFNumberIntType, value.ptr)) value.value else null
}

private const val JPEG_QUALITY = 0.95

// Frames are matched small; the grey picture is smaller still.
private const val MATCH_SIZE = 256
