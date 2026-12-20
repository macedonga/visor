package com.macedonga.visor.desktop.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import com.macedonga.visor.core.design.LightFrame
import com.macedonga.visor.core.design.flashedCore
import com.macedonga.visor.kit.protocol.GlassesLook
import org.jetbrains.skia.Image
import kotlin.math.max
import kotlin.math.sqrt

/**
 * The pair on the Home: a still of the phone's model in [look]'s colours, open or folded, lit by [light] as the
 * phone's stage lights it. Nothing for a frame there is no model of.
 */
@Composable
fun PairStill(look: GlassesLook?, closed: Boolean, light: LightFrame, modifier: Modifier = Modifier) {
    if (!modelled(look)) return
    val variant = remember(look) { variantsOf(look).firstOrNull { it in VARIANTS } ?: VARIANTS.first() }
    val open = remember(variant) { still(variant, closed = false) }
    val shut = remember(variant) { still(variant, closed = true) }
    val fold by animateFloatAsState(if (closed) 1f else 0f, tween(FOLD_MS))
    var entered by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { entered = true }
    val shown by animateFloatAsState(if (entered) 1f else 0f, tween(ENTER_MS))
    Canvas(modifier) {
        light.tick.longValue
        // The stage's sums: the lamps take the light's colour and the root of its level, the studio never goes dark.
        val lit = sqrt(max(light.level, 0f)).coerceAtMost(1f)
        val bright = STUDIO_FLOOR + (1f - STUDIO_FLOOR) * lit
        val core = light.flashedCore()
        fun part(c: Float) = bright * (1f + (c - 1f) * LAMP_SHARE)
        val filter = ColorFilter.colorMatrix(
            ColorMatrix(
                floatArrayOf(
                    part(core[0]), 0f, 0f, 0f, 0f,
                    0f, part(core[1]), 0f, 0f, 0f,
                    0f, 0f, part(core[2]), 0f, 0f,
                    0f, 0f, 0f, 1f, 0f,
                ),
            ),
        )
        val box = IntSize(size.width.toInt(), size.height.toInt())
        fun draw(image: ImageBitmap?, alpha: Float) {
            if (image == null || alpha <= 0f) return
            drawImage(image, dstOffset = IntOffset.Zero, dstSize = box, alpha = alpha * shown, colorFilter = filter, filterQuality = FilterQuality.High)
        }
        draw(open, 1f - fold)
        draw(shut, fold)
    }
}

private val stills = HashMap<String, ImageBitmap?>()

private fun still(variant: String, closed: Boolean): ImageBitmap? {
    val name = "/glasses/${variant}_${if (closed) "closed" else "open"}.webp"
    return stills.getOrPut(name) {
        runCatching { PairStill::class.java.getResourceAsStream(name)?.use { Image.makeFromEncoded(it.readBytes()).toComposeImageBitmap() } }.getOrNull()
    }
}

private object PairStill

/** Whether there is a model of [look]'s frame; an unknown look gets the one there is. The phone's rule (stage/Frames.kt). */
fun modelled(look: GlassesLook?): Boolean = look?.style?.lowercase()?.let { it in STYLES } ?: true

/** [look]'s stills, best first: colour and lens, colour and tint, then the finish and tint every model has. */
private fun variantsOf(look: GlassesLook?): List<String> {
    val color = look?.color?.lowercase()
    val tint = lensTint(look?.lens)
    val finish = if (color?.startsWith("matte") == true) "matte" else "shiny"
    val frame = if (color != null && TORTOISE.any { it in color }) "havana" else finish
    return listOfNotNull(
        color?.let { c -> look.lens?.let { "${c}_${it.lowercase()}" } },
        color?.let { "${it}_$tint" },
        "${frame}_$tint",
        "${finish}_$tint",
    ).distinct()
}

private fun lensTint(lens: String?): String = lens?.lowercase().let {
    when {
        it == null -> "clear"
        "blue" in it || "sapphire" in it -> "blue"
        "g15" in it || "green" in it || "emerald" in it -> "green"
        "transitions" in it -> "graphite"
        it.startsWith("clear") -> "clear"
        else -> "graphite"
    }
}

private val STYLES = setOf("wayfarer", "wayfarer_large")
private val TORTOISE = listOf("havana", "habana", "tortoise")
private val VARIANTS = listOf("shiny", "matte", "havana").flatMap { frame -> listOf("graphite", "clear", "green", "blue").map { "${frame}_$it" } }

private const val FOLD_MS = 520
private const val ENTER_MS = 700
private const val STUDIO_FLOOR = 0.3f
private const val LAMP_SHARE = 0.6f

// Where the pair stands in a still, as tools/glasses_stills prints it: the still's shape, the spot under the pair
// in parts of its width and height, and how much of its width a metre takes.
const val STILL_ASPECT = 2.3026f
const val STILL_POOL_X = 0.5497f
const val STILL_POOL_Y = 0.6836f
const val STILL_METRE = 5.3369f
