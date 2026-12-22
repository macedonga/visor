package com.macedonga.visor.shared

import androidx.compose.ui.graphics.ImageBitmap
import com.macedonga.visor.core.media.CaptureLibrary as ImportLibrary
import com.macedonga.visor.core.media.DiskFile
import com.macedonga.visor.core.media.Edit
import com.macedonga.visor.core.media.FileSink
import com.macedonga.visor.core.media.Kept
import com.macedonga.visor.core.media.clipFrame
import com.macedonga.visor.core.media.clipFrameTimesUs
import com.macedonga.visor.core.media.clipFrames
import com.macedonga.visor.core.media.coverScale
import com.macedonga.visor.core.media.head
import com.macedonga.visor.core.media.motionPhoto
import com.macedonga.visor.core.protocol.Monitor
import com.macedonga.visor.gallery.EDIT_PREVIEW_PX
import com.macedonga.visor.gallery.PhotoDarkroom
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.DoubleVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import platform.CoreFoundation.CFDictionaryCreateMutable
import platform.CoreFoundation.CFDictionaryCreateMutableCopy
import platform.CoreFoundation.CFDictionaryGetValue
import platform.CoreFoundation.CFDictionaryRef
import platform.CoreFoundation.CFDictionarySetValue
import platform.CoreFoundation.CFMutableDictionaryRef
import platform.CoreFoundation.CFNumberCreate
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFRetain
import platform.CoreFoundation.CFStringRef
import platform.CoreFoundation.CFURLRef
import platform.CoreFoundation.kCFBooleanTrue
import platform.CoreFoundation.kCFNumberDoubleType
import platform.CoreFoundation.kCFNumberIntType
import platform.CoreFoundation.kCFTypeDictionaryKeyCallBacks
import platform.CoreFoundation.kCFTypeDictionaryValueCallBacks
import platform.CoreGraphics.CGBitmapContextCreate
import platform.CoreGraphics.CGBitmapContextCreateImage
import platform.CoreGraphics.CGColorSpaceCreateWithName
import platform.CoreGraphics.CGColorSpaceRelease
import platform.CoreGraphics.CGContextDrawImage
import platform.CoreGraphics.CGContextRelease
import platform.CoreGraphics.CGContextRotateCTM
import platform.CoreGraphics.CGContextScaleCTM
import platform.CoreGraphics.CGContextSetInterpolationQuality
import platform.CoreGraphics.CGContextTranslateCTM
import platform.CoreGraphics.CGImageAlphaInfo
import platform.CoreGraphics.CGImageGetHeight
import platform.CoreGraphics.CGImageGetWidth
import platform.CoreGraphics.CGImageRef
import platform.CoreGraphics.CGImageRelease
import platform.CoreGraphics.CGImageRetain
import platform.CoreGraphics.kCGInterpolationHigh
import platform.CoreGraphics.CGRectMake
import platform.CoreGraphics.kCGColorSpaceSRGB
import platform.Foundation.CFBridgingRelease
import platform.Foundation.CFBridgingRetain
import platform.Foundation.NSData
import platform.Foundation.NSDate
import platform.Foundation.NSFileCreationDate
import platform.Foundation.NSFileHandle
import platform.Foundation.NSFileManager
import platform.Foundation.NSFileModificationDate
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURL
import platform.Foundation.NSUUID
import platform.Foundation.closeFile
import platform.Foundation.fileHandleForReadingFromURL
import platform.Foundation.readDataToEndOfFile
import platform.Foundation.seekToEndOfFile
import platform.Foundation.seekToFileOffset
import platform.Foundation.writeToURL
import platform.Foundation.dateWithTimeIntervalSince1970
import platform.ImageIO.CGImageDestinationAddImage
import platform.ImageIO.CGImageDestinationCreateWithURL
import platform.ImageIO.CGImageDestinationFinalize
import platform.ImageIO.CGImageSourceCopyPropertiesAtIndex
import platform.ImageIO.CGImageSourceCreateThumbnailAtIndex
import platform.ImageIO.CGImageSourceGetType
import platform.ImageIO.CGImageSourceRef
import platform.ImageIO.kCGImageDestinationLossyCompressionQuality
import platform.ImageIO.kCGImagePropertyExifDictionary
import platform.ImageIO.kCGImagePropertyExifPixelXDimension
import platform.ImageIO.kCGImagePropertyExifPixelYDimension
import platform.ImageIO.kCGImagePropertyOrientation
import platform.ImageIO.kCGImagePropertyPixelHeight
import platform.ImageIO.kCGImagePropertyPixelWidth
import platform.ImageIO.kCGImagePropertyTIFFDictionary
import platform.ImageIO.kCGImagePropertyTIFFOrientation
import platform.ImageIO.kCGImageSourceCreateThumbnailFromImageAlways
import platform.ImageIO.kCGImageSourceCreateThumbnailWithTransform
import platform.ImageIO.kCGImageSourceThumbnailMaxPixelSize
import platform.posix.memcpy

/** Where a photo is kept as it came, once it has been changed: in the app's own support folder, out of the gallery's sight. */
internal fun uneditedUrl(name: String): NSURL = uneditedFolder().URLByAppendingPathComponent(name)!!

private fun uneditedFolder(): NSURL = NSURL.fileURLWithPath(ImportLibrary.unedited().getPath(), isDirectory = true)

/**
 * The iPhone's darkroom: a photo is straightened and cut from the copy kept as it came, or from the frame of its clip
 * that was picked, with Core Graphics, and written over the library's file with ImageIO in its own format, its
 * camera's metadata upright, its date kept; a live photo stays a Motion Photo with its clip, as on Android.
 */
@OptIn(ExperimentalForeignApi::class)
internal class IosDarkroom(
    private val keep: (name: String, edit: Edit?) -> Unit,
    /** Where the import keeps a capture's own files, its sensor logs among them. */
    private val originals: (handle: String) -> DiskFile,
) : PhotoDarkroom {
    private val files = NSFileManager.defaultManager

    // A live photo's clip, the last clipBytes of its file, written out on its own while the editor reads it.
    private val clipLock = Monitor()
    private var clipFor: String? = null
    private var clipFile: NSURL? = null

    private fun clipOf(kept: Kept): NSURL? = clipLock.locked {
        if (kept.clipBytes <= 0) return@locked null
        val key = "${kept.uri}:${kept.clipBytes}"
        clipFile?.takeIf { clipFor == key && files.fileExistsAtPath(it.path!!) }?.let { return@locked it }
        clipFile?.let { files.removeItemAtURL(it, null) }
        clipFor = null
        clipFile = null
        val clip = tail(captureUrl(kept.uri), kept.clipBytes) ?: return@locked null
        val out = NSURL.fileURLWithPath(NSTemporaryDirectory() + "darkroom-" + NSUUID().UUIDString + ".mp4")
        if (!clip.writeToURL(out, atomically = true)) return@locked null
        clipFor = key
        clipFile = out
        out
    }

    override suspend fun frameTimes(kept: Kept): List<Long> = withContext(Dispatchers.Default) {
        clipOf(kept)?.let(::clipFrameTimesUs).orEmpty()
    }

    /** The clip's frames, small, for the editor's strip: one for each of [frameTimes], or none. */
    override suspend fun strip(kept: Kept): List<ImageBitmap> = withContext(Dispatchers.Default) {
        val clip = clipOf(kept) ?: return@withContext emptyList()
        val frames = clipFrames(clip, clipFrameTimesUs(clip), STRIP_HEIGHT * 4 to STRIP_HEIGHT).map { frame ->
            frame?.let { pixels(it).also { _ -> CGImageRelease(it) } }
        }
        if (frames.any { it == null }) emptyList() else frames.filterNotNull()
    }

    override suspend fun source(kept: Kept, frameUs: Long?): ImageBitmap? = withContext(Dispatchers.Default) {
        if (frameUs != null) {
            val clip = clipOf(kept) ?: return@withContext null
            return@withContext clipFrame(clip, frameUs, EDIT_PREVIEW_PX)?.let { pixels(it).also { _ -> CGImageRelease(it) } }
        }
        val unedited = uneditedUrl(kept.uri)
        photo(if (files.fileExistsAtPath(unedited.path!!)) unedited else captureUrl(kept.uri), EDIT_PREVIEW_PX)
    }

    override suspend fun roll(kept: Kept): Float? = withContext(Dispatchers.Default) {
        runCatching { sensorReading(originals(kept.handle), kept.shutterNs)?.rollDeg }.getOrNull()
    }

    override suspend fun apply(kept: Kept, edit: Edit): Kept = withContext(Dispatchers.Default) {
        val photo = captureUrl(kept.uri)
        val unedited = uneditedUrl(kept.uri)
        files.createDirectoryAtURL(uneditedFolder(), withIntermediateDirectories = true, attributes = null, error = null)
        // The first change keeps the photo as it came; each later one starts from it again.
        if (!files.fileExistsAtPath(unedited.path!!)) check(files.copyItemAtURL(photo, unedited, null)) { "the photo could not be kept" }
        val part = captureUrl(kept.uri + ".part")
        files.removeItemAtURL(part, null)
        // A live photo keeps its clip, read before its file is written again.
        val clip = if (kept.clipBytes > 0) checkNotNull(tail(unedited, kept.clipBytes)) { "the live photo's clip could not be read" } else null
        val made = when {
            edit.isOriginal -> files.copyItemAtURL(unedited, part, null)
            clip == null -> develop(unedited, edit, part)
            else -> {
                val frame = edit.frameUs?.let { us -> clipOf(kept)?.let { clipFrame(it, us) } ?: error("the picked frame could not be read") }
                try {
                    develop(unedited, edit, part, frame) && asMotionPhoto(part, clip.toBytes(), edit.frameUs ?: kept.keyFrameUs)
                } finally {
                    frame?.let(::CGImageRelease)
                }
            }
        }
        check(made) { "the photo could not be written" }
        files.removeItemAtURL(photo, null)
        check(files.moveItemAtURL(part, photo, null)) { "the photo could not be replaced" }
        // The library dates a photo by its file.
        val date = NSDate.dateWithTimeIntervalSince1970(kept.takenAt / 1000.0)
        files.setAttributes(mapOf<Any?, Any?>(NSFileCreationDate to date, NSFileModificationDate to date), ofItemAtPath = photo.path!!, error = null)
        if (edit.isOriginal) files.removeItemAtURL(unedited, null)
        keep(kept.uri, edit.takeUnless { it.isOriginal })
        kept.copy(edit = edit)
    }

    /** The JPEG at [file] with an XMP packet and [clip] after it: a Motion Photo showing [presentationUs]. */
    private fun asMotionPhoto(file: NSURL, clip: ByteArray, presentationUs: Long): Boolean {
        val written = DiskFile(file.path!!)
        val bytes = motionPhoto(written.head(written.length().toInt()), clip, presentationUs)
        val sink = FileSink(written)
        try {
            sink.write(bytes)
        } finally {
            sink.close()
        }
        return true
    }

    /** [from], or the clip's [frame] with [from]'s metadata, turned and cut as [edit] says, as Android's darkroom does it, written to [to]. */
    private fun develop(from: NSURL, edit: Edit, to: NSURL, frame: CGImageRef? = null): Boolean {
        val source = source(from) ?: return false
        val facts = CGImageSourceCopyPropertiesAtIndex(source, 0u, null)
        val image = frame?.let { CGImageRetain(it) } ?: upright(source, facts)
        if (image == null) {
            facts?.let(::CFRelease)
            CFRelease(source)
            return false
        }
        val cut = cut(image, edit)
        CGImageRelease(image)
        val written = cut != null && write(cut, CGImageSourceGetType(source), facts, to)
        cut?.let(::CGImageRelease)
        facts?.let(::CFRelease)
        CFRelease(source)
        return written
    }

    /** The whole photo, decoded the right way up. */
    private fun upright(source: CGImageSourceRef, facts: CFDictionaryRef?): CGImageRef? = memScoped {
        val width = measure(facts, kCGImagePropertyPixelWidth) ?: return null
        val height = measure(facts, kCGImagePropertyPixelHeight) ?: return null
        val side = alloc<IntVar>().apply { value = max(width, height).toInt() }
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

    /** Turned about its centre, grown to leave no empty corners, then cut: the same steps as Android's matrix. */
    private fun cut(image: CGImageRef, edit: Edit): CGImageRef? {
        val w = CGImageGetWidth(image).toDouble()
        val h = CGImageGetHeight(image).toDouble()
        val (l, t, r, b) = edit.crop
        val outW = ((r - l) * w).roundToInt().coerceAtLeast(1)
        val outH = ((b - t) * h).roundToInt().coerceAtLeast(1)
        val space = CGColorSpaceCreateWithName(kCGColorSpaceSRGB)
        val context = CGBitmapContextCreate(null, outW.toULong(), outH.toULong(), 8u, 0u, space, CGImageAlphaInfo.kCGImageAlphaNoneSkipLast.value)
        CGColorSpaceRelease(space)
        context ?: return null
        CGContextSetInterpolationQuality(context, kCGInterpolationHigh)
        // Down is positive from here on, as on Android.
        CGContextTranslateCTM(context, 0.0, outH.toDouble())
        CGContextScaleCTM(context, 1.0, -1.0)
        val scale = coverScale(w.toFloat(), h.toFloat(), edit.angle).toDouble()
        CGContextTranslateCTM(context, -l * w, -t * h)
        CGContextTranslateCTM(context, w / 2, h / 2)
        CGContextScaleCTM(context, scale, scale)
        CGContextRotateCTM(context, edit.angle * PI / 180)
        CGContextTranslateCTM(context, -w / 2, -h / 2)
        // Core Graphics draws an image from its bottom row up.
        CGContextTranslateCTM(context, 0.0, h)
        CGContextScaleCTM(context, 1.0, -1.0)
        CGContextDrawImage(context, CGRectMake(0.0, 0.0, w, h), image)
        return CGBitmapContextCreateImage(context).also { CGContextRelease(context) }
    }

    /** [image] at [to] in [type], with the source's metadata, upright and of its new size. */
    private fun write(image: CGImageRef, type: CFStringRef?, facts: CFDictionaryRef?, to: NSURL): Boolean {
        @Suppress("UNCHECKED_CAST")
        val url = CFBridgingRetain(to) as CFURLRef? ?: return false
        val destination = CGImageDestinationCreateWithURL(url, type, 1u, null)
        CFRelease(url)
        destination ?: return false
        val meta = if (facts != null) CFDictionaryCreateMutableCopy(null, 0, facts) else CFDictionaryCreateMutable(null, 0, kCFTypeDictionaryKeyCallBacks.ptr, kCFTypeDictionaryValueCallBacks.ptr)
        setNumber(meta, kCGImagePropertyOrientation, 1)
        val width = CGImageGetWidth(image).toInt()
        val height = CGImageGetHeight(image).toInt()
        inner(meta, facts, kCGImagePropertyTIFFDictionary) { setNumber(it, kCGImagePropertyTIFFOrientation, 1) }
        inner(meta, facts, kCGImagePropertyExifDictionary) {
            setNumber(it, kCGImagePropertyExifPixelXDimension, width)
            setNumber(it, kCGImagePropertyExifPixelYDimension, height)
        }
        memScoped {
            val quality = alloc<DoubleVar>().apply { value = QUALITY }
            val number = CFNumberCreate(null, kCFNumberDoubleType, quality.ptr)
            CFDictionarySetValue(meta, kCGImageDestinationLossyCompressionQuality, number)
            CFRelease(number)
        }
        CGImageDestinationAddImage(destination, image, meta)
        val done = CGImageDestinationFinalize(destination)
        meta?.let(::CFRelease)
        CFRelease(destination)
        return done
    }

    /** A copy of the dictionary [key] holds in [facts], changed by [change] and put in [meta]. */
    private fun inner(meta: CFMutableDictionaryRef?, facts: CFDictionaryRef?, key: CFStringRef?, change: (CFMutableDictionaryRef?) -> Unit) {
        val held = facts?.let { CFDictionaryGetValue(it, key) } ?: return
        @Suppress("UNCHECKED_CAST")
        val copy = CFDictionaryCreateMutableCopy(null, 0, held as CFDictionaryRef)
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

    private fun measure(facts: CFDictionaryRef?, key: CFStringRef?): Double? {
        val held: CPointer<*> = facts?.let { CFDictionaryGetValue(it, key) } ?: return null
        return CFBridgingRelease(CFRetain(held)).number()
    }

    private companion object {
        const val QUALITY = 0.95
        const val STRIP_HEIGHT = 128
    }
}

/** The last [count] bytes of the file at [url]. */
@OptIn(ExperimentalForeignApi::class)
private fun tail(url: NSURL, count: Long): NSData? {
    val whole = NSFileHandle.fileHandleForReadingFromURL(url, null) ?: return null
    try {
        val total = whole.seekToEndOfFile().toLong()
        if (total < count) return null
        whole.seekToFileOffset((total - count).toULong())
        return whole.readDataToEndOfFile()
    } finally {
        whole.closeFile()
    }
}

@OptIn(ExperimentalForeignApi::class)
private fun NSData.toBytes(): ByteArray {
    val out = ByteArray(length.toInt())
    if (out.isNotEmpty()) out.usePinned { memcpy(it.addressOf(0), this.bytes, length) }
    return out
}
