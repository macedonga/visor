package com.macedonga.visor.desktop.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.asSkiaColorFilter
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.layout.ContentScale
import com.macedonga.visor.core.design.Visor
import com.macedonga.visor.core.design.LightFrame
import com.macedonga.visor.core.design.Mood
import com.macedonga.visor.core.design.flashedCore
import com.macedonga.visor.kit.protocol.GlassesLook
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.FilterMipmap
import org.jetbrains.skia.FilterMode
import org.jetbrains.skia.Image
import org.jetbrains.skia.MipmapMode
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.util.concurrent.atomic.AtomicReferenceArray
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The pair on the Home, from pictures of the phone's model in [look]'s colours, lit by [light] as the phone's stage
 * lights it. It comes in folded and unfolds, and folds and unfolds as it does on the phone: the same springs, one
 * temple after the other with the framing behind them, drawn ahead of time frame by frame (tools/glasses_stills).
 * It floats a little so it never looks frozen, nods when the glasses connect, and its light is on while they record.
 * Nothing for a frame there is no model of.
 */
@Composable
fun Pair(look: GlassesLook?, closed: Boolean, mood: Mood, light: LightFrame, modifier: Modifier = Modifier) {
    if (!modelled(look)) return
    val variant = remember(look) { variantsOf(look).firstOrNull { it in VARIANTS } ?: VARIANTS.first() }
    val open = remember(variant) { still(variant, closed = false) }
    val shut = remember(variant) { still(variant, closed = true) }
    val fold = remember { Fold() }
    DisposableEffect(Unit) { onDispose { fold.end() } }
    LaunchedEffect(closed, variant) { fold.follow(closed, variant) }

    var entered by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { entered = true }
    val shown by animateFloatAsState(if (entered) 1f else 0f, tween(ENTER_MS))
    // The pair saying yes when the glasses answer: a dip of the head and back.
    val nod = remember { Animatable(0f) }
    var lastMood by remember { mutableStateOf(mood) }
    LaunchedEffect(mood) {
        val connected = mood == Mood.CONNECTED && lastMood == Mood.SEARCHING
        lastMood = mood
        if (connected) {
            nod.animateTo(1f, tween(140, easing = CubicBezierEasing(0.3f, 0f, 0.2f, 1f)))
            nod.animateTo(0f, spring(dampingRatio = 0.45f, stiffness = 260f))
        }
    }
    val lively by animateFloatAsState(liveliness(mood), tween(2_400))
    val led by animateFloatAsState(if (mood == Mood.RECORDING) 1f else 0f, tween(260))
    val ink = remember { org.jetbrains.skia.Paint() }
    DisposableEffect(Unit) { onDispose { ink.close() } }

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
        fun still(image: ImageBitmap?, alpha: Float, blend: BlendMode = BlendMode.SrcOver) {
            if (image == null || alpha <= 0f) return
            drawImage(
                image, srcSize = IntSize(image.width, image.height), dstOffset = IntOffset.Zero, dstSize = box,
                alpha = alpha * shown, colorFilter = filter, blendMode = blend, filterQuality = FilterQuality.High,
            )
        }
        // The phone's own drift, the part of it a picture can do: the float and the roll, from waves with no common beat.
        val t = light.time
        val lift = lively * LIFT_METRES * wave(t, 5.9f, 0.7f) * STILL_METRE * size.width
        val roll = lively * 0.5f * wave(t, 12.1f, 2.1f)
        val dip = nod.value
        val pivot = Offset(size.width * STILL_POOL_X, size.height * 0.5f)
        withTransform({
            translate(0f, -lift + dip * NOD_DROP * size.height)
            rotate(roll, pivot)
            scale(1f, 1f - dip * NOD_SQUASH, pivot)
        }) {
            val playing = fold.playing
            val settled = fold.settle.value
            when {
                playing == null -> {
                    // At rest. A look with no film of its fold goes from one still to the other.
                    val folded = fold.mix.value
                    still(open, 1f - folded)
                    still(shut, folded)
                }
                settled <= 0f -> {
                    ink.colorFilter = filter.asSkiaColorFilter()
                    ink.alpha = (shown * 255).roundToInt()
                    playing.draw(this, ink)
                }
                else -> drawIntoCanvas { canvas ->
                    // The film's last frame gives way to the still it ends on, the two adding up to one picture.
                    val all = Rect(-size.width, -size.height, size.width * 2, size.height * 2)
                    canvas.saveLayer(all, Paint())
                    canvas.saveLayer(all, Paint().apply { alpha = 1f - settled })
                    ink.colorFilter = filter.asSkiaColorFilter()
                    ink.alpha = (shown * 255).roundToInt()
                    playing.draw(this, ink)
                    canvas.restore()
                    still(if (fold.rest) shut else open, settled, BlendMode.Plus)
                    canvas.restore()
                }
            }
            // The capture light, white and breathing as the real one does, on the pair at rest.
            if (led > 0f && playing == null) {
                val at = if (fold.rest) LED_CLOSED else LED_OPEN
                val centre = Offset(size.width * at.x, size.height * at.y)
                val glow = led * shown * (0.55f + 0.45f * sin(2 * PI.toFloat() * t))
                val reach = size.width * LED_REACH
                drawCircle(Brush.radialGradient(listOf(Color.White.copy(alpha = 0.55f * glow), Color.Transparent), centre, reach), reach, centre)
                drawCircle(Color.White.copy(alpha = glow), reach * 0.16f, centre)
            }
        }
    }
}

/** Where the temples are: at rest, open or folded, or on the way between them with a film playing. */
private class Fold {
    /** Folded, when at rest. The pair comes in folded. */
    var rest by mutableStateOf(true)
        private set
    var playing by mutableStateOf<Playing?>(null)
        private set

    /** The still coming back over the film's last frame: 0 the film, 1 the still. */
    val settle = Animatable(0f)

    /** Without a film: 0 the open still, 1 the folded one. */
    val mix = Animatable(1f)
    private var arrived = false

    suspend fun follow(closed: Boolean, variant: String) {
        if (!arrived) {
            // Coming home, the pair has faded in before it unfolds.
            delay(ARRIVAL_MS)
            arrived = true
        }
        val before = playing
        if (before == null && rest == closed) return
        val films = withContext(Dispatchers.Default) { filmsOf(variant, closing = closed) }
        if (films == null) {
            end()
            mix.animateTo(if (closed) 1f else 0f, tween(PLAIN_MS))
            rest = closed
            return
        }
        // Turned back on its way, the fold goes on from the frame nearest to where the temples are.
        val from = before?.let { films.body.nearest(it.pose()) } ?: 0f
        val next = Playing(films, from, closed)
        try {
            coroutineScope {
                val decoding = launch(Dispatchers.Default) { next.decode() }
                // The first frame is there before the still gives way to it.
                while (!next.ready()) withFrameNanos { }
                settle.snapTo(0f)
                playing = next
                before?.close()
                val start = withFrameNanos { it }
                while (next.ms < films.body.length) {
                    val now = withFrameNanos { it }
                    next.ms = (from + (now - start) / 1_000_000f).coerceAtMost(films.body.length)
                }
                rest = closed
                mix.snapTo(if (closed) 1f else 0f)
                settle.animateTo(1f, tween(SETTLE_MS))
                playing = null
                decoding.cancel()
            }
        } finally {
            // Cut short, the film stays where it stopped until the next one takes over from it.
            if (playing !== next) next.close()
        }
    }

    fun end() {
        playing?.close()
        playing = null
    }
}

/** A fold on its way: the pair without its lenses at [ms] of its film, and the lenses that go with the framing there. */
private class Playing(private val films: Films, from: Float, closing: Boolean) {
    var ms by mutableFloatStateOf(from)
    private val first = films.body.before(from)
    private val body = Reel(films.body, IntArray(films.body.count - first) { first + it })
    private val firstLens = films.lens.step(films.body.framing[first])
    private val lens = Reel(films.lens, if (closing) IntArray(films.lens.count - firstLens) { firstLens + it } else IntArray(firstLens + 1) { firstLens - it })

    suspend fun decode() = coroutineScope {
        launch { body.decode() }
        launch { lens.decode() }
    }

    fun ready() = body.has(0) && lens.has(0)

    /** Each temple's fold and the framing, where the film is now. */
    fun pose(): FloatArray {
        val n = films.body.before(ms)
        return floatArrayOf(films.body.left[n], films.body.right[n], films.body.framing[n])
    }

    fun draw(scope: DrawScope, paint: org.jetbrains.skia.Paint) {
        val film = films.body
        val n = film.before(ms)
        val next = minOf(n + 1, film.count - 1)
        val part = if (next == n) 0f else ((ms - film.ms[n]) / (film.ms[next] - film.ms[n])).coerceIn(0f, 1f)
        // Between two drawn frames the pair goes on moving: where its middle is now, and how large.
        val x = film.x[n] + (film.x[next] - film.x[n]) * part
        val y = film.y[n] + (film.y[next] - film.y[n]) * part
        val scale = film.scale[n] + (film.scale[next] - film.scale[n]) * part
        val framing = film.framing[n] + (film.framing[next] - film.framing[n]) * part
        body.show(n - first)?.let { (shown, image) -> film.put(scope, image, shown, x, y, scale, paint) }
        val step = films.lens.step(framing)
        lens.show(abs(step - firstLens))?.let { (shown, image) -> films.lens.put(scope, image, shown, x, y, scale, paint) }
    }

    fun close() {
        body.close()
        lens.close()
    }
}

/** A film's frames decoded a little ahead of where it plays, in the order it plays them, and let go behind it. */
private class Reel(private val film: Film, private val order: IntArray) {
    private val frames = AtomicReferenceArray<Image?>(order.size)

    @Volatile
    private var head = 0

    @Volatile
    private var over = false
    private var dropped = 0

    suspend fun decode() = coroutineScope {
        for (place in order.indices) {
            while (place > head + AHEAD) delay(2)
            ensureActive()
            if (place < head - 1) continue
            val image = film.decode(order[place]) ?: continue
            frames.set(place, image)
            if (over) frames.getAndSet(place, null)?.close()
        }
    }

    fun has(place: Int) = frames.get(place.coerceIn(0, order.size - 1)) != null

    /** The frame at [place] in the order, or the last one before it that is ready, with its number in the film. */
    fun show(place: Int): kotlin.Pair<Int, Image>? {
        val at = place.coerceIn(0, order.size - 1)
        head = at
        while (dropped < at - 1) frames.getAndSet(dropped++, null)?.close()
        for (p in at downTo max(0, at - 3)) frames.get(p)?.let { return order[p] to it }
        return null
    }

    fun close() {
        over = true
        for (place in order.indices) frames.getAndSet(place, null)?.close()
    }
}

/**
 * One layer of the fold as tools/glasses_stills writes it: its frames, when each is due, the pose it shows, and where
 * the pair's middle stands in it. The numbers are in parts of the stills' box, which the film reaches out of.
 */
private class Film(private val bytes: ByteArray) {
    val count: Int
    private val box: Rect
    val ms: FloatArray
    val left: FloatArray
    val right: FloatArray
    val framing: FloatArray
    val x: FloatArray
    val y: FloatArray
    val scale: FloatArray
    private val starts: IntArray
    private val lengths: IntArray

    init {
        val head = DataInputStream(ByteArrayInputStream(bytes))
        require(head.readInt() == MAGIC && head.readUnsignedShort() == 1)
        count = head.readUnsignedShort()
        head.skipBytes(4)
        box = Rect(head.readFloat(), head.readFloat(), head.readFloat(), head.readFloat())
        ms = FloatArray(count); left = FloatArray(count); right = FloatArray(count); framing = FloatArray(count)
        x = FloatArray(count); y = FloatArray(count); scale = FloatArray(count)
        starts = IntArray(count); lengths = IntArray(count)
        var at = HEAD_BYTES + count * FRAME_BYTES
        for (n in 0 until count) {
            ms[n] = head.readUnsignedShort().toFloat()
            left[n] = head.readFloat(); right[n] = head.readFloat(); framing[n] = head.readFloat()
            x[n] = head.readFloat(); y[n] = head.readFloat(); scale[n] = head.readFloat()
            lengths[n] = head.readInt()
            starts[n] = at
            at += lengths[n]
        }
        require(at == bytes.size)
    }

    val length: Float get() = ms[count - 1]

    /** The last frame due at or before [time]. */
    fun before(time: Float): Int {
        var n = 0
        while (n + 1 < count && ms[n + 1] <= time) n++
        return n
    }

    /** The frame whose framing is nearest: the lenses' film is steps of it. */
    fun step(of: Float): Int = (0 until count).minBy { abs(framing[it] - of) }

    /** When the frame nearest to a pose is due: each temple's fold counts, the framing less. */
    fun nearest(pose: FloatArray): Float =
        ms[(0 until count).minBy { abs(left[it] - pose[0]) + abs(right[it] - pose[1]) + abs(framing[it] - pose[2]) * 0.5f }]

    /** Decoded here and now, so drawing it costs nothing. */
    fun decode(n: Int): Image? = runCatching {
        Image.makeFromEncoded(bytes.copyOfRange(starts[n], starts[n] + lengths[n])).use { packed ->
            Bitmap.makeFromImage(packed).use { pixels ->
                pixels.setImmutable()
                Image.makeFromBitmap(pixels)
            }
        }
    }.getOrNull()

    /** Draws frame [n] with the pair's middle at [x], [y] and its size [scale], which the frame itself may be a moment behind. */
    fun put(scope: DrawScope, image: Image, n: Int, x: Float, y: Float, scale: Float, paint: org.jetbrains.skia.Paint) = with(scope) {
        val grown = scale / this@Film.scale[n]
        val middle = Offset(this@Film.x[n] * size.width, this@Film.y[n] * size.height)
        withTransform({
            translate((x - this@Film.x[n]) * size.width, (y - this@Film.y[n]) * size.height)
            scale(grown, grown, middle)
        }) {
            drawIntoCanvas { canvas ->
                canvas.nativeCanvas.drawImageRect(
                    image, org.jetbrains.skia.Rect.makeWH(image.width.toFloat(), image.height.toFloat()),
                    org.jetbrains.skia.Rect.makeLTRB(box.left * size.width, box.top * size.height, box.right * size.width, box.bottom * size.height),
                    SMOOTH, paint, true,
                )
            }
        }
    }

    private companion object {
        const val MAGIC = 0x56464C4D
        const val HEAD_BYTES = 28
        const val FRAME_BYTES = 30
        val SMOOTH = FilterMipmap(FilterMode.LINEAR, MipmapMode.LINEAR)
    }
}

/** The two layers of a fold: the pair without its lenses on its way, and the lenses at steps of the framing. */
private class Films(val body: Film, val lens: Film)

private val films = HashMap<String, Film?>()

private fun film(name: String): Film? = synchronized(films) {
    films.getOrPut(name) { runCatching { Pictures::class.java.getResourceAsStream("/glasses/$name.film")?.use { Film(it.readBytes()) } }.getOrNull() }
}

private fun filmsOf(variant: String, closing: Boolean): Films? {
    val frame = variant.substringBefore('_')
    val body = film("${frame}_${if (closing) "closing" else "opening"}") ?: return null
    val lens = film("lens_${variant.substringAfter('_')}") ?: return null
    return Films(body, lens)
}

/** How much the pair drifts on its own: asleep out of reach, restless while searching, calm when ready. The phone's. */
private fun liveliness(mood: Mood): Float = when (mood) {
    Mood.ABSENT, Mood.FAR -> 0.25f
    Mood.SEARCHING -> 1.3f
    Mood.CHARGING -> 0.45f
    Mood.RECORDING -> 0.6f
    Mood.CONNECTED, Mood.LOW_BATTERY -> 1f
    Mood.IMPORTING, Mood.GOING_LIVE -> 0.8f
    Mood.ASLEEP -> 0.2f
    Mood.IN_CASE -> 0.45f
}

private fun wave(t: Float, periodSeconds: Float, phase: Float = 0f) = sin(2 * PI.toFloat() * t / periodSeconds + phase)

private val stills = HashMap<String, ImageBitmap?>()

private fun still(variant: String, closed: Boolean): ImageBitmap? {
    val name = "/glasses/${variant}_${if (closed) "closed" else "open"}.webp"
    return stills.getOrPut(name) {
        runCatching { Pictures::class.java.getResourceAsStream(name)?.use { Image.makeFromEncoded(it.readBytes()).toComposeImageBitmap() } }.getOrNull()
    }
}

private object Pictures

/** A pair's picture, small and open, in its colours; the glyph for a frame there is no picture of. */
@Composable
fun PairPicture(look: GlassesLook?, modifier: Modifier = Modifier) {
    val picture = remember(look) { if (modelled(look)) still(variantsOf(look).firstOrNull { it in VARIANTS } ?: VARIANTS.first(), closed = false) else null }
    Box(modifier, contentAlignment = Alignment.Center) {
        if (picture != null) androidx.compose.foundation.Image(picture, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit, filterQuality = FilterQuality.Medium)
        else Icon(Icons.Glasses, null, Modifier.size(22.dp), tint = Visor.colors.textSecondary)
    }
}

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

private const val ENTER_MS = 700
private const val ARRIVAL_MS = 520L
// The film's last frame gives way to the still over this long; a look with no film goes between its stills in PLAIN_MS.
private const val SETTLE_MS = 160
private const val PLAIN_MS = 420
// How many frames are decoded ahead of the one on screen.
private const val AHEAD = 5
private const val LIFT_METRES = 0.0012f
private const val NOD_DROP = 0.035f
private const val NOD_SQUASH = 0.03f
private const val STUDIO_FLOOR = 0.3f
private const val LAMP_SHARE = 0.6f

// Where the pair stands in a still, as tools/glasses_stills prints it: the still's shape, the spot under the pair
// in parts of its width and height, and how much of its width a metre takes.
const val STILL_ASPECT = 2.3026f
const val STILL_POOL_X = 0.5497f
const val STILL_POOL_Y = 0.6836f
const val STILL_METRE = 5.3369f
// The capture light in a still, open and folded, and how far its glow reaches, in parts of the still's width.
private val LED_OPEN = Offset(0.0401f, 0.3032f)
private val LED_CLOSED = Offset(0.2054f, 0.2323f)
private const val LED_REACH = 0.022f
