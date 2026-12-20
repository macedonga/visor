package com.macedonga.visor.link

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.util.Size
import com.macedonga.visor.core.link.Library
import com.macedonga.visor.core.link.LibraryFile
import com.macedonga.visor.core.link.LibraryItem
import com.macedonga.visor.core.link.LibraryPart
import com.macedonga.visor.core.media.Assembly
import com.macedonga.visor.core.media.CaptureType
import com.macedonga.visor.core.media.MediaImport
import com.macedonga.visor.gallery.GalleryItem
import com.macedonga.visor.gallery.GalleryModel
import com.macedonga.visor.gallery.PhoneLibrary
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.max
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

/** The phone's gallery for the desktop: the gallery screen's timeline, with the phone copies and the glasses' originals. */
@Singleton
class DesktopLibrary @Inject constructor(
    @ApplicationContext private val context: Context,
    private val library: PhoneLibrary,
    private val media: MediaImport,
) : Library {
    private class Entry(val item: GalleryItem, val described: LibraryItem)

    /** What [items] last answered, by key. [open] looks parts up here. */
    @Volatile
    private var built: Map<String, Entry> = emptyMap()

    override suspend fun items(): List<LibraryItem> {
        val merged = GalleryModel.merge(
            library.listed.value.orEmpty(),
            library.leaving.value,
            media.index.entries.value,
            media.index.dismissed.value,
            media.captures.value,
        ).items
        val next = LinkedHashMap<String, Entry>()
        for (item in merged) next[item.key] = Entry(item, describe(item))
        built = next
        return next.values.map { it.described }
    }

    override suspend fun fetch(captures: List<String>): List<String> {
        val kept = media.index.entries.value
        val listed = media.captures.value.associateBy { it.handle }
        // One import for all of them. Asked for one at a time, each would be a Wi-Fi session of its own, and the
        // Bluetooth link would stop and come back once per capture.
        media.import(captures.mapNotNull { listed[it] }.filter { it.isMedia && (it.isNew || it.handle !in kept) })
        return captures.filter { it !in listed && it !in kept }
    }

    // A key the last list does not hold may be newer than it: list once more before saying it is gone.
    private suspend fun entry(key: String): Entry? = built[key] ?: run { items(); built[key] }

    override suspend fun thumb(key: String, px: Int): ByteArray? = withContext(Dispatchers.IO) {
        runCatching {
            val item = entry(key)?.item ?: return@runCatching null
            val bitmap = item.phone?.let { context.contentResolver.loadThumbnail(it.uri, Size(px, px), null) }
                ?: item.capture?.preview?.let { media.previews.value[it.id] }?.let { decodePreview(it, px) }
                ?: return@runCatching null
            try {
                ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, it) }.toByteArray()
            } finally {
                bitmap.recycle()
            }
        }.getOrNull()
    }

    /** Not suspending: the door calls it on a background thread. */
    override fun open(key: String, part: String): LibraryFile? {
        val entry = runBlocking { entry(key) } ?: return null
        val wanted = entry.described.parts.firstOrNull { it.name == part } ?: return null
        val item = entry.item
        if (part == Library.MAIN) {
            val uri = item.phone?.uri ?: return null
            // The door sends exactly the stream's bytes, so the size is the descriptor's, not MediaStore's.
            val size = phoneLength(uri).takeIf { it >= 0 } ?: wanted.size
            return LibraryFile(wanted.file, entry.described.mime, size, item.takenAt) {
                context.contentResolver.openInputStream(uri) ?: throw FileNotFoundException(uri.toString())
            }
        }
        val handle = item.kept?.handle ?: return null
        val file = File(media.index.originals(handle), rawName(part)).takeIf { it.isFile } ?: return null
        return LibraryFile(wanted.file, partMime(part), file.length(), item.takenAt) { file.inputStream() }
    }

    @OptIn(FlowPreview::class)
    override val changes: Flow<Unit> = combine(
        library.listed, library.leaving, media.index.entries, media.index.dismissed, media.captures,
    ) { _, _, _, _, _ -> Unit }
        .drop(1)
        .sample(CHANGE_MS)

    private fun describe(item: GalleryItem): LibraryItem {
        val phone = item.phone
        val video = item.type == CaptureType.VIDEO
        val planned = "Visor_" + STAMP.format(Instant.ofEpochMilli(item.takenAt).atZone(ZoneId.systemDefault())) +
            (if (video) ".mp4" else ".jpg")
        val name = phone?.name?.takeIf { it.isNotEmpty() } ?: planned
        val base = name.substringBeforeLast('.')
        val originals = item.kept?.handle?.let { media.index.originals(it) }
        val saved = ORIGINALS.mapNotNull { part ->
            val file = originals?.let { File(it, rawName(part)) }?.takeIf { it.isFile } ?: return@mapNotNull null
            LibraryPart(part, base + savedExtension(part), file.length())
        }
        return LibraryItem(
            key = item.key,
            type = when (item.type) {
                CaptureType.VIDEO -> LibraryItem.VIDEO
                CaptureType.LIVE -> LibraryItem.LIVE
                else -> LibraryItem.PHOTO
            },
            time = item.takenAt,
            name = name,
            mime = mimeOf(name, video),
            size = phone?.size ?: 0,
            width = phone?.width ?: 0,
            height = phone?.height ?: 0,
            durationMs = phone?.durationMs ?: 0,
            capture = item.capture?.handle,
            onPhone = phone != null,
            favorite = item.favorite,
            parts = listOfNotNull(phone?.let { LibraryPart(Library.MAIN, name, it.size) }) + saved,
        )
    }

    /** The size the descriptor reports, or -1 when it does not know. */
    private fun phoneLength(uri: Uri): Long = runCatching {
        context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length }
    }.getOrNull() ?: -1

    private fun decodePreview(file: File, px: Int): Bitmap =
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
            val scale = px.toFloat() / max(info.size.width, info.size.height)
            if (scale < 1f) decoder.setTargetSize((info.size.width * scale).toInt(), (info.size.height * scale).toInt())
        }

    /** The file the importer keeps for [part] in files/captures/<handle>/. */
    private fun rawName(part: String): String = when (part) {
        Library.STILL -> Assembly.STILL
        Library.IMU -> Assembly.IMU
        Library.FRAMES -> Assembly.FRAMES
        else -> MOTION
    }

    /** The name a kept original is saved under, beside the photo's own base name. */
    private fun savedExtension(part: String): String = when (part) {
        Library.STILL -> ".heic"
        Library.IMU -> ".imu"
        Library.FRAMES -> ".frames"
        else -> ".motion.mp4"
    }

    private fun partMime(part: String): String = when (part) {
        Library.STILL -> "image/heic"
        Library.MOTION -> "video/mp4"
        else -> "application/octet-stream"
    }

    private fun mimeOf(name: String, video: Boolean): String = when (name.substringAfterLast('.', "").lowercase()) {
        "heic" -> "image/heic"
        "mp4" -> "video/mp4"
        "jpg", "jpeg" -> "image/jpeg"
        else -> if (video) "video/mp4" else "image/jpeg"
    }

    companion object {
        private const val CHANGE_MS = 300L
        private const val JPEG_QUALITY = 85
        private const val MOTION = "motion"
        private val ORIGINALS = listOf(Library.STILL, Library.IMU, Library.FRAMES, Library.MOTION)
        private val STAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss")
    }
}
