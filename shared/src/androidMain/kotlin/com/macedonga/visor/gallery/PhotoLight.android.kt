package com.macedonga.visor.gallery

import android.graphics.Bitmap
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import java.util.WeakHashMap

private val glows = WeakHashMap<ImageBitmap, ImageBitmap>()

internal actual fun keptGlow(image: ImageBitmap): ImageBitmap? = glows[image]

internal actual fun keepGlow(image: ImageBitmap, glow: ImageBitmap) {
    glows[image] = glow
}

internal actual fun glowOf(image: ImageBitmap): ImageBitmap {
    val source = image.asAndroidBitmap().let { if (it.config == Bitmap.Config.HARDWARE) it.copy(Bitmap.Config.ARGB_8888, false) else it }
    val portrait = source.height >= source.width
    return Bitmap.createScaledBitmap(source, if (portrait) 6 else 8, if (portrait) 8 else 6, true).asImageBitmap()
}
