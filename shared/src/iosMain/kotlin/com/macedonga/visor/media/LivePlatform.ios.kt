package com.macedonga.visor.media

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.statusBars
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeImageBitmap
import org.jetbrains.skia.Bitmap
import platform.Foundation.NSNumber
import platform.Foundation.NSNumberFormatter
import platform.Foundation.NSNumberFormatterDecimalStyle
import platform.Foundation.numberWithDouble
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ImageInfo

internal actual fun rtmpAddress(url: String): RtmpAddress? {
    val scheme = url.substringBefore("://", "").lowercase()
    if (scheme != "rtmp" && scheme != "rtmps") return null
    val rest = url.substringAfter("://")
    val authority = rest.substringBefore('/').substringAfterLast('@')
    val host = if (authority.startsWith("[")) authority.substringBefore(']') + "]" else authority.substringBefore(':')
    if (host.isEmpty() || host.any { it.isWhitespace() }) return null
    return RtmpAddress(host, if ('/' in rest) "/" + rest.substringAfter('/') else "")
}

internal actual class GlowPicture actual constructor(private val width: Int, private val height: Int) {
    private var current = picture(IntArray(width * height))
    actual val image: ImageBitmap get() = current

    // A new picture each time: what is drawn never changes under the drawing.
    actual fun write(pixels: IntArray) {
        current = picture(pixels)
    }

    private fun picture(pixels: IntArray): ImageBitmap {
        // Skia's N32 is BGRA in memory on an iPhone: each pixel's bytes from the lowest.
        val bytes = ByteArray(width * height * 4)
        for (n in 0 until width * height) {
            val p = pixels[n]
            bytes[n * 4] = p.toByte()
            bytes[n * 4 + 1] = (p shr 8).toByte()
            bytes[n * 4 + 2] = (p shr 16).toByte()
            bytes[n * 4 + 3] = (p ushr 24).toByte()
        }
        val bitmap = Bitmap()
        bitmap.allocPixels(ImageInfo.makeN32(width, height, ColorAlphaType.OPAQUE))
        bitmap.installPixels(bytes)
        return bitmap.asComposeImageBitmap()
    }
}

internal actual val WindowInsets.Companion.statusRoom: WindowInsets
    @Composable get() = statusBars

internal actual val WindowInsets.Companion.navigationRoom: WindowInsets
    @Composable get() = navigationBars

private val decimals = NSNumberFormatter().apply {
    numberStyle = NSNumberFormatterDecimalStyle
    minimumFractionDigits = 1u
    maximumFractionDigits = 1u
}

internal actual fun oneDecimal(x: Float): String = decimals.stringFromNumber(NSNumber.numberWithDouble(x.toDouble())) ?: x.toString()
