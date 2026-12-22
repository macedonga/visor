package com.macedonga.visor.shared

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.LinearGradientShader
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.RadialGradientShader
import androidx.compose.ui.graphics.lerp
import com.macedonga.visor.core.media.CaptureType
import com.macedonga.visor.core.media.Edit
import com.macedonga.visor.core.media.Kept
import com.macedonga.visor.gallery.CameraFacts
import com.macedonga.visor.gallery.GalleryItem
import com.macedonga.visor.gallery.GalleryPictures
import com.macedonga.visor.gallery.PhoneItem
import com.macedonga.visor.gallery.PhotoDarkroom
import com.macedonga.visor.gallery.PlaceSource
import com.macedonga.visor.ui.nowMillis
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/** One made-up capture: how long ago, and the two colours of its picture. */
private class Field(val minutesAgo: Long, val top: Long, val bottom: Long, val video: Boolean = false, val favorite: Boolean = false, val wide: Boolean = false)

/** The library of the phone made of nothing: photos and videos over four days, each a field of colour. */
internal class FakeLibrary : CaptureLibrary {
    private val fields = listOf(
        Field(6, 0xFF2B4C7E, 0xFFE8A87C),
        Field(9, 0xFF1F6F5C, 0xFFD9E4A3, video = true),
        Field(47, 0xFF7A3B69, 0xFFF2B5A0, favorite = true),
        Field(52, 0xFF24323F, 0xFF9FB8AD),
        Field(DAY + 130, 0xFF8C4A2F, 0xFFF4D58D, wide = true),
        Field(DAY + 134, 0xFF3A506B, 0xFFBFD7EA),
        Field(DAY + 310, 0xFF5B2A86, 0xFFFF9A8B, favorite = true),
        Field(DAY + 312, 0xFF0B3954, 0xFF87BBA2, video = true),
        Field(DAY + 500, 0xFF6B705C, 0xFFDDBEA9),
        Field(3 * DAY + 60, 0xFF14213D, 0xFFFCA311),
        Field(3 * DAY + 64, 0xFF283618, 0xFFDDA15E),
        Field(3 * DAY + 400, 0xFF4A4E69, 0xFFC9ADA7),
        Field(41 * DAY + 20, 0xFF264653, 0xFFE9C46A),
        Field(41 * DAY + 25, 0xFF6D597A, 0xFFEAAC8B),
    )
    private val drawn = HashMap<String, ImageBitmap>()

    override val items = MutableStateFlow<List<PhoneItem>?>(
        nowMillis().let { now ->
            fields.mapIndexed { i, f ->
                PhoneItem(
                    uri = "fake:$i", video = f.video, takenAt = now - f.minutesAgo * 60_000,
                    size = if (f.video) 18_400_000 else 2_300_000 + i * 41_000L,
                    width = if (f.video) 1080 else if (f.wide) 4032 else 3024, height = if (f.video) 1920 else if (f.wide) 3024 else 4032,
                    durationMs = if (f.video) 14_000 + i * 3_000L else 0, favorite = f.favorite,
                    name = "Visor_$i" + if (f.video) ".mp4" else ".jpg",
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
            val field = field(kept.uri) ?: return emptyList()
            return List(FRAMES) { i -> colourField(48, 64, lerp(Color(field.top), Color(field.bottom), i * 0.4f / FRAMES), Color(field.bottom)) }
        }
        override suspend fun source(kept: Kept, frameUs: Long?): ImageBitmap? {
            val field = field(kept.uri) ?: return null
            return drawn.getOrPut("edit:${kept.uri}") { colourField(600, 800, Color(field.top), Color(field.bottom)) }
        }
        override suspend fun roll(kept: Kept) = 2.4f
        override suspend fun apply(kept: Kept, edit: Edit): Kept = kept.copy(edit = edit).also { next -> this@FakeLibrary.kept.update { it + (next.handle to next) } }
    }

    override fun reload() = Unit
    override fun remove(uris: Collection<String>) = items.update { all -> all?.filter { it.uri !in uris } }
    override fun setFavorite(uris: Collection<String>, on: Boolean) =
        items.update { all -> all?.map { if (it.uri in uris) it.copy(favorite = on) else it } }

    override val pictures = object : GalleryPictures {
        override fun cachedThumb(item: GalleryItem) = picture(item)
        override suspend fun thumb(item: GalleryItem, preview: String?) = picture(item)
        override fun cachedPicture(item: GalleryItem, maxSide: Int) = picture(item)
        override suspend fun picture(item: GalleryItem, maxSide: Int) = picture(item)
    }

    // Drawn when first asked for and kept; main thread only.
    private fun picture(item: GalleryItem): ImageBitmap? {
        val phone = item.phone ?: return null
        val field = field(phone.uri) ?: return null
        return drawn.getOrPut(phone.uri) { colourField(if (phone.width > phone.height) 320 else 240, if (phone.width > phone.height) 240 else 320, Color(field.top), Color(field.bottom)) }
    }

    override val places = object : PlaceSource {
        override fun cached(lat: Double, lon: Double): String? = null
        override suspend fun of(lat: Double, lon: Double): String? = null
    }

    private fun field(uri: String) = fields.getOrNull(uri.substringAfter(':').toIntOrNull() ?: -1)

    override suspend fun camera(item: PhoneItem) = CameraFacts(exposureS = 1.0 / 120, iso = "100", fNumber = 2.2, focalMm = 4.7, model = null)
    override fun share(uris: List<String>) = Unit
    override fun openMap(lat: Double, lon: Double) = Unit

    private companion object {
        const val DAY = 24 * 60L
        const val FRAMES = 24
    }
}

/** A field of colour: one colour falling into the other, with a paler glow low in the frame. */
internal fun colourField(width: Int, height: Int, top: Color, bottom: Color): ImageBitmap {
    val image = ImageBitmap(width, height)
    val canvas = Canvas(image)
    val w = width.toFloat()
    val h = height.toFloat()
    canvas.drawRect(0f, 0f, w, h, Paint().apply { shader = LinearGradientShader(Offset.Zero, Offset(w * 0.3f, h), listOf(top, bottom)) })
    canvas.drawRect(0f, 0f, w, h, Paint().apply { shader = RadialGradientShader(Offset(w * 0.62f, h * 0.7f), w * 0.55f, listOf(Color.White.copy(alpha = 0.35f), Color.Transparent)) })
    return image
}
