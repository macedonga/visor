@file:OptIn(ExperimentalForeignApi::class)

package com.macedonga.visor.shared

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asSkiaBitmap
import com.macedonga.visor.computers.libraryItem
import com.macedonga.visor.computers.partMime
import com.macedonga.visor.core.link.FileBytes
import com.macedonga.visor.core.link.Library
import com.macedonga.visor.core.link.LibraryFile
import com.macedonga.visor.core.link.LibraryItem
import com.macedonga.visor.core.media.CaptureLibrary as ImportLibrary
import com.macedonga.visor.core.media.DiskFile
import com.macedonga.visor.core.media.ImportEngine
import com.macedonga.visor.gallery.GalleryItem
import com.macedonga.visor.gallery.GalleryModel
import kotlin.concurrent.Volatile
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import platform.Foundation.NSDate
import platform.Foundation.NSDateFormatter
import platform.Foundation.NSFileManager
import platform.Foundation.NSFileSize
import platform.Foundation.NSLocale
import platform.Foundation.NSURL
import platform.Foundation.dateWithTimeIntervalSince1970

/** The iPhone's gallery for a computer: the gallery's timeline, with the copies in Documents/Visor and the glasses' originals. */
internal class ComputerLibrary(private val gallery: IosLibrary, private val imports: ImportLibrary, private val media: ImportEngine) : Library {
    private class Entry(val item: GalleryItem, val described: LibraryItem)

    /** What [items] last answered, by key. [open] looks parts up here. */
    @Volatile
    private var built: Map<String, Entry> = emptyMap()

    private val stamp = NSDateFormatter().apply {
        locale = NSLocale("en_US_POSIX")
        dateFormat = "yyyyMMdd_HHmmss"
    }

    override suspend fun items(): List<LibraryItem> {
        val merged = GalleryModel.merge(
            gallery.items.value.orEmpty(), emptySet(), gallery.kept.value, imports.dismissed.value, media.captures.value,
        ).items
        val next = LinkedHashMap<String, Entry>()
        for (item in merged) next[item.key] = Entry(item, describe(item))
        built = next
        return next.values.map { it.described }
    }

    override suspend fun fetch(captures: List<String>): List<String> {
        val kept = gallery.kept.value
        val listed = media.captures.value.associateBy { it.handle }
        // One import for all of them, as on Android: each on its own would be a Wi-Fi session of its own.
        media.import(captures.mapNotNull { listed[it] }.filter { it.isMedia && (it.isNew || it.handle !in kept) })
        return captures.filter { it !in listed && it !in kept }
    }

    // A key the last list does not hold may be newer than it: list once more before saying it is gone.
    private suspend fun entry(key: String): Entry? = built[key] ?: run { items(); built[key] }

    override suspend fun thumb(key: String, px: Int): ByteArray? = withContext(Dispatchers.IO) {
        runCatching {
            val item = entry(key)?.item ?: return@runCatching null
            val phone = item.phone
            val picture = when {
                phone != null -> if (phone.video) poster(captureUrl(phone.uri), px) else photo(captureUrl(phone.uri), px)
                else -> item.capture?.preview?.let { media.previews.value[it.id] }?.let { photo(NSURL.fileURLWithPath(it.getPath()), px) }
            } ?: return@runCatching null
            jpeg(picture)
        }.getOrNull()
    }

    /** Not suspending: the door calls it on a background thread. */
    override fun open(key: String, part: String): LibraryFile? {
        val entry = runBlocking { entry(key) } ?: return null
        val wanted = entry.described.parts.firstOrNull { it.name == part } ?: return null
        val item = entry.item
        if (part == Library.MAIN) {
            val path = item.phone?.uri?.let { captureUrl(it).path } ?: return null
            // The door sends exactly the file's bytes, so the size is the file's own.
            val size = sizeOf(path) ?: wanted.size
            return LibraryFile(wanted.file, entry.described.mime, size, item.takenAt) { FileBytes(path) }
        }
        val handle = item.kept?.handle ?: return null
        val file = original(handle, part) ?: return null
        val size = sizeOf(file.getPath()) ?: return null
        return LibraryFile(wanted.file, partMime(part), size, item.takenAt) { FileBytes(file.getPath()) }
    }

    @OptIn(FlowPreview::class)
    override val changes: Flow<Unit> = combine(gallery.items, gallery.kept, imports.dismissed, media.captures) { _, _, _, _ -> }
        .drop(1)
        .sample(CHANGE_MS)

    private fun describe(item: GalleryItem): LibraryItem =
        libraryItem(item, stamp.stringFromDate(NSDate.dateWithTimeIntervalSince1970(item.takenAt / 1000.0))) { handle, part ->
            original(handle, part)?.let { sizeOf(it.getPath()) }
        }

    /** The file the import keeps for [part] in the capture's folder, as it came from the glasses. */
    private fun original(handle: String, part: String): DiskFile? {
        val name = when (part) {
            Library.STILL -> ImportLibrary.PHOTO
            Library.IMU -> ImportLibrary.IMU
            Library.FRAMES -> ImportLibrary.FRAMES
            else -> ImportLibrary.CLIP
        }
        return DiskFile(imports.folder(handle), name).takeIf { it.exists() }
    }

    private fun sizeOf(path: String): Long? = NSFileManager.defaultManager.attributesOfItemAtPath(path, null)?.get(NSFileSize).number()?.toLong()

    private fun jpeg(picture: ImageBitmap): ByteArray? =
        Image.makeFromBitmap(picture.asSkiaBitmap()).encodeToData(EncodedImageFormat.JPEG, JPEG_QUALITY)?.bytes

    private companion object {
        const val CHANGE_MS = 300L
        const val JPEG_QUALITY = 85
    }
}
