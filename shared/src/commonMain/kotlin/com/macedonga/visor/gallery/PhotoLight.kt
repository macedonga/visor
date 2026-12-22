package com.macedonga.visor.gallery

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlin.math.max
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A photo's colours as a soft pool of light; [center] and [radius] are fractions of the size. */
@Composable
fun PhotoLight(
    image: ImageBitmap?,
    modifier: Modifier = Modifier,
    level: Float = 0.6f,
    center: Offset = Offset(0.5f, 0.5f),
    radius: Float = 0.75f,
) {
    val glow by produceState<ImageBitmap?>(image?.let(::keptGlow), image) {
        value = image?.let { keptGlow(it) ?: withContext(Dispatchers.Default) { glowOf(it) }.also { g -> keepGlow(it, g) } }
    }
    val breath = rememberInfiniteTransition(label = "light")
    val swell by breath.animateFloat(1f, 1.07f, infiniteRepeatable(tween(BREATH_MS, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "swell")
    Crossfade(glow, modifier, animationSpec = tween(CROSSFADE_MS), label = "glow") { field ->
        if (field == null) return@Crossfade
        Canvas(
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    compositingStrategy = CompositingStrategy.Offscreen
                    alpha = level
                    renderEffect = BlurEffect(size.minDimension * 0.16f, size.minDimension * 0.16f, TileMode.Clamp)
                },
        ) {
            val w = size.width * swell * 1.15f
            val h = size.height * swell * 1.15f
            drawImage(
                field,
                dstOffset = IntOffset((center.x * size.width - w / 2).toInt(), (center.y * size.height - h / 2).toInt()),
                dstSize = IntSize(w.toInt(), h.toInt()),
                filterQuality = FilterQuality.Low,
            )
            // The pool: full at the heart, nothing at the rim.
            val c = Offset(center.x * size.width, center.y * size.height)
            drawRect(
                Brush.radialGradient(
                    0f to Color.Black, 0.45f to Color.Black.copy(alpha = 0.8f), 0.75f to Color.Black.copy(alpha = 0.25f), 1f to Color.Transparent,
                    center = c, radius = max(size.width, size.height) * radius,
                ),
                blendMode = BlendMode.DstIn,
            )
        }
    }
}

/** Glows already worked out, so a picture seen before is lit from its first frame; main thread only. */
internal expect fun keptGlow(image: ImageBitmap): ImageBitmap?

internal expect fun keepGlow(image: ImageBitmap, glow: ImageBitmap)

/** The picture at 6×8 pixels: only its colours and where they sit are left. */
internal expect fun glowOf(image: ImageBitmap): ImageBitmap

private const val BREATH_MS = 4500
private const val CROSSFADE_MS = 700
