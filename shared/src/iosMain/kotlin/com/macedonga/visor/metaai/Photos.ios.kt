package com.macedonga.visor.metaai

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.window.DialogProperties
import com.macedonga.visor.core.assistant.File
import com.macedonga.visor.core.assistant.readBytes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Image

// Decoded by Skia, the newest few kept, oldest out first.
private val kept = LinkedHashMap<String, ImageBitmap>()
private var keptBytes = 0L

private fun cached(key: String): ImageBitmap? = kept[key]

private fun keep(key: String, image: ImageBitmap) {
    kept[key] = image
    keptBytes += image.width.toLong() * image.height * 4
    while (keptBytes > MAX_KEPT && kept.size > 1) {
        val oldest = kept.keys.first()
        kept.remove(oldest)?.let { keptBytes -= it.width.toLong() * it.height * 4 }
    }
}

private suspend fun load(path: String, maxSide: Int): ImageBitmap? = withContext(Dispatchers.IO) {
    val bytes = runCatching { File(path).readBytes() }.getOrNull() ?: return@withContext null
    val full = runCatching { Image.makeFromEncoded(bytes).toComposeImageBitmap() }.getOrNull() ?: return@withContext null
    val longest = maxOf(full.width, full.height)
    if (longest <= maxSide) return@withContext full
    val scale = maxSide.toFloat() / longest
    val small = ImageBitmap((full.width * scale).toInt().coerceAtLeast(1), (full.height * scale).toInt().coerceAtLeast(1))
    Canvas(small).drawImageRect(full, dstSize = IntSize(small.width, small.height), paint = Paint().apply { filterQuality = FilterQuality.Medium })
    small
}

@Composable
actual fun rememberDiaryPhoto(path: String?, maxSide: Int): State<ImageBitmap?> =
    produceState(path?.let { cached("$it:$maxSide") }, path, maxSide) {
        value = path?.let { cached("$it:$maxSide") }
        if (path != null && value == null) value = load(path, maxSide)?.also { keep("$path:$maxSide", it) }
    }

actual fun averageColor(image: ImageBitmap): Color {
    val px = IntArray(image.width * image.height)
    image.readPixels(px)
    var r = 0L
    var g = 0L
    var b = 0L
    for (p in px) {
        r += (p shr 16) and 0xFF
        g += (p shr 8) and 0xFF
        b += p and 0xFF
    }
    val n = px.size.coerceAtLeast(1)
    return Color((r / n).toInt(), (g / n).toInt(), (b / n).toInt())
}

private const val MAX_KEPT = 24L * 1024 * 1024

internal actual fun wholeScreen(): DialogProperties = DialogProperties(usePlatformDefaultWidth = false, usePlatformInsets = false)

actual fun imageOf(bytes: ByteArray): ImageBitmap? = runCatching { Image.makeFromEncoded(bytes).toComposeImageBitmap() }.getOrNull()
