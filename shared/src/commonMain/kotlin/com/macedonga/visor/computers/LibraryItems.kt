package com.macedonga.visor.computers

import com.macedonga.visor.core.link.Library
import com.macedonga.visor.core.link.LibraryItem
import com.macedonga.visor.core.link.LibraryPart
import com.macedonga.visor.core.media.CaptureType
import com.macedonga.visor.gallery.GalleryItem

/**
 * [item] as a computer lists it: the phone's copy and the originals the glasses sent, kept beside it. [stamp] is when
 * it was taken as the phone names a capture, yyyyMMdd_HHmmss; [original] is the size of a capture's kept part, or null.
 */
fun libraryItem(item: GalleryItem, stamp: String, original: (handle: String, part: String) -> Long?): LibraryItem {
    val phone = item.phone
    val video = item.type == CaptureType.VIDEO
    val planned = "Visor_" + stamp + (if (video) ".mp4" else ".jpg")
    val name = phone?.name?.takeIf { it.isNotEmpty() } ?: planned
    val base = name.substringBeforeLast('.')
    val handle = item.kept?.handle
    val saved = ORIGINALS.mapNotNull { part ->
        val size = handle?.let { original(it, part) } ?: return@mapNotNull null
        LibraryPart(part, base + savedExtension(part), size)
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

/** What a kept original of [part] is sent as. */
fun partMime(part: String): String = when (part) {
    Library.STILL -> "image/heic"
    Library.MOTION -> "video/mp4"
    else -> "application/octet-stream"
}

/** The originals a capture may have kept, in the order they are listed. */
private val ORIGINALS = listOf(Library.STILL, Library.IMU, Library.FRAMES, Library.MOTION)

/** The name a kept original is saved under, beside the photo's own base name. */
private fun savedExtension(part: String): String = when (part) {
    Library.STILL -> ".heic"
    Library.IMU -> ".imu"
    Library.FRAMES -> ".frames"
    else -> ".motion.mp4"
}

private fun mimeOf(name: String, video: Boolean): String = when (name.substringAfterLast('.', "").lowercase()) {
    "heic" -> "image/heic"
    "mp4" -> "video/mp4"
    "jpg", "jpeg" -> "image/jpeg"
    else -> if (video) "video/mp4" else "image/jpeg"
}
