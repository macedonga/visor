package com.macedonga.visor.gallery

import android.content.Context
import android.graphics.ImageDecoder
import android.net.Uri
import android.util.LruCache
import android.util.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.macedonga.visor.core.media.orientGalleryHeic
import java.io.File
import kotlin.math.max
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Decoded thumbnails and screen-sized pictures in one LRU cache. */
object Images {
    private val cache = object : LruCache<String, ImageBitmap>(CACHE_BYTES) {
        override fun sizeOf(key: String, value: ImageBitmap) = value.width * value.height * 4
    }

    fun cached(key: String): ImageBitmap? = cache.get(key)

    /** A square-ish thumbnail at least [THUMB_PX] on its short side: the phone copy's, else the glasses' [preview]. */
    suspend fun thumb(context: Context, item: GalleryItem, preview: File?): ImageBitmap? = load(thumbKey(item)) {
        val phone = item.phone
        if (phone != null) {
            val uri = Uri.parse(phone.uri)
            val thumb = context.contentResolver.loadThumbnail(uri, Size(THUMB_PX, THUMB_PX), null)
            if (phone.name.endsWith(".heic", ignoreCase = true)) orientGalleryHeic(context.contentResolver, uri, thumb).asImageBitmap()
            else thumb.asImageBitmap()
        } else {
            preview?.let { ImageDecoder.decodeBitmap(ImageDecoder.createSource(it)).asImageBitmap() }
        }
    }

    /** The phone copy decoded to fit within [maxSide] pixels on its long side, upright. */
    suspend fun picture(context: Context, item: GalleryItem, maxSide: Int): ImageBitmap? {
        val phone = item.phone ?: return null
        return load(pictureKey(item, maxSide)) {
            val uri = Uri.parse(phone.uri)
            if (phone.video) {
                context.contentResolver.loadThumbnail(uri, Size(maxSide, maxSide), null).asImageBitmap()
            } else {
                val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
                    val long = max(info.size.width, info.size.height)
                    if (long > maxSide) {
                        val scale = maxSide.toFloat() / long
                        decoder.setTargetSize((info.size.width * scale).toInt(), (info.size.height * scale).toInt())
                    }
                }
                if (phone.name.endsWith(".heic", ignoreCase = true)) orientGalleryHeic(context.contentResolver, uri, bitmap).asImageBitmap()
                else bitmap.asImageBitmap()
            }
        }
    }

    /** A gallery thumbnail by its uri, [px] square, video posters included. */
    suspend fun thumb(context: Context, uri: Uri, px: Int): ImageBitmap? = load(thumbKey(uri, px)) {
        context.contentResolver.loadThumbnail(uri, Size(px, px), null).asImageBitmap()
    }

    /** A preview file scaled to fit within [px] on its long side. */
    suspend fun preview(file: File, px: Int): ImageBitmap? = load(previewKey(file, px)) {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
            val scale = px.toFloat() / max(info.size.width, info.size.height)
            if (scale < 1f) decoder.setTargetSize((info.size.width * scale).toInt(), (info.size.height * scale).toInt())
        }.asImageBitmap()
    }

    private suspend fun load(key: String, decode: () -> ImageBitmap?): ImageBitmap? {
        cache.get(key)?.let { return it }
        val image = withContext(Dispatchers.IO) { runCatching { decode() }.getOrNull() } ?: return null
        cache.put(key, image)
        return image
    }

    fun forget(item: GalleryItem) {
        val uri = item.phone?.uri ?: return
        for (key in cache.snapshot().keys) if (key.startsWith("t:$uri:") || key.startsWith("p:$uri:")) cache.remove(key)
    }

    /** A phone copy's keys carry its size, so an edited photo is decoded again. */
    fun thumbKey(item: GalleryItem) = "t:" + (item.phone?.let { "${it.uri}:${it.size}" } ?: item.key)

    fun pictureKey(item: GalleryItem, maxSide: Int) = "p:${item.phone?.uri}:${item.phone?.size}:$maxSide"

    fun thumbKey(uri: Uri, px: Int) = "t:$uri:${px}px"

    fun previewKey(file: File, px: Int) = "f:${file.path}:${file.lastModified()}:$px"

    private const val CACHE_BYTES = 96 * 1024 * 1024
    const val THUMB_PX = 320
}
