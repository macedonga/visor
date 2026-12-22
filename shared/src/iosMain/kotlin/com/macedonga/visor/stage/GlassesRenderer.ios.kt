@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)

package com.macedonga.visor.stage

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeImageBitmap
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import com.macedonga.visor.core.design.LightFrame
import com.macedonga.visor.core.design.flashedCore
import com.macedonga.visor.core.design.stage.Model
import com.macedonga.visor.core.design.stage.STRIDE
import com.macedonga.visor.core.design.stage.Studio
import com.macedonga.visor.core.design.stage.lens
import com.macedonga.visor.core.design.stage.lookAt
import com.macedonga.visor.core.design.stage.moved
import com.macedonga.visor.core.design.stage.times
import com.macedonga.visor.core.design.stage.turned
import com.macedonga.visor.core.link.HomePose
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCObjectVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.cValue
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import platform.Foundation.NSBundle
import platform.Foundation.NSData
import platform.Foundation.NSError
import platform.Foundation.NSProcessInfo
import platform.Foundation.dataWithContentsOfFile
import platform.Metal.MTLBlendFactorOne
import platform.Metal.MTLBlendFactorOneMinusSourceAlpha
import platform.Metal.MTLBufferProtocol
import platform.Metal.MTLClearColor
import platform.Metal.MTLCommandQueueProtocol
import platform.Metal.MTLCompareFunctionLess
import platform.Metal.MTLCreateSystemDefaultDevice
import platform.Metal.MTLCullModeBack
import platform.Metal.MTLCullModeFront
import platform.Metal.MTLCullModeNone
import platform.Metal.MTLDepthStencilDescriptor
import platform.Metal.MTLDepthStencilStateProtocol
import platform.Metal.MTLDeviceProtocol
import platform.Metal.MTLIndexTypeUInt16
import platform.Metal.MTLLoadActionClear
import platform.Metal.MTLLoadActionDontCare
import platform.Metal.MTLPixelFormatBGRA8Unorm
import platform.Metal.MTLPixelFormatDepth32Float
import platform.Metal.MTLPixelFormatRGBA16Float
import platform.Metal.MTLPixelFormatRGBA8Unorm
import platform.Metal.MTLPixelFormatRGBA8Unorm_sRGB
import platform.Metal.MTLPrimitiveTypeTriangle
import platform.Metal.MTLRegion
import platform.Metal.MTLRenderCommandEncoderProtocol
import platform.Metal.MTLRenderPassDescriptor
import platform.Metal.MTLRenderPipelineDescriptor
import platform.Metal.MTLRenderPipelineStateProtocol
import platform.Metal.MTLResourceStorageModeShared
import platform.Metal.MTLSamplerAddressModeRepeat
import platform.Metal.MTLSamplerDescriptor
import platform.Metal.MTLSamplerMinMagFilterLinear
import platform.Metal.MTLSamplerMipFilterLinear
import platform.Metal.MTLSamplerStateProtocol
import platform.Metal.MTLStorageModePrivate
import platform.Metal.MTLStorageModeShared
import platform.Metal.MTLStoreActionDontCare
import platform.Metal.MTLStoreActionStore
import platform.Metal.MTLTextureDescriptor
import platform.Metal.MTLTextureProtocol
import platform.Metal.MTLTextureType2DMultisample
import platform.Metal.MTLTextureUsageRenderTarget
import platform.Metal.MTLTextureUsageShaderRead
import platform.Metal.MTLWindingCounterClockwise
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue
import platform.posix.memcpy

/**
 * The Android phone's stage (its GlassesRenderer.kt) drawn by Metal, off screen, and handed to Compose as a picture:
 * the same model, camera, lamp, studio and tone curve as there and on a computer, so the pair looks the same.
 */
actual class GlassesRenderer(private val light: LightFrame, private val pose: GlassesPose) {
    /** Counts the asks for a frame; [PairView] draws one for each it reads. */
    internal var asks by mutableIntStateOf(0)
        private set
    internal var picture by mutableStateOf<ImageBitmap?>(null)
        private set

    private var width = 0
    private var height = 0
    private var gpu: Gpu? = null
    private var broken = false
    private var destroyed = false
    private var lastSignature = FloatArray(0)
    private var drawnVariants = emptyList<String>()
    // One frame on the GPU at a time, read back off the main thread; an ask meanwhile draws once it is in.
    private var drawing = false
    private var askedMeanwhile = false

    actual var paused = false
        set(value) {
            if (field == value) return
            field = value
            if (!value) {
                lastSignature = FloatArray(0)
                invalidate()
            }
        }

    /** The pair on show is the Home's own: each frame's pose goes to [StagePose], for a computer that shows it too. */
    actual var followed = false
    private var posedAt = 0L

    actual fun invalidate() {
        if (!destroyed) asks++
    }

    internal fun resize(w: Int, h: Int) {
        // Never more pixels than the pair needs to look sharp.
        val scale = if (w > MAX_WIDTH) MAX_WIDTH.toFloat() / w else 1f
        val nw = (w * scale).roundToInt()
        val nh = (h * scale).roundToInt()
        if (nw == width && nh == height) return
        width = nw
        height = nh
        lastSignature = FloatArray(0)
        invalidate()
    }

    /** Draws a frame if the light, the pose or the size changed since the last one. */
    internal fun draw() {
        if (paused || destroyed || broken || width <= 0 || height <= 0) return
        // Told even when the frame itself is not drawn again, so a computer that starts to follow gets the pair as it stands.
        if (followed) StagePose.listener?.let { tell ->
            val now = (NSProcessInfo.processInfo.systemUptime * 1e9).toLong()
            if (now - posedAt >= POSE_NANOS) {
                posedAt = now
                // The sums the drawing makes, so the computer stands its pair as this one stands.
                tell(
                    HomePose(
                        at = now / 1_000_000, left = pose.foldLeft, right = pose.foldRight, framing = pose.framing, yaw = yaw(), pitch = pitch(),
                        roll = pose.idleRoll, x = pose.shiftX, y = pose.shiftY + pose.idleLift, slide = pose.slide, led = pose.led,
                    ),
                )
            }
        }
        if (drawing) {
            askedMeanwhile = true
            return
        }
        val core = light.flashedCore()
        val signature = floatArrayOf(
            width.toFloat(), height.toFloat(), light.level, light.flash, core[0], core[1], core[2],
            pose.foldLeft, pose.foldRight, pose.framing, yaw(), pitch(), pose.idleRoll, pose.shiftX, pose.shiftY + pose.idleLift, pose.slide,
            pose.led, pose.innerLed, pose.button,
        )
        if (pose.variants == drawnVariants && signature.size == lastSignature.size && signature.indices.all { abs(signature[it] - lastSignature[it]) < 1e-5f }) return
        val gpu = gpu ?: try {
            Gpu(MTLCreateSystemDefaultDevice() ?: error("no Metal here"), Model(readModel())).also { gpu = it }
        } catch (e: Throwable) {
            // Without Metal or the model the stage keeps its light and shows no pair.
            println("Stage: the pair is not drawn: ${e.message}")
            broken = true
            return
        }
        lastSignature = signature
        drawnVariants = pose.variants
        // The square root lifts the dim moods most, so the pair reads in every state; zero stays dark for the way in.
        val lit = sqrt(max(light.level, 0f))
        val lamp = KEY_LUX * (lit + light.flash) * EXPOSURE
        try {
            drawing = true
            gpu.draw(
                width, height, camera(), eye(), root(), folds(), pose.variants,
                lamp = floatArrayOf(core[0] * lamp, core[1] * lamp, core[2] * lamp),
                // The studio never goes fully dark, so a pair out of reach still shows its outline.
                studio = IBL * (0.18f + 0.82f * lit.coerceAtMost(1.1f)) * EXPOSURE,
                led = LED_STRENGTH * pose.led, innerLed = pose.innerLed, button = pose.button,
            ) { drawn ->
                drawing = false
                // A frame the GPU did not finish, as in the background, leaves the last picture up.
                if (drawn != null) show(drawn)
                if (askedMeanwhile) {
                    askedMeanwhile = false
                    draw()
                }
            }
        } catch (e: Throwable) {
            drawing = false
            println("Stage: the pair stopped drawing: ${e.message}")
            broken = true
        }
    }

    // The picture before the one on show, freed with the next: what Compose draws now is never freed under it.
    private var previous: ImageBitmap? = null

    /**
     * Puts [drawn] on show and frees the picture two before it. Their pixels are Skia's, out of the garbage collector's
     * sight: left to it, a few seconds of frames take gigabytes and iOS ends the app.
     */
    private fun show(drawn: ImageBitmap) {
        if (destroyed) return drawn.asSkiaBitmap().close()
        previous?.asSkiaBitmap()?.close()
        previous = picture
        picture = drawn
    }

    actual fun partOnScreen(name: String): Pair<Float, Float>? {
        val model = gpu?.model ?: return null
        val node = model.nodes.indexOfFirst { it.name == name }
        val part = (model.parts + model.marks).firstOrNull { it.node == node } ?: return null
        return project(times(times(root(), model.placed(folds())[node]), moved(part.centre[0], part.centre[1], part.centre[2])))
    }

    /** Where the camera's glass is in the view: the capture LED's box, mirrored. */
    actual fun cameraOnScreen(): Pair<Float, Float>? {
        val model = gpu?.model ?: return null
        val node = model.nodes.indexOfFirst { it.name == "led" }
        val part = model.parts.firstOrNull { it.node == node } ?: return null
        return project(times(times(root(), model.placed(folds())[node]), moved(-part.centre[0], part.centre[1], part.centre[2])))
    }

    actual fun destroy() {
        destroyed = true
        gpu = null
        picture = null
    }

    private fun yaw() = pose.yawDegrees + pose.tiltYawDegrees + pose.idleYaw + pose.gestureYaw + pose.viewYaw
    private fun pitch() = pose.pitchDegrees + pose.tiltPitchDegrees + pose.idlePitch + pose.viewPitch

    // The phone stops a hair short of the end of a fold, where its player would start over.
    private fun folds(): (String) -> Float = { name -> (if (name == "fold_l") pose.foldLeft else pose.foldRight).coerceIn(0f, 0.999f) }

    /** The pair on its spot: folded it is flatter, so it sits back and a little lower. A stage width is twice the radius the camera fits. */
    private fun root(): FloatArray {
        var root = moved(pose.shiftX + pose.slide * 2 * FIT_RADIUS, pose.shiftY + pose.idleLift - CLOSED_DROP * pose.framing, 0f)
        root = times(root, turned(pose.idleRoll, 2))
        root = times(root, turned(pitch(), 0))
        root = times(root, turned(REST_YAW + yaw(), 1))
        return times(root, moved(0f, 0f, -CLOSED_CENTRE_Z * pose.framing))
    }

    // The pair fills about nine tenths of the width; on a tall stage that is the limit, not the height.
    private fun halfHeight() = tan(FOV_DEGREES / 2 * PI.toFloat() / 180f)
    private fun halfWidth() = halfHeight() * (if (height > 0) width.toFloat() / height else STAGE_ASPECT)

    private fun eye(): FloatArray {
        val distance = FIT_RADIUS / halfWidth()
        val elevation = ELEVATION_DEGREES * PI.toFloat() / 180f
        return floatArrayOf(0f, distance * sin(elevation) + LOOK_Y, distance * cos(elevation))
    }

    private fun camera(): FloatArray = times(lens(halfWidth(), halfHeight(), 0.05f, 5f), lookAt(eye(), floatArrayOf(0f, LOOK_Y, 0f)))

    /** Where the origin of [place] lands in the view, as fractions of its width and height. */
    private fun project(place: FloatArray): Pair<Float, Float>? {
        val clip = times(camera(), place)
        val w = clip[15]
        if (w == 0f) return null
        return (clip[12] / w + 1) / 2 to (1 - clip[13] / w) / 2
    }

    private fun readModel(): ByteArray {
        val path = NSBundle.mainBundle.pathForResource("glasses", "glb") ?: error("no model in the app")
        val data = NSData.dataWithContentsOfFile(path) ?: error("the model cannot be read")
        return ByteArray(data.length.toInt()).also { bytes -> bytes.usePinned { memcpy(it.addressOf(0), data.bytes, data.length) } }
    }

    private companion object {
        // The Android phone's numbers (its GlassesRenderer.kt).
        const val FOV_DEGREES = 24f
        const val ELEVATION_DEGREES = 15f
        const val FIT_RADIUS = 0.128f
        const val LOOK_Y = -0.004f
        const val REST_YAW = -24f
        const val CLOSED_CENTRE_Z = 0.0569f
        const val CLOSED_DROP = 0.007f
        const val KEY_LUX = 6f
        const val IBL = 2.6f
        const val LED_STRENGTH = 40f
        const val MAX_WIDTH = 1290
    }
}

/** f/1, 1.56 s, ISO 100. */
private const val EXPOSURE = 1.3f

// A pose for a following computer, at most this often: Android's pace.
private const val POSE_NANOS = 15_000_000L

/** What [renderer] last drew, as large as the stage. */
@Composable
internal actual fun PairView(renderer: GlassesRenderer, modifier: Modifier) {
    LaunchedEffect(renderer) {
        snapshotFlow { renderer.asks }.collect { withFrameNanos { renderer.draw() } }
    }
    Canvas(modifier.onSizeChanged { renderer.resize(it.width, it.height) }) {
        renderer.picture?.let { drawImage(it, dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt())) }
    }
}

/** Everything Metal holds for the pair: the model's buffers and pictures, the studio, the shaders. */
private class Gpu(private val device: MTLDeviceProtocol, val model: Model) {
    private class Drawn(val part: Model.Part, val vertices: MTLBufferProtocol, val indices: MTLBufferProtocol)

    private val queue: MTLCommandQueueProtocol = device.newCommandQueue() ?: error("no command queue")
    private val opaque: MTLRenderPipelineStateProtocol
    private val blended: MTLRenderPipelineStateProtocol
    private val post: MTLRenderPipelineStateProtocol
    private val depthWrite = depth(write = true)
    private val depthRead = depth(write = false)
    private val drawn = model.parts.map(::buffers)
    private val marks = model.marks.map(::buffers)
    private val maps: List<MTLTextureProtocol?>
    private val white = picture(byteArrayOf(-1, -1, -1, -1), 1, 1, colour = false)
    private val room: MTLTextureProtocol
    private val harmonics: FloatArray
    private val mapSampler = sampler()
    private val roomSampler = sampler()
    private val led = model.nodes.indexOfFirst { it.name == "led" }
    private val innerLed = model.nodes.indexOfFirst { it.name == "inner_led" }
    private val button = model.nodes.indexOfFirst { it.name == "button" }
    private var width = 0
    private var height = 0
    private var sceneColor: MTLTextureProtocol? = null
    private var sceneDepth: MTLTextureProtocol? = null
    private var out: MTLTextureProtocol? = null
    private var bytes = ByteArray(0)
    private val uniforms = FloatArray(UNIFORMS)

    init {
        val library = memScoped {
            val error = alloc<ObjCObjectVar<NSError?>>()
            device.newLibraryWithSource(SHADERS, null, error.ptr) ?: error("shaders: ${error.value?.localizedDescription}")
        }
        fun pipeline(vertex: String, fragment: String, scene: Boolean, blend: Boolean): MTLRenderPipelineStateProtocol {
            val descriptor = MTLRenderPipelineDescriptor().apply {
                vertexFunction = library.newFunctionWithName(vertex)
                fragmentFunction = library.newFunctionWithName(fragment)
                if (scene) {
                    rasterSampleCount = SAMPLES.toULong()
                    depthAttachmentPixelFormat = MTLPixelFormatDepth32Float
                }
                colorAttachments.objectAtIndexedSubscript(0u).apply {
                    pixelFormat = if (scene) MTLPixelFormatRGBA16Float else MTLPixelFormatBGRA8Unorm
                    blendingEnabled = blend
                    sourceRGBBlendFactor = MTLBlendFactorOne
                    sourceAlphaBlendFactor = MTLBlendFactorOne
                    destinationRGBBlendFactor = MTLBlendFactorOneMinusSourceAlpha
                    destinationAlphaBlendFactor = MTLBlendFactorOneMinusSourceAlpha
                }
            }
            return memScoped {
                val error = alloc<ObjCObjectVar<NSError?>>()
                device.newRenderPipelineStateWithDescriptor(descriptor, error.ptr) ?: error("$fragment: ${error.value?.localizedDescription}")
            }
        }
        opaque = pipeline("scene_vertex", "scene_fragment", scene = true, blend = false)
        blended = pipeline("scene_vertex", "scene_fragment", scene = true, blend = true)
        post = pipeline("post_vertex", "post_fragment", scene = false, blend = false)

        // Colours are stored for the eye and read back as light; the other pictures are plain numbers.
        val colours = model.materials.map { it.baseMap }.filter { it >= 0 }.toSet()
        val used = model.materials.flatMap { listOf(it.baseMap, it.normalMap, it.ormMap) }.filter { it >= 0 }.toSet()
        maps = List(model.textures.size) { n -> if (n in used) decoded(model.images[model.textures[n]], colour = n in colours) else null }

        val radiance = Studio.radiance()
        harmonics = Studio.irradiance(radiance)
        room = studio(radiance)
        mipmaps(maps.filterNotNull() + room)
    }

    /**
     * Draws one frame and hands its picture to [done] on the main queue once the GPU has it: rows from the top, colours
     * with their alpha multiplied in; null when the GPU did not finish it. The next frame waits for [done].
     */
    fun draw(
        w: Int, h: Int, camera: FloatArray, eye: FloatArray, root: FloatArray, folds: (String) -> Float, variants: List<String>,
        lamp: FloatArray, studio: Float, led: Float, innerLed: Float, button: Float, done: (ImageBitmap?) -> Unit,
    ) {
        size(w, h)
        val nodes = model.placed(folds)
        val commands = queue.commandBuffer() ?: error("no command buffer")

        val scenePass = MTLRenderPassDescriptor().apply {
            colorAttachments.objectAtIndexedSubscript(0u).apply {
                texture = sceneColor
                loadAction = MTLLoadActionClear
                storeAction = MTLStoreActionStore
                clearColor = cValue<MTLClearColor> { red = 0.0; green = 0.0; blue = 0.0; alpha = 0.0 }
            }
            depthAttachment.apply {
                texture = sceneDepth
                loadAction = MTLLoadActionClear
                storeAction = MTLStoreActionDontCare
                clearDepth = 1.0
            }
        }
        val scene = commands.renderCommandEncoderWithDescriptor(scenePass) ?: error("no scene pass")
        scene.setFrontFacingWinding(MTLWindingCounterClockwise)
        scene.setFragmentSamplerState(mapSampler, 0u)
        scene.setFragmentSamplerState(roomSampler, 1u)
        scene.setFragmentTexture(room, 3u)

        camera.copyInto(uniforms, CAMERA)
        eye.copyInto(uniforms, EYE)
        uniforms[SURFACE + 3] = studio
        harmonics.forEachIndexed { i, v -> uniforms[HARMONICS + i / 3 * 4 + i % 3] = v }
        lamp.copyInto(uniforms, LAMP)
        LAMP_FROM.copyInto(uniforms, LAMP_FROM_AT)
        uniforms[LAMP_DISC] = cos(LAMP_RADIUS)
        uniforms[LAMP_DISC + 1] = sin(LAMP_RADIUS)
        // Small lights at the marks, so the frame around them catches their colour.
        val lit = listOf(Triple(innerLed, INNER_LED_COLOR, INNER_LED_LUMENS) to this.innerLed, Triple(button, BUTTON_COLOR, BUTTON_LUMENS) to this.button)
        lit.forEachIndexed { i, (mark, node) ->
            val (level, colour, lumens) = mark
            val part = model.marks.firstOrNull { it.node == node }
            val at = if (part != null) times(times(root, nodes[node]), moved(part.centre[0], part.centre[1], part.centre[2])) else null
            uniforms[MARK_AT + i * 4] = at?.get(12) ?: 0f
            uniforms[MARK_AT + i * 4 + 1] = at?.get(13) ?: 0f
            uniforms[MARK_AT + i * 4 + 2] = at?.get(14) ?: 0f
            uniforms[MARK_AT + i * 4 + 3] = MARK_FALLOFF
            // Lumens all round, as light a square metre gets at a metre.
            val strength = if (at != null) lumens * level / (4 * PI.toFloat()) * EXPOSURE else 0f
            for (c in 0 until 3) uniforms[MARK_LIGHT + i * 4 + c] = colour[c] * strength
        }

        // What hides first, then what shows through, as Filament orders them.
        for (blend in listOf(false, true)) {
            scene.setRenderPipelineState(if (blend) blended else opaque)
            scene.setDepthStencilState(if (blend) depthRead else depthWrite)
            for (item in drawn) {
                val material = model.materialOf(item.part, variants)
                if (material.blend != blend) continue
                times(root, nodes[item.part.node]).copyInto(uniforms, PLACE)
                material.base.copyInto(uniforms, BASE)
                // Lenses a little rough, so the lamp's disc has no hard edge on them.
                uniforms[SURFACE] = if (material.name.startsWith("lens")) LENS_ROUGHNESS else material.roughness
                uniforms[SURFACE + 1] = material.metallic
                uniforms[SURFACE + 2] = if (blend) 1f else 0f
                val glow = if (item.part.node == this.led) led else 0f
                for (c in 0 until 3) uniforms[GLOW + c] = glow
                uniforms[HAS] = bind(scene, 0u, material.baseMap)
                uniforms[HAS + 1] = bind(scene, 1u, material.normalMap)
                uniforms[HAS + 2] = bind(scene, 2u, material.ormMap)
                if (material.bothSides && blend) {
                    // A lens shows its far side through its near one: the far side first, as Filament draws it.
                    scene.setCullMode(MTLCullModeFront)
                    scene.draw(item)
                }
                scene.setCullMode(if (material.bothSides && !blend) MTLCullModeNone else MTLCullModeBack)
                scene.draw(item)
            }
            if (!blend) for (item in marks) {
                // A mark is drawn only while it is lit.
                val (level, colour, strength) = when (item.part.node) {
                    this.innerLed -> Triple(innerLed, INNER_LED_COLOR, INNER_LED_STRENGTH)
                    this.button -> Triple(button, BUTTON_COLOR, BUTTON_STRENGTH)
                    else -> continue
                }
                if (level <= 0f) continue
                val material = model.materialOf(item.part, variants)
                times(root, nodes[item.part.node]).copyInto(uniforms, PLACE)
                material.base.copyInto(uniforms, BASE)
                uniforms[SURFACE] = material.roughness
                uniforms[SURFACE + 1] = material.metallic
                uniforms[SURFACE + 2] = 0f
                for (c in 0 until 3) uniforms[GLOW + c] = colour[c] * strength * level
                for (slot in 0 until 3) uniforms[HAS + slot] = bind(scene, slot.toULong(), -1)
                scene.setCullMode(MTLCullModeBack)
                scene.draw(item)
            }
        }
        scene.endEncoding()

        // Every sample through the tone curve, then their mean: edges stay clean next to a highlight.
        val postPass = MTLRenderPassDescriptor().apply {
            colorAttachments.objectAtIndexedSubscript(0u).apply {
                texture = out
                loadAction = MTLLoadActionDontCare
                storeAction = MTLStoreActionStore
            }
        }
        val finish = commands.renderCommandEncoderWithDescriptor(postPass) ?: error("no finishing pass")
        finish.setRenderPipelineState(post)
        finish.setFragmentTexture(sceneColor, 0u)
        finish.drawPrimitives(MTLPrimitiveTypeTriangle, 0u, 3u)
        finish.endEncoding()
        val target = out!!
        val pixels = bytes
        // Read back on Metal's own thread once the frame is done, not on the main one while it waits for the GPU.
        commands.addCompletedHandler { buffer ->
            val drawn = if (buffer?.error != null) null else {
                pixels.usePinned { target.getBytes(it.addressOf(0), (w * 4).toULong(), region(w, h), 0u) }
                // A picture of its own: Skia copies what it is given here, so the next frame may be read into the same place.
                val picture = Bitmap()
                picture.installPixels(ImageInfo(w, h, ColorType.BGRA_8888, ColorAlphaType.PREMUL), pixels, w * 4)
                // Never written again, so Compose draws these pixels and not a copy of them.
                picture.setImmutable()
                picture.asComposeImageBitmap()
            }
            dispatch_async(dispatch_get_main_queue()) { done(drawn) }
        }
        commands.commit()
    }

    private fun MTLRenderCommandEncoderProtocol.draw(item: Drawn) {
        uniforms.usePinned {
            setVertexBytes(it.addressOf(0), (UNIFORMS * 4).toULong(), 1u)
            setFragmentBytes(it.addressOf(0), (UNIFORMS * 4).toULong(), 1u)
        }
        setVertexBuffer(item.vertices, 0u, 0u)
        drawIndexedPrimitives(MTLPrimitiveTypeTriangle, item.part.indices.size.toULong(), MTLIndexTypeUInt16, item.indices, 0u)
    }

    /** The picture [texture] in [slot], or plain white where the material has none: 1 or 0 for the shader. */
    private fun bind(encoder: MTLRenderCommandEncoderProtocol, slot: ULong, texture: Int): Float {
        val map = if (texture >= 0) maps[texture] else null
        encoder.setFragmentTexture(map ?: white, slot)
        return if (map != null) 1f else 0f
    }

    private fun size(w: Int, h: Int) {
        if (w == width && h == height) return
        width = w
        height = h
        fun target(format: ULong, samples: Int, shared: Boolean) = device.newTextureWithDescriptor(
            MTLTextureDescriptor.texture2DDescriptorWithPixelFormat(format, w.toULong(), h.toULong(), false).apply {
                if (samples > 1) {
                    textureType = MTLTextureType2DMultisample
                    sampleCount = samples.toULong()
                }
                usage = MTLTextureUsageRenderTarget or MTLTextureUsageShaderRead
                storageMode = if (shared) MTLStorageModeShared else MTLStorageModePrivate
            },
        ) ?: error("no place to draw the pair")
        sceneColor = target(MTLPixelFormatRGBA16Float, SAMPLES, shared = false)
        sceneDepth = target(MTLPixelFormatDepth32Float, SAMPLES, shared = false)
        out = target(MTLPixelFormatBGRA8Unorm, 1, shared = true)
        bytes = ByteArray(w * h * 4)
    }

    private fun buffers(part: Model.Part): Drawn {
        val vertices = part.vertices.usePinned { device.newBufferWithBytes(it.addressOf(0), (part.vertices.size * 4).toULong(), MTLResourceStorageModeShared) }
        val indices = part.indices.usePinned { device.newBufferWithBytes(it.addressOf(0), (part.indices.size * 2).toULong(), MTLResourceStorageModeShared) }
        return Drawn(part, vertices ?: error("no room for the model"), indices ?: error("no room for the model"))
    }

    private fun depth(write: Boolean): MTLDepthStencilStateProtocol = device.newDepthStencilStateWithDescriptor(
        MTLDepthStencilDescriptor().apply {
            depthCompareFunction = MTLCompareFunctionLess
            depthWriteEnabled = write
        },
    ) ?: error("no depth test")

    private fun sampler(): MTLSamplerStateProtocol = device.newSamplerStateWithDescriptor(
        MTLSamplerDescriptor().apply {
            minFilter = MTLSamplerMinMagFilterLinear
            magFilter = MTLSamplerMinMagFilterLinear
            mipFilter = MTLSamplerMipFilterLinear
            sAddressMode = MTLSamplerAddressModeRepeat
            tAddressMode = MTLSamplerAddressModeRepeat
        },
    ) ?: error("no sampler")

    /** One of the model's pictures as a texture, its first row at the top as glTF counts. */
    private fun decoded(encoded: ByteArray, colour: Boolean): MTLTextureProtocol {
        val image = Image.makeFromEncoded(encoded)
        try {
            val info = ImageInfo(image.width, image.height, ColorType.RGBA_8888, ColorAlphaType.UNPREMUL)
            val bitmap = Bitmap()
            try {
                bitmap.allocPixels(info)
                image.readPixels(bitmap)
                val pixels = bitmap.readPixels(info, info.minRowBytes, 0, 0) ?: ByteArray(info.minRowBytes * image.height)
                return picture(pixels, image.width, image.height, colour, mipmapped = true)
            } finally {
                bitmap.close()
            }
        } finally {
            image.close()
        }
    }

    private fun picture(pixels: ByteArray, w: Int, h: Int, colour: Boolean, mipmapped: Boolean = false): MTLTextureProtocol {
        val format = if (colour) MTLPixelFormatRGBA8Unorm_sRGB else MTLPixelFormatRGBA8Unorm
        val descriptor = MTLTextureDescriptor.texture2DDescriptorWithPixelFormat(format, w.toULong(), h.toULong(), mipmapped).apply {
            usage = MTLTextureUsageShaderRead or MTLTextureUsageRenderTarget
        }
        val texture = device.newTextureWithDescriptor(descriptor) ?: error("no room for a picture")
        pixels.usePinned { texture.replaceRegion(region(w, h), 0u, it.addressOf(0), (w * 4).toULong()) }
        return texture
    }

    /** The studio's light as a cube the shader reads by roughness. */
    private fun studio(radiance: FloatArray): MTLTextureProtocol {
        val side = Studio.SIZE
        val descriptor = MTLTextureDescriptor.textureCubeDescriptorWithPixelFormat(MTLPixelFormatRGBA16Float, side.toULong(), true).apply {
            usage = MTLTextureUsageShaderRead or MTLTextureUsageRenderTarget
        }
        val texture = device.newTextureWithDescriptor(descriptor) ?: error("no room for the studio")
        val face = ShortArray(side * side * 4)
        for (n in 0 until 6) {
            for (i in 0 until side * side) {
                for (c in 0 until 3) face[i * 4 + c] = half(radiance[(n * side * side + i) * 3 + c])
                face[i * 4 + 3] = half(1f)
            }
            face.usePinned { texture.replaceRegion(region(side, side), 0u, n.toULong(), it.addressOf(0), (side * 8).toULong(), (side * side * 8).toULong()) }
        }
        return texture
    }

    private fun mipmaps(textures: List<MTLTextureProtocol>) {
        val commands = queue.commandBuffer() ?: return
        val blit = commands.blitCommandEncoder() ?: return
        textures.filter { it.mipmapLevelCount > 1u }.forEach(blit::generateMipmapsForTexture)
        blit.endEncoding()
        // Not waited for: the frames go on the same queue after it, and Metal runs them in order.
        commands.commit()
    }

    private fun region(w: Int, h: Int) = cValue<MTLRegion> {
        origin.x = 0u
        origin.y = 0u
        origin.z = 0u
        size.width = w.toULong()
        size.height = h.toULong()
        size.depth = 1u
    }

    /** A float as the sixteen bits Metal's half-float pictures keep. */
    private fun half(value: Float): Short {
        val bits = value.toRawBits()
        val sign = (bits ushr 16) and 0x8000
        val exponent = ((bits ushr 23) and 0xFF) - 127 + 15
        return when {
            exponent <= 0 -> sign
            exponent >= 31 -> sign or 0x7C00
            else -> sign or (exponent shl 10) or ((bits and 0x7FFFFF) ushr 13)
        }.toShort()
    }

    private companion object {
        /** Samples a pixel, as on the Android phone. */
        const val SAMPLES = 4
        const val LENS_ROUGHNESS = 0.22f
        // The lamp: where its light comes from, and how wide its disc is, in radians. Filament lights with one sun,
        // the brighter of the two the Android phone sets up, so the fill is not drawn there and not here.
        val LAMP_FROM = floatArrayOf(0.25f, 1f, 0.45f).let { v -> sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2]).let { l -> FloatArray(3) { v[it] / l } } }
        const val LAMP_RADIUS = 14f * PI.toFloat() / 180f
        val INNER_LED_COLOR = floatArrayOf(0.12f, 0.42f, 1f)
        val BUTTON_COLOR = floatArrayOf(0.82f, 0.88f, 1f)
        const val INNER_LED_STRENGTH = 60f
        const val BUTTON_STRENGTH = 14f
        const val INNER_LED_LUMENS = 0.02f
        const val BUTTON_LUMENS = 0.012f
        const val MARK_FALLOFF = 0.035f

        // Where each number sits in the block the shaders read, in floats: the struct Scene below.
        const val PLACE = 0
        const val CAMERA = 16
        const val EYE = 32
        const val BASE = 36
        const val SURFACE = 40
        const val HAS = 44
        const val GLOW = 48
        const val HARMONICS = 52
        const val LAMP = 68
        const val LAMP_FROM_AT = 72
        const val LAMP_DISC = 76
        const val MARK_AT = 80
        const val MARK_LIGHT = 88
        const val UNIFORMS = 96

        // Filament's lit model as the Android phone runs it, as on a computer (desktop stage/Renderer.kt): GGX with
        // the fast visibility term, the studio by roughness, two bands of irradiance, the sun as a disc. Then every
        // sample through the Khronos PBR Neutral curve, Filament's tone mapper, and the screen's own encoding.
        const val SHADERS = """
#include <metal_stdlib>
using namespace metal;

struct Vertex {
    packed_float3 place;
    packed_float3 normal;
    packed_float2 map;
    packed_float4 tangent;
};

struct Scene {
    float4x4 place;
    float4x4 camera;
    float4 eye;
    float4 base;
    float4 surface;
    float4 has;
    float4 glow;
    float4 harmonics[4];
    float4 lamp;
    float4 lampFrom;
    float4 lampDisc;
    float4 markAt[2];
    float4 markLight[2];
};

struct Seen {
    float4 position [[position]];
    float3 place;
    float3 normal;
    float4 tangent;
    float2 map;
};

vertex Seen scene_vertex(uint n [[vertex_id]], const device Vertex* vertices [[buffer(0)]], constant Scene& u [[buffer(1)]]) {
    Vertex v = vertices[n];
    float4 world = u.place * float4(float3(v.place), 1.0);
    float3x3 turn = float3x3(u.place[0].xyz, u.place[1].xyz, u.place[2].xyz);
    float4 tangent = float4(v.tangent);
    Seen seen;
    seen.place = world.xyz;
    seen.normal = turn * float3(v.normal);
    seen.tangent = float4(turn * tangent.xyz, tangent.w);
    seen.map = float2(v.map);
    seen.position = u.camera * world;
    // The camera is OpenGL's: Metal keeps depth from 0 to 1.
    seen.position.z = (seen.position.z + seen.position.w) * 0.5;
    return seen;
}

static float2 bounce(float roughness, float NoV) {
    const float4 c0 = float4(-1.0, -0.0275, -0.572, 0.022);
    const float4 c1 = float4(1.0, 0.0425, 1.04, -0.04);
    float4 r = roughness * c0 + c1;
    float a004 = min(r.x * r.x, exp2(-9.28 * NoV)) * r.x + r.y;
    return float2(-1.04, 1.04) * a004 + r.zw;
}

fragment float4 scene_fragment(
    Seen in [[stage_in]], bool front [[front_facing]], constant Scene& u [[buffer(1)]],
    texture2d<float> baseMap [[texture(0)]], texture2d<float> normalMap [[texture(1)]], texture2d<float> ormMap [[texture(2)]],
    texturecube<float> room [[texture(3)]], sampler maps [[sampler(0)]], sampler rooms [[sampler(1)]]
) {
    const float PI = 3.14159265359;
    float4 base = u.base;
    if (u.has.x > 0.5) base *= baseMap.sample(maps, in.map);
    float3 n = normalize(in.normal);
    if (!front) n = -n;
    if (u.has.y > 0.5) {
        float3 t = normalize(in.tangent.xyz - n * dot(n, in.tangent.xyz));
        float3 b = cross(n, t) * in.tangent.w;
        float3 m = normalMap.sample(maps, in.map).xyz * 2.0 - 1.0;
        n = normalize(t * m.x + b * m.y + n * m.z);
    }
    float rough = u.surface.x;
    float metal = u.surface.y;
    float shade = 1.0;
    if (u.has.z > 0.5) {
        float3 orm = ormMap.sample(maps, in.map).rgb;
        shade = orm.r;
        rough *= orm.g;
        metal *= orm.b;
    }
    rough = clamp(rough, 0.089, 1.0);
    float a = rough * rough;
    float3 v = normalize(u.eye.xyz - in.place);
    float NoV = max(dot(n, v), 1e-4);
    float3 matte = base.rgb * (1.0 - metal);
    float3 f0 = mix(float3(0.04), base.rgb, metal);
    float3 r = reflect(-v, n);

    float2 ab = bounce(rough, NoV);
    float3 E = f0 * ab.x + ab.y;
    float3 more = 1.0 + f0 * (1.0 / (ab.x + ab.y) - 1.0);
    float3 mirrored = room.sample(rooms, mix(r, n, a * a), level(6.0 * rough * (2.0 - rough))).rgb;
    float3 around = max(u.harmonics[0].xyz + u.harmonics[1].xyz * n.y + u.harmonics[2].xyz * n.z + u.harmonics[3].xyz * n.x, 0.0);
    float3 color = (matte * around * (1.0 - E) * shade + E * mirrored * more) * u.surface.w;

    float3 from = u.lampFrom.xyz;
    float LoR = dot(from, r);
    float3 s = r - LoR * from;
    float3 l = LoR < u.lampDisc.x ? normalize(from * u.lampDisc.x + normalize(s) * u.lampDisc.y) : r;
    float NoL = clamp(dot(n, l), 0.0, 1.0);
    float3 h = normalize(v + l);
    float NoH = clamp(dot(n, h), 0.0, 1.0);
    float LoH = clamp(dot(l, h), 0.0, 1.0);
    float k = NoH * NoH * (a * a - 1.0) + 1.0;
    float D = a * a / (PI * k * k);
    float V = 0.5 / mix(2.0 * NoL * NoV, NoL + NoV, a);
    float f = pow(1.0 - LoH, 5.0);
    float3 F = f + f0 * (1.0 - f);
    color += (matte / PI + D * V * F * more) * u.lamp.xyz * NoL;

    for (int i = 0; i < 2; i++) {
        float3 to = u.markAt[i].xyz - in.place;
        float d2 = max(dot(to, to), 1e-6);
        float reach = d2 / (u.markAt[i].w * u.markAt[i].w);
        float window = clamp(1.0 - reach * reach, 0.0, 1.0);
        color += matte / PI * u.markLight[i].xyz * (window * window / d2) * clamp(dot(n, to / sqrt(d2)), 0.0, 1.0);
    }

    float alpha = mix(1.0, base.a, u.surface.z);
    return float4((color + u.glow.xyz) * alpha, alpha);
}

struct Flat {
    float4 position [[position]];
};

vertex Flat post_vertex(uint n [[vertex_id]]) {
    float2 corner = float2((n << 1) & 2, n & 2);
    Flat flat;
    flat.position = float4(corner * 2.0 - 1.0, 0.0, 1.0);
    return flat;
}

static float3 neutral(float3 color) {
    const float start = 0.8 - 0.04;
    const float desaturation = 0.15;
    float x = min(color.r, min(color.g, color.b));
    float offset = x < 0.08 ? x - 6.25 * x * x : 0.04;
    color -= offset;
    float peak = max(color.r, max(color.g, color.b));
    if (peak < start) return color;
    float d = 1.0 - start;
    float newPeak = 1.0 - d * d / (peak + d - start);
    color *= newPeak / peak;
    float g = 1.0 - 1.0 / (desaturation * (peak - newPeak) + 1.0);
    return mix(color, float3(newPeak), g);
}

fragment float4 post_fragment(Flat in [[stage_in]], texture2d_ms<float> scene [[texture(0)]]) {
    uint2 at = uint2(in.position.xy);
    uint count = scene.get_num_samples();
    float3 sum = float3(0.0);
    float alpha = 0.0;
    for (uint i = 0; i < count; i++) {
        float4 s = scene.read(at, i);
        if (s.a > 0.0) {
            sum += clamp(neutral(s.rgb / s.a), 0.0, 1.0) * s.a;
            alpha += s.a;
        }
    }
    sum /= float(count);
    alpha = clamp(alpha / float(count), 0.0, 1.0);
    float3 shown = alpha > 0.0 ? sum / alpha : float3(0.0);
    shown = mix(shown * 12.92, 1.055 * pow(shown, float3(1.0 / 2.4)) - 0.055, step(0.0031308, shown));
    return float4(shown * alpha, alpha);
}
"""
    }
}
