package com.macedonga.visor.shared

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import com.macedonga.visor.core.media.CaptureFolder
import com.macedonga.visor.core.media.CaptureLibrary as ImportLibrary
import com.macedonga.visor.core.media.CaptureType
import com.macedonga.visor.core.media.DiskFile
import com.macedonga.visor.core.media.Edit
import com.macedonga.visor.core.media.Kept
import com.macedonga.visor.gallery.CameraFacts
import com.macedonga.visor.gallery.GalleryItem
import com.macedonga.visor.gallery.GalleryPictures
import com.macedonga.visor.gallery.PhoneItem
import com.macedonga.visor.gallery.PlaceSource
import com.macedonga.visor.gallery.SensorReading
import com.macedonga.visor.gallery.VideoSound
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.useContents
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import platform.AVFoundation.AVAssetImageGenerator
import platform.AVFoundation.AVAssetExportPresetAppleM4A
import platform.AVFoundation.AVAssetExportSession
import platform.AVFoundation.AVAssetExportSessionStatusCompleted
import platform.AVFoundation.AVAssetTrack
import platform.AVFoundation.AVFileTypeAppleM4A
import platform.AVFoundation.AVMediaTypeAudio
import platform.AVFoundation.AVMediaTypeVideo
import platform.AVFoundation.AVURLAsset
import platform.AVFoundation.duration
import platform.AVFoundation.naturalSize
import platform.AVFoundation.preferredTransform
import platform.AVFoundation.tracksWithMediaType
import platform.CoreFoundation.CFDictionaryAddValue
import platform.CoreFoundation.CFDictionaryCreateMutable
import platform.CoreFoundation.CFNumberCreate
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFRetain
import platform.CoreFoundation.CFStringRef
import platform.CoreFoundation.CFURLRef
import platform.CoreFoundation.kCFBooleanTrue
import platform.CoreFoundation.kCFNumberIntType
import platform.CoreFoundation.kCFTypeDictionaryKeyCallBacks
import platform.CoreFoundation.kCFTypeDictionaryValueCallBacks
import platform.CoreGraphics.CGBitmapContextCreate
import platform.CoreGraphics.CGColorSpaceCreateWithName
import platform.CoreGraphics.CGColorSpaceRelease
import platform.CoreGraphics.CGContextDrawImage
import platform.CoreGraphics.CGContextRelease
import platform.CoreGraphics.CGImageAlphaInfo
import platform.CoreGraphics.CGImageGetHeight
import platform.CoreGraphics.CGImageGetWidth
import platform.CoreGraphics.CGImageRef
import platform.CoreGraphics.CGImageRelease
import platform.CoreGraphics.CGRectMake
import platform.CoreGraphics.CGSizeMake
import platform.CoreGraphics.kCGColorSpaceSRGB
import platform.CoreLocation.CLGeocoder
import platform.CoreLocation.CLLocation
import platform.CoreLocation.CLPlacemark
import platform.CoreMedia.CMTimeGetSeconds
import platform.CoreMedia.CMTimeMake
import platform.Foundation.CFBridgingRelease
import platform.Foundation.CFBridgingRetain
import platform.Foundation.NSDate
import platform.Foundation.NSDateFormatter
import platform.Foundation.NSFileCreationDate
import platform.Foundation.NSFileManager
import platform.Foundation.NSFileModificationDate
import platform.Foundation.NSFileSize
import platform.Foundation.NSLocale
import platform.Foundation.NSNumber
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURL
import platform.Foundation.NSUserDefaults
import platform.Foundation.dateWithTimeIntervalSince1970
import platform.Foundation.timeIntervalSince1970
import platform.ImageIO.CGImageSourceCopyPropertiesAtIndex
import platform.ImageIO.CGImageSourceCreateThumbnailAtIndex
import platform.ImageIO.CGImageSourceCreateWithURL
import platform.ImageIO.CGImageSourceRef
import platform.ImageIO.kCGImagePropertyExifDictionary
import platform.ImageIO.kCGImagePropertyExifExposureTime
import platform.ImageIO.kCGImagePropertyExifFNumber
import platform.ImageIO.kCGImagePropertyExifFocalLength
import platform.ImageIO.kCGImagePropertyExifISOSpeedRatings
import platform.ImageIO.kCGImagePropertyOrientation
import platform.ImageIO.kCGImagePropertyPixelHeight
import platform.ImageIO.kCGImagePropertyPixelWidth
import platform.ImageIO.kCGImagePropertyTIFFDictionary
import platform.ImageIO.kCGImagePropertyTIFFMake
import platform.ImageIO.kCGImagePropertyTIFFModel
import platform.ImageIO.kCGImageSourceCreateThumbnailFromImageAlways
import platform.ImageIO.kCGImageSourceCreateThumbnailWithTransform
import platform.ImageIO.kCGImageSourceThumbnailMaxPixelSize
import platform.UIKit.UIActivityViewController
import platform.UIKit.UIApplication
import platform.UIKit.popoverPresentationController

/** Where a capture named [name] is: in the gallery, where the import puts its copy. */
internal fun captureUrl(name: String): NSURL = captureFolder().URLByAppendingPathComponent(name)!!

private fun captureFolder(): NSURL = NSURL.fileURLWithPath(ImportLibrary.gallery().getPath(), isDirectory = true)

/**
 * Visor's captures on an iPhone: the files of one folder, read with ImageIO and AVFoundation, and what the import
 * recorded of each, as Android's gallery index keeps it. [originals] is where the import keeps a capture's own files.
 */
@OptIn(ExperimentalForeignApi::class)
internal class IosLibrary(private val scope: CoroutineScope, private val originals: (handle: String) -> DiskFile) : CaptureLibrary, CaptureFolder {
    private val files = NSFileManager.defaultManager
    private val defaults = NSUserDefaults.standardUserDefaults
    private val records = GalleryRecords()

    /** How big each file's picture is and how long it runs, by name and size: read once. */
    private val shapes = HashMap<String, Shape>()
    private val listing = Mutex()

    private val _items = MutableStateFlow<List<PhoneItem>?>(null)
    override val items: StateFlow<List<PhoneItem>?> = _items.asStateFlow()

    // Each photo is its own record, by its name, with the edit it carries.
    private val _kept = MutableStateFlow(emptyMap<String, Kept>())
    override val kept: StateFlow<Map<String, Kept>> = _kept.asStateFlow()
    override val darkroom = IosDarkroom(::keepEdit, originals)

    init {
        files.createDirectoryAtURL(captureFolder(), withIntermediateDirectories = true, attributes = null, error = null)
        reload()
    }

    override fun reload() {
        scope.launch(Dispatchers.Default) {
            listing.withLock {
                val listed = list()
                val edits = edits()
                val recorded = records.all().values.associateBy { it.uri }
                // A file the import recorded is its capture's; any other photo is its own record, by its name.
                _kept.value = listed.mapNotNull { p ->
                    val record = recorded[p.uri]
                    when {
                        record != null -> record.handle to record.copy(edit = edits[p.uri] ?: Edit())
                        p.video -> null
                        else -> p.uri to Kept(p.uri, p.uri, CaptureType.PHOTO, p.takenAt, edit = edits[p.uri] ?: Edit())
                    }
                }.toMap()
                _items.value = listed
            }
        }
    }

    private fun list(): List<PhoneItem> {
        val favorites = favorites()
        return files.contentsOfDirectoryAtPath(captureFolder().path ?: return emptyList(), null).orEmpty().mapNotNull { entry ->
            val name = entry as? String ?: return@mapNotNull null
            val extension = name.substringAfterLast('.', "").lowercase()
            val video = extension in CaptureFolder.VIDEOS
            if (!video && extension !in CaptureFolder.PHOTOS) return@mapNotNull null
            val url = captureUrl(name)
            val facts = files.attributesOfItemAtPath(url.path ?: return@mapNotNull null, null) ?: return@mapNotNull null
            val size = facts[NSFileSize].number()?.toLong() ?: 0L
            // A copy keeps the day its file was last written, not the day it was copied.
            val made = facts[NSFileModificationDate] as? NSDate ?: facts[NSFileCreationDate] as? NSDate
            val shape = shapes.getOrPut("$name:$size") { if (video) videoShape(url) else photoShape(url) }
            PhoneItem(
                uri = name, video = video, takenAt = ((made?.timeIntervalSince1970 ?: 0.0) * 1000).toLong(), size = size,
                width = shape.width, height = shape.height, durationMs = shape.durationMs, favorite = name in favorites, name = name,
            )
        }.sortedByDescending { it.takenAt }
    }

    override fun add(path: String, takenAt: Long): String? {
        val extension = path.substringAfterLast('.', "").lowercase()
        val stamp = NSDateFormatter().apply {
            locale = NSLocale("en_US_POSIX")
            dateFormat = CaptureFolder.STAMP
        }
        val date = NSDate.dateWithTimeIntervalSince1970(takenAt / 1000.0)
        val base = CaptureFolder.PREFIX + stamp.stringFromDate(date)
        // Two captures of one second: the later one says so, as the Android albums do.
        var name = "$base.$extension"
        var copy = 1
        while (files.fileExistsAtPath(captureUrl(name).path!!)) name = "$base (${copy++}).$extension"
        val to = captureUrl(name).path!!
        if (!files.moveItemAtPath(path, toPath = to, error = null)) return null
        files.setAttributes(mapOf<Any?, Any?>(NSFileCreationDate to date, NSFileModificationDate to date), ofItemAtPath = to, error = null)
        reload()
        return name
    }

    override fun record(kept: Kept) {
        records.put(kept)
        reload()
    }

    override fun remove(uris: Collection<String>) {
        records.drop(uris.toSet())
        for (name in uris) {
            files.removeItemAtURL(captureUrl(name), null)
            files.removeItemAtURL(uneditedUrl(name), null)
        }
        setFavorites(favorites() - uris.toSet())
        setEdits(edits() - uris.toSet())
        _items.update { all -> all?.filter { it.uri !in uris } }
        reload()
    }

    override fun setFavorite(uris: Collection<String>, on: Boolean) {
        setFavorites(if (on) favorites() + uris else favorites() - uris.toSet())
        _items.update { all -> all?.map { if (it.uri in uris) it.copy(favorite = on) else it } }
    }

    private fun favorites(): Set<String> = defaults.stringArrayForKey(FAVORITES).orEmpty().mapNotNull { it as? String }.toSet()

    private fun setFavorites(names: Set<String>) = defaults.setObject(names.toList(), FAVORITES)

    /** Each changed photo's edit, by name, written as "frame;angle;left,top,right,bottom". */
    private fun edits(): Map<String, Edit> = defaults.dictionaryForKey(EDITS).orEmpty().entries.mapNotNull { (name, written) ->
        val parts = (written as? String)?.split(';')?.takeIf { it.size == 3 } ?: return@mapNotNull null
        val crop = parts[2].split(',').mapNotNull { it.toFloatOrNull() }.takeIf { it.size == 4 } ?: return@mapNotNull null
        (name as? String ?: return@mapNotNull null) to Edit(parts[0].toLongOrNull(), parts[1].toFloatOrNull() ?: 0f, crop)
    }.toMap()

    private fun setEdits(edits: Map<String, Edit>) =
        defaults.setObject(edits.mapValues { (_, e) -> "${e.frameUs ?: ""};${e.angle};${e.crop.joinToString(",")}" }, EDITS)

    private fun keepEdit(name: String, edit: Edit?) {
        setEdits(if (edit != null) edits() + (name to edit) else edits() - name)
        reload()
    }

    // Decoded pictures, least lately used out first. Touched on the main thread only.
    private val cache = LinkedHashMap<String, ImageBitmap>()
    private var cached = 0

    private fun kept(key: String): ImageBitmap? = cache.remove(key)?.also { cache[key] = it }

    private suspend fun load(key: String, decode: () -> ImageBitmap?): ImageBitmap? {
        kept(key)?.let { return it }
        val image = withContext(Dispatchers.Default) { runCatching { decode() }.getOrNull() } ?: return null
        cache.put(key, image)?.let { cached -= it.width * it.height * 4 }
        cached += image.width * image.height * 4
        val oldest = cache.entries.iterator()
        while (cached > CACHE_BYTES && oldest.hasNext()) {
            val out = oldest.next().value
            if (out === image) break
            cached -= out.width * out.height * 4
            oldest.remove()
        }
        return image
    }

    override val pictures = object : GalleryPictures {
        override fun cachedThumb(item: GalleryItem) = kept(thumbKey(item))

        override suspend fun thumb(item: GalleryItem, preview: String?): ImageBitmap? = load(thumbKey(item)) {
            val phone = item.phone
            when {
                // At least THUMB_PX on the short side, whatever the shape.
                phone != null -> {
                    val long = max(phone.width, phone.height).coerceAtLeast(1)
                    val short = min(phone.width, phone.height).coerceAtLeast(1)
                    picture(phone, THUMB_PX * min(long, short * 4) / short)
                }
                preview != null -> photo(NSURL.fileURLWithPath(preview), THUMB_PX * 2)
                else -> null
            }
        }

        override fun cachedPicture(item: GalleryItem, maxSide: Int) = kept(pictureKey(item, maxSide))

        override suspend fun picture(item: GalleryItem, maxSide: Int): ImageBitmap? {
            val phone = item.phone ?: return null
            return load(pictureKey(item, maxSide)) { picture(phone, maxSide) }
        }
    }

    // A phone copy's keys carry its size, so a file that changed is decoded again.
    private fun thumbKey(item: GalleryItem) = "t:" + (item.phone?.let { "${it.uri}:${it.size}" } ?: item.key)

    private fun pictureKey(item: GalleryItem, maxSide: Int) = "p:${item.phone?.uri}:${item.phone?.size}:$maxSide"

    private fun picture(item: PhoneItem, maxSide: Int): ImageBitmap? =
        if (item.video) poster(captureUrl(item.uri), maxSide) else photo(captureUrl(item.uri), maxSide)

    override val places = object : PlaceSource {
        private val names = HashMap<Long, String>()

        private fun key(lat: Double, lon: Double) = ((lat * 1000).toLong() shl 32) xor (lon * 1000).toLong()

        override fun cached(lat: Double, lon: Double): String? = names[key(lat, lon)]

        /** The town, or the nearest named thing to it. */
        override suspend fun of(lat: Double, lon: Double): String? {
            cached(lat, lon)?.let { return it }
            val mark = withTimeoutOrNull(NAME_TIMEOUT_MS) {
                suspendCancellableCoroutine { done ->
                    val geocoder = CLGeocoder()
                    geocoder.reverseGeocodeLocation(CLLocation(latitude = lat, longitude = lon)) { marks, _ ->
                        if (done.isActive) done.resume(marks?.firstOrNull() as? CLPlacemark)
                    }
                    done.invokeOnCancellation { geocoder.cancelGeocode() }
                }
            }
            val name = mark?.run { locality ?: subAdministrativeArea ?: administrativeArea ?: name } ?: return null
            names[key(lat, lon)] = name
            return name
        }
    }

    /** From the photo's own Exif. */
    override suspend fun camera(item: PhoneItem): CameraFacts? {
        if (item.video) return null
        return withContext(Dispatchers.Default) {
            val facts = properties(captureUrl(item.uri)) ?: return@withContext null
            val exif = facts[words(kCGImagePropertyExifDictionary)] as? Map<*, *>
            val tiff = facts[words(kCGImagePropertyTIFFDictionary)] as? Map<*, *>
            CameraFacts(
                exposureS = exif?.get(words(kCGImagePropertyExifExposureTime)).number()?.takeIf { it > 0 },
                iso = (exif?.get(words(kCGImagePropertyExifISOSpeedRatings)) as? List<*>)?.firstOrNull().number()?.toLong()?.toString(),
                fNumber = exif?.get(words(kCGImagePropertyExifFNumber)).number()?.takeIf { it > 0 },
                focalMm = exif?.get(words(kCGImagePropertyExifFocalLength)).number()?.takeIf { it > 0 },
                model = listOfNotNull(tiff?.get(words(kCGImagePropertyTIFFMake)) as? String, tiff?.get(words(kCGImagePropertyTIFFModel)) as? String)
                    .joinToString(" ").ifBlank { null },
            )
        }
    }

    // From the import's own files: the glasses need not be near for the details.
    override suspend fun sensors(item: GalleryItem): SensorReading? =
        (item.kept?.handle ?: item.capture?.handle)?.let(originals)?.let { dir ->
            withContext(Dispatchers.Default) { runCatching { sensorReading(dir, item.kept?.shutterNs ?: 0) }.getOrNull() }
        }

    override fun share(uris: List<String>) {
        if (uris.isEmpty()) return
        val top = topController() ?: return
        val sheet = UIActivityViewController(activityItems = uris.map(::captureUrl), applicationActivities = null)
        // An iPad shows it as a popover, which must say where it comes from.
        sheet.popoverPresentationController?.sourceView = top.view
        top.presentViewController(sheet, animated = true, completion = null)
    }

    override val sound = object : VideoSound {
        override suspend fun has(item: GalleryItem): Boolean {
            val phone = item.phone ?: return false
            return withContext(Dispatchers.Default) { asset(phone).tracksWithMediaType(AVMediaTypeAudio).isNotEmpty() }
        }

        override suspend fun share(item: GalleryItem): Boolean {
            val phone = item.phone ?: return false
            val out = NSURL.fileURLWithPath(NSTemporaryDirectory() + phone.name.substringBeforeLast('.') + ".m4a")
            files.removeItemAtURL(out, null)
            val export = AVAssetExportSession.exportSessionWithAsset(asset(phone), AVAssetExportPresetAppleM4A) ?: return false
            export.outputURL = out
            export.outputFileType = AVFileTypeAppleM4A
            suspendCancellableCoroutine { done ->
                export.exportAsynchronouslyWithCompletionHandler { if (done.isActive) done.resume(Unit) }
                done.invokeOnCancellation { export.cancelExport() }
            }
            if (export.status != AVAssetExportSessionStatusCompleted) return false
            shareSheet(out)
            return true
        }

        private fun asset(phone: PhoneItem) = AVURLAsset.URLAssetWithURL(captureUrl(phone.uri), options = null)
    }

    override fun openMap(lat: Double, lon: Double) {
        val url = NSURL.URLWithString("https://maps.apple.com/?ll=$lat,$lon&q=$lat,$lon") ?: return
        UIApplication.sharedApplication.openURL(url, options = emptyMap<Any?, Any>(), completionHandler = null)
    }

    private companion object {
        const val FAVORITES = "gallery.favorites"
        const val EDITS = "gallery.edits"
        const val THUMB_PX = 320
        const val CACHE_BYTES = 96 * 1024 * 1024
        const val NAME_TIMEOUT_MS = 20_000L
    }
}

/** A picture's pixels as it is shown, upright, and a video's length. */
private class Shape(val width: Int = 0, val height: Int = 0, val durationMs: Long = 0)

internal fun Any?.number(): Double? = when (this) {
    is Number -> toDouble()
    is NSNumber -> doubleValue
    else -> null
}

@OptIn(ExperimentalForeignApi::class)
private fun words(key: CFStringRef?): String = CFBridgingRelease(CFRetain(key)) as String

@OptIn(ExperimentalForeignApi::class)
internal fun source(url: NSURL): CGImageSourceRef? {
    @Suppress("UNCHECKED_CAST")
    val file = CFBridgingRetain(url) as CFURLRef? ?: return null
    return CGImageSourceCreateWithURL(file, null).also { CFRelease(file) }
}

@OptIn(ExperimentalForeignApi::class)
private fun properties(url: NSURL): Map<*, *>? {
    val source = source(url) ?: return null
    return (CFBridgingRelease(CGImageSourceCopyPropertiesAtIndex(source, 0u, null)) as? Map<*, *>).also { CFRelease(source) }
}

@OptIn(ExperimentalForeignApi::class)
private fun photoShape(url: NSURL): Shape {
    val facts = properties(url) ?: return Shape()
    val width = facts[words(kCGImagePropertyPixelWidth)].number()?.toInt() ?: 0
    val height = facts[words(kCGImagePropertyPixelHeight)].number()?.toInt() ?: 0
    // Orientations 5 to 8 lie on their side.
    val sideways = (facts[words(kCGImagePropertyOrientation)].number()?.toInt() ?: 1) >= 5
    return if (sideways) Shape(height, width) else Shape(width, height)
}

@OptIn(ExperimentalForeignApi::class)
private fun videoShape(url: NSURL): Shape {
    val asset = AVURLAsset.URLAssetWithURL(url, options = null)
    val track = asset.tracksWithMediaType(AVMediaTypeVideo).firstOrNull() as? AVAssetTrack
    val (width, height) = track?.naturalSize?.useContents { width.toInt() to height.toInt() } ?: (0 to 0)
    val sideways = track?.preferredTransform?.useContents { abs(b) > abs(a) } ?: false
    val seconds = CMTimeGetSeconds(asset.duration).takeIf { it.isFinite() } ?: 0.0
    return if (sideways) Shape(height, width, (seconds * 1000).toLong()) else Shape(width, height, (seconds * 1000).toLong())
}

/** The photo at [url] within [maxSide] pixels on its long side, upright: HEIC, JPEG and what else ImageIO reads. */
@OptIn(ExperimentalForeignApi::class)
internal fun photo(url: NSURL, maxSide: Int): ImageBitmap? = memScoped {
    val source = source(url) ?: return null
    val side = alloc<IntVar>().apply { value = maxSide }
    val number = CFNumberCreate(null, kCFNumberIntType, side.ptr)
    val options = CFDictionaryCreateMutable(null, 3, kCFTypeDictionaryKeyCallBacks.ptr, kCFTypeDictionaryValueCallBacks.ptr)
    CFDictionaryAddValue(options, kCGImageSourceCreateThumbnailFromImageAlways, kCFBooleanTrue)
    CFDictionaryAddValue(options, kCGImageSourceCreateThumbnailWithTransform, kCFBooleanTrue)
    CFDictionaryAddValue(options, kCGImageSourceThumbnailMaxPixelSize, number)
    val image = CGImageSourceCreateThumbnailAtIndex(source, 0u, options)
    CFRelease(options)
    CFRelease(number)
    CFRelease(source)
    image?.let { pixels(it).also { _ -> CGImageRelease(image) } }
}

/** A video's first frame within [maxSide], upright. */
@OptIn(ExperimentalForeignApi::class)
internal fun poster(url: NSURL, maxSide: Int): ImageBitmap? {
    val generator = AVAssetImageGenerator(asset = AVURLAsset.URLAssetWithURL(url, options = null))
    generator.appliesPreferredTrackTransform = true
    generator.maximumSize = CGSizeMake(maxSide.toDouble(), maxSide.toDouble())
    val image = generator.copyCGImageAtTime(CMTimeMake(0, 1), actualTime = null, error = null) ?: return null
    return pixels(image).also { CGImageRelease(image) }
}

/** [image] drawn into sRGB bytes, as Skia takes them. */
@OptIn(ExperimentalForeignApi::class)
internal fun pixels(image: CGImageRef): ImageBitmap? {
    val width = CGImageGetWidth(image).toInt()
    val height = CGImageGetHeight(image).toInt()
    if (width == 0 || height == 0) return null
    val bytes = ByteArray(width * height * 4)
    val space = CGColorSpaceCreateWithName(kCGColorSpaceSRGB)
    bytes.usePinned { pinned ->
        val context = CGBitmapContextCreate(
            pinned.addressOf(0), width.toULong(), height.toULong(), 8u, (width * 4).toULong(), space,
            CGImageAlphaInfo.kCGImageAlphaPremultipliedLast.value,
        )
        CGContextDrawImage(context, CGRectMake(0.0, 0.0, width.toDouble(), height.toDouble()), image)
        CGContextRelease(context)
    }
    CGColorSpaceRelease(space)
    return Image.makeRaster(ImageInfo(width, height, ColorType.RGBA_8888, ColorAlphaType.PREMUL), bytes, width * 4).toComposeImageBitmap()
}
