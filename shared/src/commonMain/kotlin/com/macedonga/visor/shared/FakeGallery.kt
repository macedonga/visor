package com.macedonga.visor.shared

import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.unit.IntSize
import com.macedonga.visor.core.media.CaptureType
import com.macedonga.visor.core.media.Edit
import com.macedonga.visor.core.media.Kept
import com.macedonga.visor.gallery.CameraFacts
import com.macedonga.visor.gallery.GalleryItem
import com.macedonga.visor.gallery.GalleryPictures
import com.macedonga.visor.gallery.PhoneItem
import com.macedonga.visor.gallery.PhotoDarkroom
import com.macedonga.visor.gallery.PlaceSource
import com.macedonga.visor.gallery.VideoSound
import com.macedonga.visor.res.Res
import com.macedonga.visor.ui.nowMillis
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.decodeToImageBitmap

/** One made-up capture: how long ago, and its photo in [DemoPhotos]. */
private class Shot(val minutesAgo: Long, val photo: String, val video: Boolean = false, val favorite: Boolean = false, val wide: Boolean = false)

/** The library of the phone made of nothing: photos and videos over four days and one a month before. */
internal class FakeLibrary : CaptureLibrary {
    private val shots = listOf(
        Shot(6, "lake-27667695"),
        Shot(9, "kayak-33451279", video = true),
        Shot(47, "alps-38246300", favorite = true),
        Shot(52, "trail-28593388"),
        Shot(DAY + 130, "sea-31062636", wide = true),
        Shot(DAY + 134, "coffee-34052564"),
        Shot(DAY + 310, "dogs-14932919", favorite = true),
        Shot(DAY + 312, "bike-287398", video = true),
        Shot(DAY + 500, "market-38949837"),
        Shot(3 * DAY + 60, "siena-19042748"),
        Shot(3 * DAY + 64, "pizza-33722680"),
        Shot(3 * DAY + 400, "alley-39395415"),
        Shot(41 * DAY + 20, "ski-3609082"),
        Shot(41 * DAY + 25, "forest-14259743"),
    )
    private val photos = DemoPhotos()

    override val items = MutableStateFlow<List<PhoneItem>?>(
        nowMillis().let { now ->
            shots.mapIndexed { i, s ->
                PhoneItem(
                    uri = "fake:$i", video = s.video, takenAt = now - s.minutesAgo * 60_000,
                    size = if (s.video) 18_400_000 else 2_300_000 + i * 41_000L,
                    width = if (s.video) 1080 else if (s.wide) 4032 else 3024, height = if (s.video) 1920 else if (s.wide) 3024 else 4032,
                    durationMs = if (s.video) 14_000 + i * 3_000L else 0, favorite = s.favorite,
                    name = "Visor_$i" + if (s.video) ".mp4" else ".jpg",
                )
            }
        },
    )

    // Each photo as Visor would keep it; the newest with a clip of its moment, as a live photo has.
    override val kept = MutableStateFlow(
        items.value.orEmpty().filter { !it.video }.associate { p ->
            p.uri to Kept(p.uri, p.uri, CaptureType.PHOTO, p.takenAt, clipBytes = if (p.uri == "fake:0") 1 else 0, keyFrameUs = 1_500_000)
        },
    )

    override val darkroom = object : PhotoDarkroom {
        override suspend fun frameTimes(kept: Kept) = if (kept.clipBytes > 0) List(FRAMES) { it * 3_000_000L / FRAMES } else emptyList()
        override suspend fun strip(kept: Kept): List<ImageBitmap> {
            if (kept.clipBytes <= 0) return emptyList()
            val frame = photos.small(photo(kept.uri) ?: return emptyList()).scaled(48, 64)
            return List(FRAMES) { frame }
        }
        override suspend fun source(kept: Kept, frameUs: Long?): ImageBitmap? = photo(kept.uri)?.let { photos.full(it) }
        override suspend fun roll(kept: Kept) = 2.4f
        override suspend fun apply(kept: Kept, edit: Edit): Kept = kept.copy(edit = edit).also { next -> this@FakeLibrary.kept.update { it + (next.handle to next) } }
    }

    override fun reload() = Unit
    override fun remove(uris: Collection<String>) = items.update { all -> all?.filter { it.uri !in uris } }
    override fun setFavorite(uris: Collection<String>, on: Boolean) =
        items.update { all -> all?.map { if (it.uri in uris) it.copy(favorite = on) else it } }

    override val pictures = object : GalleryPictures {
        override fun cachedThumb(item: GalleryItem) = photo(item)?.let { photos.cachedSmall(it) }
        override suspend fun thumb(item: GalleryItem, preview: String?) = photo(item)?.let { photos.small(it) }
        override fun cachedPicture(item: GalleryItem, maxSide: Int) = photo(item)?.let { photos.cachedFull(it) }
        override suspend fun picture(item: GalleryItem, maxSide: Int) = photo(item)?.let { photos.full(it) }
    }

    override val places = object : PlaceSource {
        override fun cached(lat: Double, lon: Double): String? = null
        override suspend fun of(lat: Double, lon: Double): String? = null
    }

    private fun photo(item: GalleryItem) = item.phone?.let { photo(it.uri) }
    private fun photo(uri: String) = shots.getOrNull(uri.substringAfter(':').toIntOrNull() ?: -1)?.photo

    override suspend fun camera(item: PhoneItem) = CameraFacts(exposureS = 1.0 / 120, iso = "100", fNumber = 2.2, focalMm = 4.7, model = null)
    override fun share(uris: List<String>) = Unit
    override val sound = object : VideoSound {
        override suspend fun has(item: GalleryItem) = true
        override suspend fun share(item: GalleryItem) = true
    }
    override fun openMap(lat: Double, lon: Double) = Unit

    private companion object {
        const val DAY = 24 * 60L
        const val FRAMES = 24
    }
}

/**
 * The demo's photos, in the app's resources as files/demo/<name>.jpg. Each is a photo from Pexels, free to use
 * (pexels.com/license), named for what it shows and its number there. Small copies are kept; at full size, the last few.
 * Main thread only, but for the reading.
 */
internal class DemoPhotos {
    private val small = HashMap<String, ImageBitmap>()
    private val full = LinkedHashMap<String, ImageBitmap>()

    fun cachedSmall(name: String): ImageBitmap? = small[name]
    fun cachedFull(name: String): ImageBitmap? = full[name]

    suspend fun small(name: String): ImageBitmap = small[name] ?: read(name, SMALL).also { small[name] = it }

    suspend fun full(name: String): ImageBitmap = full[name] ?: read(name, null).also {
        full[name] = it
        if (full.size > FULL_KEPT) full.remove(full.keys.first())
    }

    private suspend fun read(name: String, longSide: Int?): ImageBitmap = withContext(Dispatchers.Default) {
        val image = Res.readBytes("files/demo/$name.jpg").decodeToImageBitmap()
        if (longSide == null || maxOf(image.width, image.height) <= longSide) image
        else if (image.width >= image.height) image.scaled(longSide, longSide * image.height / image.width)
        else image.scaled(longSide * image.width / image.height, longSide)
    }

    private companion object {
        const val SMALL = 480
        const val FULL_KEPT = 3
    }
}

/** [this] drawn again at [width] by [height]. */
internal fun ImageBitmap.scaled(width: Int, height: Int): ImageBitmap {
    val out = ImageBitmap(width, height)
    Canvas(out).drawImageRect(this, dstSize = IntSize(width, height), paint = Paint().apply { filterQuality = FilterQuality.Medium })
    return out
}
