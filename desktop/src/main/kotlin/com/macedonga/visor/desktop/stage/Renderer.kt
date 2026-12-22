package com.macedonga.visor.desktop.stage

import com.macedonga.visor.core.design.stage.Model
import com.macedonga.visor.core.design.stage.STRIDE
import com.macedonga.visor.core.design.stage.Studio
import com.macedonga.visor.core.design.stage.lens
import com.macedonga.visor.core.design.stage.lookAt
import com.macedonga.visor.core.design.stage.moved
import com.macedonga.visor.core.design.stage.times
import com.macedonga.visor.core.design.stage.turned
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import org.lwjgl.BufferUtils
import org.lwjgl.glfw.GLFW
import org.lwjgl.opengl.CGL
import org.lwjgl.opengl.GL
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tan
import org.lwjgl.opengl.GL33C as G

/** One picture of the pair to draw: how large, how it stands, which look, and the light on it. */
internal class Frame(
    val width: Int, val height: Int,
    /** Metres seen across and down, at the pair. */
    val across: Float, val down: Float,
    val variants: List<String>,
    /** Each temple, 0 open to 1 folded, and how far the framing has followed. */
    val left: Float, val right: Float, val framing: Float,
    /** Degrees about its rest: the turn, the lean and the roll. Then metres off its spot, and stage widths out of the light. */
    val yaw: Float, val pitch: Float, val roll: Float, val x: Float, val y: Float, val slide: Float,
    /** The capture light, 0 to 1. */
    val led: Float,
    /** The lamp's lux and colour, and how bright the studio is. */
    val lamp: Float, val core: FloatArray, val studio: Float,
    /** How much of the picture is shown, once drawn: the pair fading in, or sliding out of sight. */
    val alpha: Float = 1f,
) {
    private val numbers = floatArrayOf(across, down, left, right, framing, yaw, pitch, roll, x, y, slide, led, lamp, core[0], core[1], core[2], studio, alpha)

    fun same(other: Frame?): Boolean =
        other != null && width == other.width && height == other.height && variants == other.variants &&
            numbers.indices.all { abs(numbers[it] - other.numbers[it]) < 1e-5f }
}

/** An OpenGL context of its own, off screen, current on the thread that makes it. */
internal class Context : AutoCloseable {
    private var window = 0L
    private var apple = 0L

    init {
        if ("mac" in System.getProperty("os.name").lowercase()) {
            // No window: on a Mac one may only be made on the first thread, which the app's own windows have.
            val format = BufferUtils.createPointerBuffer(1)
            val wanted = intArrayOf(CGL.kCGLPFAOpenGLProfile, CGL.kCGLOGLPVersion_3_2_Core, CGL.kCGLPFAColorSize, 24, CGL.kCGLPFAAllowOfflineRenderers, 0)
            check(CGL.CGLChoosePixelFormat(wanted, format, IntArray(1)) == 0 && format[0] != 0L) { "no OpenGL here" }
            val made = BufferUtils.createPointerBuffer(1)
            val result = CGL.CGLCreateContext(format[0], 0L, made)
            CGL.CGLDestroyPixelFormat(format[0])
            check(result == 0 && made[0] != 0L) { "no OpenGL context" }
            apple = made[0]
            CGL.CGLSetCurrentContext(apple)
        } else {
            check(GLFW.glfwInit()) { "no window system for OpenGL" }
            GLFW.glfwDefaultWindowHints()
            GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE, GLFW.GLFW_FALSE)
            GLFW.glfwWindowHint(GLFW.GLFW_FOCUSED, GLFW.GLFW_FALSE)
            GLFW.glfwWindowHint(GLFW.GLFW_FOCUS_ON_SHOW, GLFW.GLFW_FALSE)
            GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MAJOR, 3)
            GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MINOR, 3)
            GLFW.glfwWindowHint(GLFW.GLFW_OPENGL_PROFILE, GLFW.GLFW_OPENGL_CORE_PROFILE)
            GLFW.glfwWindowHint(GLFW.GLFW_OPENGL_FORWARD_COMPAT, GLFW.GLFW_TRUE)
            window = GLFW.glfwCreateWindow(16, 16, "Visor", 0L, 0L)
            check(window != 0L) { "no OpenGL 3.3 here" }
            GLFW.glfwMakeContextCurrent(window)
        }
        GL.createCapabilities()
    }

    override fun close() {
        if (apple != 0L) {
            CGL.CGLSetCurrentContext(0L)
            CGL.CGLDestroyContext(apple)
        }
        if (window != 0L) GLFW.glfwDestroyWindow(window)
    }
}

/**
 * The phone's stage (its stage/GlassesRenderer.kt), drawn by OpenGL: the same model, camera, lamp, studio and tone
 * curve, so the pair looks here as it does there. Everything happens on the thread that holds the [Context].
 */
internal class Renderer(private val model: Model) {
    private class Drawn(val part: Model.Part, val vao: Int, val count: Int)

    private val scene = program(SCENE_VERTEX, SCENE_FRAGMENT)
    private val post = program(POST_VERTEX, POST_FRAGMENT)
    private val places = HashMap<String, Int>()
    private val drawn: List<Drawn>
    private val maps: IntArray
    private val studio: Int
    private val harmonics: FloatArray
    private val blank = G.glGenVertexArrays()
    private val samples = minOf(SAMPLES, G.glGetInteger(G.GL_MAX_SAMPLES), G.glGetInteger(G.GL_MAX_COLOR_TEXTURE_SAMPLES)).coerceAtLeast(1)
    private var width = 0
    private var height = 0
    private var sceneBuffer = 0
    private var sceneColor = 0
    private var sceneDepth = 0
    private var outBuffer = 0
    private var outColor = 0
    private var pixels: ByteBuffer = BufferUtils.createByteBuffer(4)
    private var bytes = ByteArray(4)
    private val led = model.nodes.indexOfFirst { it.name == "led" }

    init {
        drawn = model.parts.map { part ->
            val vao = G.glGenVertexArrays()
            G.glBindVertexArray(vao)
            G.glBindBuffer(G.GL_ARRAY_BUFFER, G.glGenBuffers())
            G.glBufferData(G.GL_ARRAY_BUFFER, part.vertices, G.GL_STATIC_DRAW)
            G.glBindBuffer(G.GL_ELEMENT_ARRAY_BUFFER, G.glGenBuffers())
            G.glBufferData(G.GL_ELEMENT_ARRAY_BUFFER, part.indices, G.GL_STATIC_DRAW)
            var at = 0L
            for ((slot, size) in intArrayOf(3, 3, 2, 4).withIndex()) {
                G.glEnableVertexAttribArray(slot)
                G.glVertexAttribPointer(slot, size, G.GL_FLOAT, false, STRIDE * 4, at)
                at += size * 4
            }
            Drawn(part, vao, part.indices.size)
        }
        G.glBindVertexArray(0)
        // Colours are stored for the eye and read back as light; the other pictures are plain numbers.
        val colours = model.materials.map { it.baseMap }.filter { it >= 0 }.toSet()
        val used = model.materials.flatMap { listOf(it.baseMap, it.normalMap, it.ormMap) }.filter { it >= 0 }.toSet()
        maps = IntArray(model.textures.size) { n -> if (n in used) picture(model.images[model.textures[n]], colour = n in colours) else 0 }
        val light = Studio.radiance()
        harmonics = Studio.irradiance(light)
        studio = G.glGenTextures()
        G.glBindTexture(G.GL_TEXTURE_CUBE_MAP, studio)
        val face = Studio.SIZE * Studio.SIZE * 3
        for (n in 0 until 6) {
            G.glTexImage2D(G.GL_TEXTURE_CUBE_MAP_POSITIVE_X + n, 0, G.GL_RGB16F, Studio.SIZE, Studio.SIZE, 0, G.GL_RGB, G.GL_FLOAT, light.copyOfRange(n * face, (n + 1) * face))
        }
        G.glGenerateMipmap(G.GL_TEXTURE_CUBE_MAP)
        G.glTexParameteri(G.GL_TEXTURE_CUBE_MAP, G.GL_TEXTURE_MIN_FILTER, G.GL_LINEAR_MIPMAP_LINEAR)
        G.glTexParameteri(G.GL_TEXTURE_CUBE_MAP, G.GL_TEXTURE_MAG_FILTER, G.GL_LINEAR)
        G.glEnable(G.GL_TEXTURE_CUBE_MAP_SEAMLESS)
        G.glPixelStorei(G.GL_PACK_ALIGNMENT, 1)
    }

    /** Draws [frame] and hands its picture over: straight rows from the top, colours with their alpha multiplied in. */
    fun draw(frame: Frame): Image {
        size(frame.width, frame.height)
        G.glBindFramebuffer(G.GL_FRAMEBUFFER, sceneBuffer)
        G.glViewport(0, 0, width, height)
        G.glClearColor(0f, 0f, 0f, 0f)
        G.glDepthMask(true)
        G.glClear(G.GL_COLOR_BUFFER_BIT or G.GL_DEPTH_BUFFER_BIT)
        G.glEnable(G.GL_DEPTH_TEST)
        G.glEnable(G.GL_MULTISAMPLE)

        // The phone's camera: its lens and height, at the distance its own stage puts it.
        val distance = (FIT_RADIUS / (tan(Math.toRadians(FOV_DEGREES / 2)) * STAGE_ASPECT)).toFloat()
        val elevation = Math.toRadians(ELEVATION_DEGREES)
        val eye = floatArrayOf(0f, distance * sin(elevation).toFloat() + LOOK_Y, distance * cos(elevation).toFloat())
        val view = lookAt(eye, floatArrayOf(0f, LOOK_Y, 0f))
        val camera = times(lens(frame.across / 2 / distance, frame.down / 2 / distance, 0.05f, 5f), view)

        // The pair on its spot, as the phone places it: folded it is flatter and sits back and a little lower.
        var root = moved(frame.x + frame.slide * 2 * FIT_RADIUS.toFloat(), frame.y - CLOSED_DROP * frame.framing, 0f)
        root = times(root, turned(frame.roll, 2))
        root = times(root, turned(frame.pitch, 0))
        root = times(root, turned(REST_YAW + frame.yaw, 1))
        root = times(root, moved(0f, 0f, -CLOSED_CENTRE_Z * frame.framing))
        // The phone stops a hair short of the end of a fold, where its player would start over.
        val nodes = model.placed { name -> (if (name == "fold_l") frame.left else frame.right).coerceIn(0f, 0.999f) }

        G.glUseProgram(scene)
        G.glUniformMatrix4fv(at(scene, "uCamera"), false, camera)
        G.glUniform3f(at(scene, "uEye"), eye[0], eye[1], eye[2])
        G.glUniform1f(at(scene, "uStudio"), frame.studio * EXPOSURE)
        G.glUniform3fv(at(scene, "uHarmonics"), harmonics)
        val lamp = frame.lamp * EXPOSURE
        G.glUniform3f(at(scene, "uLamp"), frame.core[0] * lamp, frame.core[1] * lamp, frame.core[2] * lamp)
        G.glUniform3f(at(scene, "uLampFrom"), LAMP_FROM[0], LAMP_FROM[1], LAMP_FROM[2])
        G.glUniform2f(at(scene, "uLampDisc"), cos(Math.toRadians(LAMP_RADIUS)).toFloat(), sin(Math.toRadians(LAMP_RADIUS)).toFloat())
        G.glActiveTexture(G.GL_TEXTURE3)
        G.glBindTexture(G.GL_TEXTURE_CUBE_MAP, studio)
        G.glUniform1i(at(scene, "uRoom"), 3)
        for (name in listOf("uBaseMap", "uNormalMap", "uOrmMap").withIndex()) G.glUniform1i(at(scene, name.value), name.index)

        // What hides first, then what shows through, as Filament orders them.
        for (blended in listOf(false, true)) {
            if (blended) {
                G.glEnable(G.GL_BLEND)
                G.glBlendFunc(G.GL_ONE, G.GL_ONE_MINUS_SRC_ALPHA)
                G.glDepthMask(false)
            } else {
                G.glDisable(G.GL_BLEND)
            }
            for (item in drawn) {
                val material = model.materialOf(item.part, frame.variants)
                if (material.blend != blended) continue
                G.glEnable(G.GL_CULL_FACE)
                if (material.bothSides && !blended) G.glDisable(G.GL_CULL_FACE)
                G.glUniformMatrix4fv(at(scene, "uPlace"), false, times(root, nodes[item.part.node]))
                G.glUniform4fv(at(scene, "uBase"), material.base)
                // Lenses a little rough, so the lamp's disc has no hard edge on them.
                G.glUniform1f(at(scene, "uRoughness"), if (material.name.startsWith("lens")) LENS_ROUGHNESS else material.roughness)
                G.glUniform1f(at(scene, "uMetallic"), material.metallic)
                G.glUniform1f(at(scene, "uGlow"), if (item.part.node == led) LED_STRENGTH * frame.led else 0f)
                G.glUniform1f(at(scene, "uFade"), if (blended) 1f else 0f)
                G.glUniform3i(at(scene, "uHas"), bind(0, material.baseMap), bind(1, material.normalMap), bind(2, material.ormMap))
                G.glBindVertexArray(item.vao)
                if (material.bothSides && blended) {
                    // A lens shows its far side through its near one: the far side first, as Filament draws it.
                    G.glCullFace(G.GL_FRONT)
                    G.glDrawElements(G.GL_TRIANGLES, item.count, G.GL_UNSIGNED_SHORT, 0L)
                    G.glCullFace(G.GL_BACK)
                }
                G.glDrawElements(G.GL_TRIANGLES, item.count, G.GL_UNSIGNED_SHORT, 0L)
            }
        }
        G.glDepthMask(true)
        G.glDisable(G.GL_BLEND)
        G.glDisable(G.GL_CULL_FACE)
        G.glDisable(G.GL_DEPTH_TEST)

        // Every sample through the tone curve, then their mean: edges stay clean next to a highlight.
        G.glBindFramebuffer(G.GL_FRAMEBUFFER, outBuffer)
        G.glUseProgram(post)
        G.glActiveTexture(G.GL_TEXTURE0)
        G.glBindTexture(G.GL_TEXTURE_2D_MULTISAMPLE, sceneColor)
        G.glUniform1i(at(post, "uScene"), 0)
        G.glUniform1i(at(post, "uSamples"), samples)
        G.glUniform1i(at(post, "uHeight"), height)
        G.glBindVertexArray(blank)
        G.glDrawArrays(G.GL_TRIANGLES, 0, 3)
        G.glBindVertexArray(0)
        pixels.clear()
        G.glReadPixels(0, 0, width, height, G.GL_BGRA, G.GL_UNSIGNED_BYTE, pixels)
        // A picture of its own: Skia copies what it is given here, so the next frame may be read into the same place.
        pixels.get(bytes)
        return Image.makeRaster(ImageInfo(width, height, ColorType.BGRA_8888, ColorAlphaType.PREMUL), bytes, width * 4)
    }

    private fun bind(unit: Int, texture: Int): Int {
        if (texture < 0) return 0
        G.glActiveTexture(G.GL_TEXTURE0 + unit)
        G.glBindTexture(G.GL_TEXTURE_2D, maps[texture])
        return 1
    }

    private fun size(w: Int, h: Int) {
        if (w == width && h == height) return
        if (sceneBuffer != 0) {
            G.glDeleteFramebuffers(intArrayOf(sceneBuffer, outBuffer))
            G.glDeleteTextures(intArrayOf(sceneColor, outColor))
            G.glDeleteRenderbuffers(sceneDepth)
        }
        width = w
        height = h
        sceneColor = G.glGenTextures()
        G.glBindTexture(G.GL_TEXTURE_2D_MULTISAMPLE, sceneColor)
        G.glTexImage2DMultisample(G.GL_TEXTURE_2D_MULTISAMPLE, samples, G.GL_RGBA16F, w, h, true)
        sceneDepth = G.glGenRenderbuffers()
        G.glBindRenderbuffer(G.GL_RENDERBUFFER, sceneDepth)
        G.glRenderbufferStorageMultisample(G.GL_RENDERBUFFER, samples, G.GL_DEPTH_COMPONENT24, w, h)
        sceneBuffer = G.glGenFramebuffers()
        G.glBindFramebuffer(G.GL_FRAMEBUFFER, sceneBuffer)
        G.glFramebufferTexture2D(G.GL_FRAMEBUFFER, G.GL_COLOR_ATTACHMENT0, G.GL_TEXTURE_2D_MULTISAMPLE, sceneColor, 0)
        G.glFramebufferRenderbuffer(G.GL_FRAMEBUFFER, G.GL_DEPTH_ATTACHMENT, G.GL_RENDERBUFFER, sceneDepth)
        check(G.glCheckFramebufferStatus(G.GL_FRAMEBUFFER) == G.GL_FRAMEBUFFER_COMPLETE) { "no place to draw the pair" }
        outColor = G.glGenTextures()
        G.glBindTexture(G.GL_TEXTURE_2D, outColor)
        G.glTexImage2D(G.GL_TEXTURE_2D, 0, G.GL_RGBA8, w, h, 0, G.GL_RGBA, G.GL_UNSIGNED_BYTE, null as ByteBuffer?)
        G.glTexParameteri(G.GL_TEXTURE_2D, G.GL_TEXTURE_MIN_FILTER, G.GL_NEAREST)
        outBuffer = G.glGenFramebuffers()
        G.glBindFramebuffer(G.GL_FRAMEBUFFER, outBuffer)
        G.glFramebufferTexture2D(G.GL_FRAMEBUFFER, G.GL_COLOR_ATTACHMENT0, G.GL_TEXTURE_2D, outColor, 0)
        check(G.glCheckFramebufferStatus(G.GL_FRAMEBUFFER) == G.GL_FRAMEBUFFER_COMPLETE) { "no place to finish the pair" }
        pixels = BufferUtils.createByteBuffer(w * h * 4)
        bytes = ByteArray(w * h * 4)
    }

    private fun at(program: Int, name: String): Int = places.getOrPut("$program $name") { G.glGetUniformLocation(program, name) }

    /** One of the model's pictures as a texture, its first row at the top as glTF counts. */
    private fun picture(encoded: ByteArray, colour: Boolean): Int {
        val texture = G.glGenTextures()
        Image.makeFromEncoded(encoded).use { image ->
            val info = ImageInfo(image.width, image.height, ColorType.RGBA_8888, ColorAlphaType.UNPREMUL)
            Bitmap().use { bitmap ->
                bitmap.allocPixels(info)
                image.readPixels(bitmap)
                val bytes = bitmap.readPixels(info, info.minRowBytes, 0, 0) ?: ByteArray(info.minRowBytes * image.height)
                val buffer = BufferUtils.createByteBuffer(bytes.size).put(bytes)
                buffer.flip()
                G.glBindTexture(G.GL_TEXTURE_2D, texture)
                G.glPixelStorei(G.GL_UNPACK_ALIGNMENT, 1)
                G.glTexImage2D(G.GL_TEXTURE_2D, 0, if (colour) G.GL_SRGB8_ALPHA8 else G.GL_RGBA8, image.width, image.height, 0, G.GL_RGBA, G.GL_UNSIGNED_BYTE, buffer)
            }
        }
        G.glGenerateMipmap(G.GL_TEXTURE_2D)
        G.glTexParameteri(G.GL_TEXTURE_2D, G.GL_TEXTURE_MIN_FILTER, G.GL_LINEAR_MIPMAP_LINEAR)
        G.glTexParameteri(G.GL_TEXTURE_2D, G.GL_TEXTURE_MAG_FILTER, G.GL_LINEAR)
        G.glTexParameteri(G.GL_TEXTURE_2D, G.GL_TEXTURE_WRAP_S, G.GL_REPEAT)
        G.glTexParameteri(G.GL_TEXTURE_2D, G.GL_TEXTURE_WRAP_T, G.GL_REPEAT)
        return texture
    }

    private fun program(vertex: String, fragment: String): Int {
        fun shader(kind: Int, source: String): Int {
            val shader = G.glCreateShader(kind)
            G.glShaderSource(shader, source)
            G.glCompileShader(shader)
            check(G.glGetShaderi(shader, G.GL_COMPILE_STATUS) == G.GL_TRUE) { "shader: " + G.glGetShaderInfoLog(shader) }
            return shader
        }
        val program = G.glCreateProgram()
        G.glAttachShader(program, shader(G.GL_VERTEX_SHADER, vertex))
        G.glAttachShader(program, shader(G.GL_FRAGMENT_SHADER, fragment))
        G.glLinkProgram(program)
        check(G.glGetProgrami(program, G.GL_LINK_STATUS) == G.GL_TRUE) { "program: " + G.glGetProgramInfoLog(program) }
        return program
    }

    private companion object {
        // The phone's numbers (GlassesRenderer.kt, StageLayout.kt).
        const val FOV_DEGREES = 24.0
        const val ELEVATION_DEGREES = 15.0
        const val FIT_RADIUS = 0.128
        const val STAGE_ASPECT = 1.02
        const val LOOK_Y = -0.004f
        const val REST_YAW = -24f
        const val CLOSED_CENTRE_Z = 0.0569f
        const val CLOSED_DROP = 0.007f
        const val LENS_ROUGHNESS = 0.22f
        const val LED_STRENGTH = 40f
        /** Samples a pixel, as on the phone. */
        const val SAMPLES = 4
        /** f/1, 1.56 s, ISO 100. */
        const val EXPOSURE = 1.3f
        // The lamp: where its light comes from, and how wide its disc is. Filament lights with one sun, the
        // brighter of the phone's two, so the fill it also sets up is not drawn there and not here.
        val LAMP_FROM = floatArrayOf(0.25f, 1f, 0.45f).let { v -> kotlin.math.sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2]).let { l -> FloatArray(3) { v[it] / l } } }
        const val LAMP_RADIUS = 14.0

        const val SCENE_VERTEX = """#version 330 core
layout(location = 0) in vec3 aPlace;
layout(location = 1) in vec3 aNormal;
layout(location = 2) in vec2 aMap;
layout(location = 3) in vec4 aTangent;
uniform mat4 uPlace;
uniform mat4 uCamera;
out vec3 vPlace;
out vec3 vNormal;
out vec4 vTangent;
out vec2 vMap;
void main() {
    vec4 world = uPlace * vec4(aPlace, 1.0);
    vPlace = world.xyz;
    vNormal = mat3(uPlace) * aNormal;
    vTangent = vec4(mat3(uPlace) * aTangent.xyz, aTangent.w);
    vMap = aMap;
    gl_Position = uCamera * world;
}
"""

        // Filament's lit model as the phone runs it: GGX with the fast visibility term, the studio by roughness,
        // two bands of irradiance, and the sun as a disc.
        const val SCENE_FRAGMENT = """#version 330 core
in vec3 vPlace;
in vec3 vNormal;
in vec4 vTangent;
in vec2 vMap;
out vec4 oColor;
uniform vec3 uEye;
uniform vec4 uBase;
uniform float uRoughness;
uniform float uMetallic;
uniform float uGlow;
uniform float uFade;
uniform ivec3 uHas;
uniform sampler2D uBaseMap;
uniform sampler2D uNormalMap;
uniform sampler2D uOrmMap;
uniform samplerCube uRoom;
uniform float uStudio;
uniform vec3 uHarmonics[4];
uniform vec3 uLamp;
uniform vec3 uLampFrom;
uniform vec2 uLampDisc;
const float PI = 3.14159265359;

vec2 bounce(float roughness, float NoV) {
    const vec4 c0 = vec4(-1.0, -0.0275, -0.572, 0.022);
    const vec4 c1 = vec4(1.0, 0.0425, 1.04, -0.04);
    vec4 r = roughness * c0 + c1;
    float a004 = min(r.x * r.x, exp2(-9.28 * NoV)) * r.x + r.y;
    return vec2(-1.04, 1.04) * a004 + r.zw;
}

void main() {
    vec4 base = uBase;
    if (uHas.x == 1) base *= texture(uBaseMap, vMap);
    vec3 n = normalize(vNormal);
    if (!gl_FrontFacing) n = -n;
    if (uHas.y == 1) {
        vec3 t = normalize(vTangent.xyz - n * dot(n, vTangent.xyz));
        vec3 b = cross(n, t) * vTangent.w;
        vec3 m = texture(uNormalMap, vMap).xyz * 2.0 - 1.0;
        n = normalize(t * m.x + b * m.y + n * m.z);
    }
    float rough = uRoughness;
    float metal = uMetallic;
    float shade = 1.0;
    if (uHas.z == 1) {
        vec3 orm = texture(uOrmMap, vMap).rgb;
        shade = orm.r;
        rough *= orm.g;
        metal *= orm.b;
    }
    rough = clamp(rough, 0.089, 1.0);
    float a = rough * rough;
    vec3 v = normalize(uEye - vPlace);
    float NoV = max(dot(n, v), 1e-4);
    vec3 matte = base.rgb * (1.0 - metal);
    vec3 f0 = mix(vec3(0.04), base.rgb, metal);
    vec3 r = reflect(-v, n);

    vec2 ab = bounce(rough, NoV);
    vec3 E = f0 * ab.x + ab.y;
    vec3 more = 1.0 + f0 * (1.0 / (ab.x + ab.y) - 1.0);
    vec3 mirrored = textureLod(uRoom, mix(r, n, a * a), 6.0 * rough * (2.0 - rough)).rgb;
    vec3 around = max(uHarmonics[0] + uHarmonics[1] * n.y + uHarmonics[2] * n.z + uHarmonics[3] * n.x, 0.0);
    vec3 color = (matte * around * (1.0 - E) * shade + E * mirrored * more) * uStudio;

    float LoR = dot(uLampFrom, r);
    vec3 s = r - LoR * uLampFrom;
    vec3 l = LoR < uLampDisc.x ? normalize(uLampFrom * uLampDisc.x + normalize(s) * uLampDisc.y) : r;
    float NoL = clamp(dot(n, l), 0.0, 1.0);
    vec3 h = normalize(v + l);
    float NoH = clamp(dot(n, h), 0.0, 1.0);
    float LoH = clamp(dot(l, h), 0.0, 1.0);
    float k = NoH * NoH * (a * a - 1.0) + 1.0;
    float D = a * a / (PI * k * k);
    float V = 0.5 / mix(2.0 * NoL * NoV, NoL + NoV, a);
    float f = pow(1.0 - LoH, 5.0);
    vec3 F = f + f0 * (1.0 - f);
    color += (matte / PI + D * V * F * more) * uLamp * NoL;

    float alpha = mix(1.0, base.a, uFade);
    oColor = vec4((color + vec3(uGlow)) * alpha, alpha);
}
"""

        const val POST_VERTEX = """#version 330 core
void main() {
    vec2 corner = vec2((gl_VertexID << 1) & 2, gl_VertexID & 2);
    gl_Position = vec4(corner * 2.0 - 1.0, 0.0, 1.0);
}
"""

        // The Khronos PBR Neutral curve, Filament's tone mapper on the phone, then the screen's own encoding.
        const val POST_FRAGMENT = """#version 330 core
uniform sampler2DMS uScene;
uniform int uSamples;
uniform int uHeight;
out vec4 oColor;

vec3 neutral(vec3 color) {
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
    return mix(color, vec3(newPeak), g);
}

void main() {
    ivec2 at = ivec2(int(gl_FragCoord.x), uHeight - 1 - int(gl_FragCoord.y));
    vec3 sum = vec3(0.0);
    float alpha = 0.0;
    for (int i = 0; i < uSamples; i++) {
        vec4 s = texelFetch(uScene, at, i);
        if (s.a > 0.0) {
            sum += clamp(neutral(s.rgb / s.a), 0.0, 1.0) * s.a;
            alpha += s.a;
        }
    }
    sum /= float(uSamples);
    alpha = clamp(alpha / float(uSamples), 0.0, 1.0);
    vec3 shown = alpha > 0.0 ? sum / alpha : vec3(0.0);
    shown = mix(shown * 12.92, 1.055 * pow(shown, vec3(1.0 / 2.4)) - 0.055, step(0.0031308, shown));
    oColor = vec4(shown * alpha, alpha);
}
"""
    }
}
