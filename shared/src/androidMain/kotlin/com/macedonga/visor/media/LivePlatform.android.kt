package com.macedonga.visor.media

import android.graphics.Bitmap
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.navigationBarsIgnoringVisibility
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import java.net.URI

internal actual fun rtmpAddress(url: String): RtmpAddress? {
    val address = runCatching { URI(url) }.getOrNull() ?: return null
    if (address.scheme?.lowercase().let { it != "rtmp" && it != "rtmps" }) return null
    return RtmpAddress(address.host ?: return null, address.path.orEmpty())
}

internal actual class GlowPicture actual constructor(private val width: Int, private val height: Int) {
    private val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    actual val image: ImageBitmap = bitmap.asImageBitmap()

    actual fun write(pixels: IntArray) = bitmap.setPixels(pixels, 0, width, 0, 0, width, height)
}

@OptIn(ExperimentalLayoutApi::class)
internal actual val WindowInsets.Companion.statusRoom: WindowInsets
    @Composable get() = statusBarsIgnoringVisibility

@OptIn(ExperimentalLayoutApi::class)
internal actual val WindowInsets.Companion.navigationRoom: WindowInsets
    @Composable get() = navigationBarsIgnoringVisibility

internal actual fun oneDecimal(x: Float): String = "%.1f".format(x)
