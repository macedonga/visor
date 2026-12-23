package com.macedonga.visor.desktop.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.neverEqualPolicy
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import com.macedonga.visor.core.design.LightFrame
import com.macedonga.visor.core.design.Mood
import com.macedonga.visor.core.design.flashedCore
import com.macedonga.visor.core.link.HomePose
import com.macedonga.visor.desktop.stage.Follower
import com.macedonga.visor.desktop.stage.Frame
import com.macedonga.visor.desktop.stage.LiveStage
import com.macedonga.visor.kit.protocol.GlassesLook
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.jetbrains.skia.FilterMipmap
import org.jetbrains.skia.FilterMode
import org.jetbrains.skia.MipmapMode
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Rect
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The pair on the Home, drawn live from the phone's model as the phone draws it (stage/Renderer). It moves as the
 * phone's does: it comes in folded and unfolds one temple after the other, drifts so it never looks frozen, nods when
 * the glasses connect, turns under a drag and springs back. While [follow] has the phone's own frames, it stands
 * exactly as the pair on the phone's Home does, the tilt of the phone in the hand included. Where OpenGL is missing
 * it is shown from its pictures ([Pair]).
 *
 * The box is as large as the stills are, and the picture reaches out of it. The middle of the box is the bridge of
 * the pair, open or folded: what the eye takes for the middle of a pair of glasses, with the temple reaching out
 * to one side. The phone turns the pair about the middle of its volume, and so does this.
 */
@Composable
fun LivePair(look: GlassesLook?, product: Int?, closed: Boolean, mood: Mood, light: LightFrame, follow: Follower?, modifier: Modifier = Modifier) {
    if (!modelled(look, product)) return
    val stage by LiveStage.state.collectAsState()
    if (stage == LiveStage.State.GONE) {
        // From its pictures: the same place, as near as a picture that does not know its own framing can be put.
        val folded by animateFloatAsState(if (closed) 1f else 0f, tween(FRAMING_MS))
        return Pair(look, product, closed, mood, light, modifier.graphicsLayer { translationX = size.width * (0.5f - STILL_POOL_X + bridge(folded) * STILL_METRE) })
    }
    val variants = remember(look) { variantsOf(look) }

    // The temples, the right first closing and the left first opening, and the framing behind them: the phone's Hinge.
    val left = remember { Animatable(1f) }
    val right = remember { Animatable(1f) }
    val framing = remember { Animatable(1f) }
    var arrived by remember { mutableStateOf(false) }
    LaunchedEffect(closed) {
        if (!arrived) {
            LiveStage.state.first { it != LiveStage.State.STARTING }
            delay(ARRIVAL_MS)
            arrived = true
        }
        val target = if (closed) 1f else 0f
        val (first, second) = if (closed) right to left else left to right
        launch { first.animateTo(target, HINGE) }
        launch {
            delay(STAGGER_MS)
            second.animateTo(target, HINGE)
        }
        launch { framing.animateTo(target, tween(FRAMING_MS, easing = CubicBezierEasing(0.65f, 0f, 0.35f, 1f))) }
    }
    // The pair saying yes when the glasses answer.
    val nod = remember { Animatable(0f) }
    var lastMood by remember { mutableStateOf(mood) }
    LaunchedEffect(mood) {
        val connected = mood == Mood.CONNECTED && lastMood == Mood.SEARCHING
        lastMood = mood
        if (connected) {
            nod.animateTo(NOD_DEGREES, tween(140, easing = CubicBezierEasing(0.3f, 0f, 0.2f, 1f)))
            nod.animateTo(0f, spring(dampingRatio = 0.45f, stiffness = 260f))
        }
    }
    // A drag turns it, harder the further it is turned, and it springs back.
    val turn = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()

    var shot by remember { mutableStateOf<LiveStage.Shot?>(null, neverEqualPolicy()) }
    DisposableEffect(Unit) { onDispose { shot?.image?.close() } }
    var width by remember { mutableIntStateOf(0) }
    val wanted = rememberUpdatedState(Triple(variants, mood, follow))
    LaunchedEffect(Unit) {
        var asked: Frame? = null
        var lively = liveliness(mood)
        // How much the phone's own frames count, 0 to 1, and the last of them.
        var theirs = 0f
        var last: HomePose? = null
        var before = 0L
        var seen = 0f
        while (true) {
            val now = withFrameNanos { it }
            val dt = if (before == 0L) 0f else ((now - before) / 1e9f).coerceAtMost(0.1f)
            before = now
            LiveStage.take()?.let { fresh ->
                shot?.image?.close()
                shot = fresh
            }
            if (width <= 0 || stage != LiveStage.State.READY) continue
            val (looks, feeling, feed) = wanted.value
            seen = (seen + dt * 1000f / ENTER_MS).coerceAtMost(1f)

            // Its own slow turn, lean, roll and float, from waves with no common beat: the phone's Drift.
            lively += (liveliness(feeling) - lively) * (1f - Math.pow(1.0 - 0.02, dt * 60.0).toFloat())
            val t = light.time
            val mine = HomePose(
                0, against(left.value), against(right.value), framing.value,
                yaw = lively * (2.2f * wave(t, 13.7f) + 0.9f * wave(t, 7.3f, 1.3f)),
                pitch = nod.value + lively * (0.8f * wave(t, 10.9f, 0.4f) + 0.3f * wave(t, 4.7f, 2.2f)),
                roll = lively * 0.5f * wave(t, 12.1f, 2.1f),
                y = lively * 0.0012f * wave(t, 5.9f, 0.7f),
                led = if (feeling == Mood.RECORDING) (if (light.still) 1f else 0.55f + 0.45f * sin(2 * PI.toFloat() * t)) else 0f,
            )
            // The phone's frames take over as they come and hand back when it goes quiet, never at once.
            val now2 = feed?.at(System.nanoTime())
            if (now2 != null) last = now2
            theirs = (theirs + (if (now2 != null) dt else -dt) * 1000f / HANDOVER_MS).coerceIn(0f, 1f)
            val held = last
            val pose = if (held == null || theirs <= 0f) mine else Follower.between(mine, held, theirs * theirs * (3f - 2f * theirs))

            // The lamp takes the light's colour and the root of its level; the studio never goes quite dark.
            val lit = sqrt(max(light.level, 0f))
            // The phone's stage is as wide as its screen; out of it, the pair is out of sight.
            val gone = abs(pose.slide).coerceIn(0f, 1f)
            val ppm = width * STILL_METRE
            val scale = (MAX_PICTURE / (ACROSS * ppm)).coerceAtMost(1f)
            val frame = Frame(
                (ACROSS * ppm * scale).roundToInt().coerceAtLeast(16), (DOWN * ppm * scale).roundToInt().coerceAtLeast(16), ACROSS, DOWN, looks,
                pose.left, pose.right, pose.framing, pose.yaw + turn.value, pose.pitch, pose.roll, pose.x, pose.y, pose.slide, pose.led,
                lamp = KEY_LUX * (lit + light.flash), core = light.flashedCore(), studio = STUDIO * (0.18f + 0.82f * lit.coerceAtMost(1.1f)),
                alpha = seen * (1f - gone),
            )
            if (!frame.same(asked)) {
                asked = frame
                LiveStage.ask(frame)
            }
        }
    }

    val ink = remember { Paint() }
    DisposableEffect(Unit) { onDispose { ink.close() } }
    Canvas(
        modifier
            .onSizeChanged { width = it.width }
            .pointerHoverIcon(PointerIcon.Hand)
            .pointerInput(Unit) {
                val back = spring<Float>(dampingRatio = 0.62f, stiffness = Spring.StiffnessLow)
                detectHorizontalDragGestures(
                    onDragEnd = { scope.launch { turn.animateTo(0f, back) } },
                    onDragCancel = { scope.launch { turn.animateTo(0f, back) } },
                ) { change, dx ->
                    change.consume()
                    // A drag across the phone's stage is about one turn; the same here, whatever the size.
                    val perPx = TURN_DEGREES / (STAGE_METRES * size.width * STILL_METRE)
                    val yaw = turn.value
                    val next = (yaw + dx * perPx * (1f - (abs(yaw) / MAX_YAW).coerceIn(0f, 0.9f))).coerceIn(-MAX_YAW, MAX_YAW)
                    scope.launch { turn.snapTo(next) }
                }
            },
    ) {
        val picture = shot ?: return@Canvas
        // The picture's middle is where the phone's camera looks: over the spot the pair stands on.
        val ppm = size.width * STILL_METRE
        val w = picture.frame.across * ppm
        val h = picture.frame.down * ppm
        val x = size.width / 2 + bridge(picture.frame.framing) * ppm - w / 2
        val y = size.height * VIEW_Y - h / 2
        ink.alpha = (picture.frame.alpha * 255).roundToInt().coerceIn(0, 255)
        drawIntoCanvas { canvas ->
            canvas.nativeCanvas.drawImageRect(
                picture.image, Rect.makeWH(picture.image.width.toFloat(), picture.image.height.toFloat()), Rect.makeXYWH(x, y, w, h), SMOOTH, ink, true,
            )
        }
    }
}

/** How far the spot the pair turns about is from its bridge, in metres on the picture: open, the front stands forward of it. */
private fun bridge(framing: Float) = BRIDGE_OPEN + (BRIDGE_SHUT - BRIDGE_OPEN) * framing

private fun wave(t: Float, periodSeconds: Float, phase: Float = 0f) = sin(2 * PI.toFloat() * t / periodSeconds + phase)

/** A temple springing past a stop bounces back off it rather than through the frame. */
private fun against(v: Float) = when {
    v > 1f -> 2f - v
    v < 0f -> -v
    else -> v
}

private val SMOOTH = FilterMipmap(FilterMode.LINEAR, MipmapMode.NONE)

// The phone's own numbers (stage/Choreography.kt, SharedStage.kt, GlassesRenderer.kt).
private val HINGE = spring<Float>(dampingRatio = 0.7f, stiffness = 150f)
private const val STAGGER_MS = 140L
private const val FRAMING_MS = 1050
private const val ARRIVAL_MS = 520L
private const val NOD_DEGREES = 7f
private const val MAX_YAW = 160f
private const val KEY_LUX = 6f
private const val STUDIO = 2.6f
/** The phone turns the pair 0.32 degrees a pixel, on a stage 1080 of them wide and 0.256 m across. */
private const val TURN_DEGREES = 345.6f
private const val STAGE_METRES = 0.256f

// Read off the model as the phone's camera sees it at rest.
private const val BRIDGE_OPEN = 0.0285f
private const val BRIDGE_SHUT = 0.004f

private const val ENTER_MS = 700f
// The phone's frames take the pair over, and give it back, over this long.
private const val HANDOVER_MS = 400f
// What the picture shows of the stage, in metres at the pair: room for it to turn all the way round.
private const val ACROSS = 0.27f
private const val DOWN = 0.14f
// Where the phone's camera looks, in parts of the still's height (tools/glasses_stills).
private const val VIEW_Y = 0.4168f
// The widest picture drawn; a larger pair is this one, enlarged.
private const val MAX_PICTURE = 2400f
