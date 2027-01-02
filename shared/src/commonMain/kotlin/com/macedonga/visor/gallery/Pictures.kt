package com.macedonga.visor.gallery

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.ImageBitmap

/** Where the gallery's pictures come from; the screen sets it. */
internal val LocalPictures = staticCompositionLocalOf<GalleryPictures> { error("no pictures outside the gallery") }

@Composable
fun rememberThumb(item: GalleryItem?, previews: Map<String, String>): State<ImageBitmap?> {
    val pictures = LocalPictures.current
    val preview = item?.capture?.cachedPreview(previews)
    val key = item?.phone?.uri ?: preview
    return produceState(item?.let(pictures::cachedThumb), item?.key, key, item?.phone?.size) {
        if (item != null) pictures.thumb(item, preview)?.let { value = it }
    }
}

/** The thumbnail at once, then the picture at [maxSide] when it is decoded. */
@Composable
fun rememberPicture(item: GalleryItem?, previews: Map<String, String>, maxSide: Int): State<ImageBitmap?> {
    val pictures = LocalPictures.current
    val preview = item?.capture?.cachedPreview(previews)
    return produceState(item?.let { pictures.cachedPicture(it, maxSide) ?: pictures.cachedThumb(it) }, item?.key, item?.phone?.uri, item?.phone?.size, preview, maxSide) {
        if (item == null) return@produceState
        if (value == null || item.onGlassesOnly) pictures.thumb(item, preview)?.let { value = it }
        pictures.picture(item, maxSide)?.let { value = it }
    }
}
