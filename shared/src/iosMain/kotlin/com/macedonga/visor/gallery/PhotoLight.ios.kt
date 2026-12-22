package com.macedonga.visor.gallery

import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.unit.IntSize

// The newest few, oldest first.
private val glows = LinkedHashMap<ImageBitmap, ImageBitmap>()

internal actual fun keptGlow(image: ImageBitmap): ImageBitmap? = glows[image]

internal actual fun keepGlow(image: ImageBitmap, glow: ImageBitmap) {
    glows[image] = glow
    if (glows.size > KEPT) glows.remove(glows.keys.first())
}

internal actual fun glowOf(image: ImageBitmap): ImageBitmap {
    val portrait = image.height >= image.width
    val glow = ImageBitmap(if (portrait) 6 else 8, if (portrait) 8 else 6)
    Canvas(glow).drawImageRect(image, dstSize = IntSize(glow.width, glow.height), paint = Paint().apply { filterQuality = FilterQuality.Low })
    return glow
}

private const val KEPT = 64
