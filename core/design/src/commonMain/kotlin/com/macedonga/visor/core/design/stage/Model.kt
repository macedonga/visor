package com.macedonga.visor.core.design.stage

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.math.abs
import kotlin.math.PI
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The model of the glasses, read from its glTF file for whoever draws it without Filament (a computer, an iPhone):
 * the parts with their materials for every look, the pictures they are painted with, and the two folds of the
 * temples. Only what this model uses is read.
 */
class Model(file: ByteArray) {
    class Material(
        val name: String, val base: FloatArray, val baseMap: Int, val normalMap: Int, val ormMap: Int,
        val roughness: Float, val metallic: Float, val blend: Boolean, val bothSides: Boolean,
    )

    /** One draw: [vertices] are position, normal, texture coordinates and tangent, twelve floats each. */
    class Part(val node: Int, val vertices: FloatArray, val indices: ShortArray, val material: Int, val perVariant: Map<Int, Int>) {
        /** The middle of the part's box, where it was modelled. */
        val centre: FloatArray by lazy {
            val low = FloatArray(3) { Float.MAX_VALUE }
            val high = FloatArray(3) { -Float.MAX_VALUE }
            for (v in vertices.indices step STRIDE) for (k in 0 until 3) {
                low[k] = minOf(low[k], vertices[v + k])
                high[k] = maxOf(high[k], vertices[v + k])
            }
            FloatArray(3) { (low[it] + high[it]) / 2 }
        }
    }

    class Node(val name: String, val parent: Int, val translation: FloatArray, val rotation: FloatArray)

    /** A temple's way from open to folded: the node it moves, and its place and turn at each time. */
    class Fold(val name: String, val node: Int, val times: FloatArray, val rotations: FloatArray?, val translations: FloatArray?)

    val nodes: List<Node>
    val parts: List<Part>
    /** The parts with nothing painted on them: lights in the frame, drawn only while lit. */
    val marks: List<Part>
    val materials: List<Material>
    val variants: List<String>
    val folds: List<Fold>
    /** The encoded pictures, and for each texture the picture it shows. */
    val images: List<ByteArray>
    val textures: IntArray

    init {
        fun int(at: Int) = (file[at].toInt() and 0xFF) or (file[at + 1].toInt() and 0xFF shl 8) or (file[at + 2].toInt() and 0xFF shl 16) or (file[at + 3].toInt() and 0xFF shl 24)
        require(int(0) == 0x46546C67) { "not a glTF binary" }
        val jsonLength = int(12)
        val json = Json.parseToJsonElement(file.decodeToString(20, 20 + jsonLength)).jsonObject
        val bin = 20 + jsonLength + 8
        val views = json.list("bufferViews")
        val accessors = json.list("accessors")

        fun view(n: Int): Pair<Int, Int> = views[n].jsonObject.let { bin + (it.int("byteOffset") ?: 0) to it.int("byteLength")!! }
        fun floats(accessor: Int): FloatArray {
            val a = accessors[accessor].jsonObject
            require(a.int("componentType") == 5126)
            val width = when (a.text("type")) { "SCALAR" -> 1; "VEC2" -> 2; "VEC3" -> 3; else -> 4 }
            val at = view(a.int("bufferView")!!).first + (a.int("byteOffset") ?: 0)
            return FloatArray(a.int("count")!! * width) { Float.fromBits(int(at + it * 4)) }
        }
        fun shorts(accessor: Int): ShortArray {
            val a = accessors[accessor].jsonObject
            require(a.int("componentType") == 5123) { "indices wider than 16 bits" }
            val at = view(a.int("bufferView")!!).first + (a.int("byteOffset") ?: 0)
            return ShortArray(a.int("count")!!) { ((file[at + it * 2].toInt() and 0xFF) or (file[at + it * 2 + 1].toInt() and 0xFF shl 8)).toShort() }
        }

        images = json.list("images").map { view(it.jsonObject.int("bufferView")!!).let { (at, length) -> file.copyOfRange(at, at + length) } }
        textures = json.list("textures").map { it.jsonObject.int("source")!! }.toIntArray()
        variants = json.obj("extensions")?.obj("KHR_materials_variants")?.list("variants").orEmpty().map { it.jsonObject.text("name").orEmpty() }
        materials = json.list("materials").map { m ->
            val o = m.jsonObject
            val pbr = o.obj("pbrMetallicRoughness")
            Material(
                name = o.text("name").orEmpty(),
                base = pbr?.get("baseColorFactor")?.jsonArray?.map { it.jsonPrimitive.floatOrNull ?: 1f }?.toFloatArray() ?: floatArrayOf(1f, 1f, 1f, 1f),
                baseMap = pbr?.obj("baseColorTexture")?.int("index") ?: -1,
                normalMap = o.obj("normalTexture")?.int("index") ?: -1,
                ormMap = pbr?.obj("metallicRoughnessTexture")?.int("index") ?: -1,
                roughness = pbr?.get("roughnessFactor")?.jsonPrimitive?.floatOrNull ?: 1f,
                metallic = pbr?.get("metallicFactor")?.jsonPrimitive?.floatOrNull ?: 1f,
                blend = o.text("alphaMode") == "BLEND",
                bothSides = o["doubleSided"]?.jsonPrimitive?.booleanOrNull == true,
            )
        }

        val listed = json.list("nodes").map { it.jsonObject }
        val parents = IntArray(listed.size) { -1 }
        listed.forEachIndexed { n, node -> node["children"]?.jsonArray?.forEach { parents[it.jsonPrimitive.intOrNull!!] = n } }
        nodes = listed.mapIndexed { n, node ->
            Node(
                node.text("name").orEmpty(), parents[n],
                node["translation"]?.jsonArray?.map { it.jsonPrimitive.floatOrNull ?: 0f }?.toFloatArray() ?: floatArrayOf(0f, 0f, 0f),
                node["rotation"]?.jsonArray?.map { it.jsonPrimitive.floatOrNull ?: 0f }?.toFloatArray() ?: floatArrayOf(0f, 0f, 0f, 1f),
            )
        }
        val meshes = json.list("meshes")
        // A part with nothing to paint it by is a mark.
        val painted = ArrayList<Part>()
        val unpainted = ArrayList<Part>()
        listed.forEachIndexed { n, node ->
            val mesh = node.int("mesh") ?: return@forEachIndexed
            for (primitive in meshes[mesh].jsonObject.list("primitives")) {
                val p = primitive.jsonObject
                val attributes = p.obj("attributes")!!
                val uv = attributes.int("TEXCOORD_0")
                val positions = floats(attributes.int("POSITION")!!)
                val normals = floats(attributes.int("NORMAL")!!)
                val indices = shorts(p.int("indices")!!)
                val perVariant = HashMap<Int, Int>()
                p.obj("extensions")?.obj("KHR_materials_variants")?.list("mappings")?.forEach { mapping ->
                    val material = mapping.jsonObject.int("material")!!
                    mapping.jsonObject.list("variants").forEach { perVariant[it.jsonPrimitive.intOrNull!!] = material }
                }
                val uvs = uv?.let(::floats) ?: FloatArray(positions.size / 3 * 2)
                (if (uv != null) painted else unpainted) += Part(n, weave(positions, normals, uvs, indices), indices, p.int("material") ?: 0, perVariant)
            }
        }
        parts = painted
        marks = unpainted
        folds = json.list("animations").map { animation ->
            val a = animation.jsonObject
            val samplers = a.list("samplers").map { it.jsonObject }
            var node = -1
            var times = FloatArray(0)
            var rotations: FloatArray? = null
            var translations: FloatArray? = null
            for (channel in a.list("channels")) {
                val target = channel.jsonObject.obj("target")!!
                val sampler = samplers[channel.jsonObject.int("sampler")!!]
                node = target.int("node")!!
                times = floats(sampler.int("input")!!)
                when (target.text("path")) {
                    "rotation" -> rotations = floats(sampler.int("output")!!)
                    "translation" -> translations = floats(sampler.int("output")!!)
                }
            }
            Fold(a.text("name").orEmpty(), node, times, rotations, translations)
        }
    }

    /** The material [part] wears in the look named by the first of [wanted] the model has. */
    fun materialOf(part: Part, wanted: List<String>): Material {
        val variant = wanted.firstNotNullOfOrNull { name -> variants.indexOf(name).takeIf { it >= 0 } }
        return materials[variant?.let { part.perVariant[it] } ?: part.material]
    }

    /** Where every node stands, as a matrix, with each fold at its [amount] of seconds, as the phone plays it. */
    fun placed(amount: (String) -> Float): Array<FloatArray> {
        val local = Array(nodes.size) { n -> trs(nodes[n].translation, nodes[n].rotation) }
        for (fold in folds) {
            if (fold.times.isEmpty()) continue
            val t = amount(fold.name).coerceIn(fold.times.first(), fold.times.last())
            var k = 0
            while (k + 2 < fold.times.size && fold.times[k + 1] <= t) k++
            val next = minOf(k + 1, fold.times.size - 1)
            val part = if (next == k) 0f else (t - fold.times[k]) / (fold.times[next] - fold.times[k])
            val place = fold.translations?.let { mix(it, k * 3, next * 3, 3, part) } ?: nodes[fold.node].translation
            val turn = fold.rotations?.let { slerp(it, k * 4, next * 4, part) } ?: nodes[fold.node].rotation
            local[fold.node] = trs(place, turn)
        }
        val world = arrayOfNulls<FloatArray>(nodes.size)
        fun of(n: Int): FloatArray = world[n] ?: (if (nodes[n].parent < 0) local[n] else times(of(nodes[n].parent), local[n])).also { world[n] = it }
        return Array(nodes.size) { of(it) }
    }

    private companion object {
        fun JsonObject.list(key: String): JsonArray = (this[key] as? JsonArray) ?: JsonArray(emptyList())
        fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject
        fun JsonObject.int(key: String): Int? = (this[key] as? JsonElement)?.let { runCatching { it.jsonPrimitive.intOrNull }.getOrNull() }
        fun JsonObject.text(key: String): String? = (this[key] as? JsonElement)?.let { runCatching { it.jsonPrimitive.contentOrNull }.getOrNull() }

        fun mix(values: FloatArray, a: Int, b: Int, width: Int, t: Float) = FloatArray(width) { values[a + it] + (values[b + it] - values[a + it]) * t }

        fun slerp(q: FloatArray, a: Int, b: Int, t: Float): FloatArray {
            var dot = 0f
            for (i in 0 until 4) dot += q[a + i] * q[b + i]
            val sign = if (dot < 0f) -1f else 1f
            dot = abs(dot)
            val (wa, wb) = if (dot > 0.9995f) (1f - t) to t else {
                val angle = acos(dot)
                sin((1f - t) * angle) / sin(angle) to sin(t * angle) / sin(angle)
            }
            val out = FloatArray(4) { q[a + it] * wa + q[b + it] * wb * sign }
            val length = sqrt(out[0] * out[0] + out[1] * out[1] + out[2] * out[2] + out[3] * out[3])
            return FloatArray(4) { out[it] / length }
        }

        /** Positions, normals and texture coordinates side by side, with the tangent the normal map needs. */
        fun weave(positions: FloatArray, normals: FloatArray, uvs: FloatArray, indices: ShortArray): FloatArray {
            val count = positions.size / 3
            val along = FloatArray(count * 3)
            val across = FloatArray(count * 3)
            for (i in indices.indices step 3) {
                val a = indices[i].toInt() and 0xFFFF
                val b = indices[i + 1].toInt() and 0xFFFF
                val c = indices[i + 2].toInt() and 0xFFFF
                val e1 = FloatArray(3) { positions[b * 3 + it] - positions[a * 3 + it] }
                val e2 = FloatArray(3) { positions[c * 3 + it] - positions[a * 3 + it] }
                val du1 = uvs[b * 2] - uvs[a * 2]
                val dv1 = uvs[b * 2 + 1] - uvs[a * 2 + 1]
                val du2 = uvs[c * 2] - uvs[a * 2]
                val dv2 = uvs[c * 2 + 1] - uvs[a * 2 + 1]
                val det = du1 * dv2 - du2 * dv1
                if (abs(det) < 1e-12f) continue
                for (k in 0 until 3) {
                    val t = (e1[k] * dv2 - e2[k] * dv1) / det
                    val s = (e2[k] * du1 - e1[k] * du2) / det
                    for (v in intArrayOf(a, b, c)) {
                        along[v * 3 + k] += t
                        across[v * 3 + k] += s
                    }
                }
            }
            val out = FloatArray(count * STRIDE)
            for (v in 0 until count) {
                val n = FloatArray(3) { normals[v * 3 + it] }
                var t = FloatArray(3) { along[v * 3 + it] }
                val lean = t[0] * n[0] + t[1] * n[1] + t[2] * n[2]
                t = FloatArray(3) { t[it] - n[it] * lean }
                var length = sqrt(t[0] * t[0] + t[1] * t[1] + t[2] * t[2])
                if (length < 1e-8f) {
                    // No direction on the picture here: any tangent across the normal does.
                    t = if (abs(n[0]) < 0.9f) floatArrayOf(0f, -n[2], n[1]) else floatArrayOf(-n[2], 0f, n[0])
                    length = sqrt(t[0] * t[0] + t[1] * t[1] + t[2] * t[2])
                }
                val cross = floatArrayOf(n[1] * t[2] - n[2] * t[1], n[2] * t[0] - n[0] * t[2], n[0] * t[1] - n[1] * t[0])
                val hand = if (cross[0] * across[v * 3] + cross[1] * across[v * 3 + 1] + cross[2] * across[v * 3 + 2] < 0f) -1f else 1f
                val o = v * STRIDE
                positions.copyInto(out, o, v * 3, v * 3 + 3)
                normals.copyInto(out, o + 3, v * 3, v * 3 + 3)
                uvs.copyInto(out, o + 6, v * 2, v * 2 + 2)
                out[o + 8] = t[0] / length
                out[o + 9] = t[1] / length
                out[o + 10] = t[2] / length
                out[o + 11] = hand
            }
            return out
        }
    }
}

/** Floats a vertex. */
const val STRIDE = 12

// Matrices as OpenGL keeps them: sixteen floats, a column after the other.

fun identity() = FloatArray(16).also { it[0] = 1f; it[5] = 1f; it[10] = 1f; it[15] = 1f }

fun times(a: FloatArray, b: FloatArray): FloatArray {
    val out = FloatArray(16)
    for (c in 0 until 4) for (r in 0 until 4) {
        var sum = 0f
        for (k in 0 until 4) sum += a[k * 4 + r] * b[c * 4 + k]
        out[c * 4 + r] = sum
    }
    return out
}

fun moved(x: Float, y: Float, z: Float) = identity().also { it[12] = x; it[13] = y; it[14] = z }

/** A turn of [degrees] about one of the axes: 0 the x, 1 the y, 2 the z. */
fun turned(degrees: Float, axis: Int): FloatArray {
    val a = degrees * PI.toFloat() / 180f
    val c = cos(a)
    val s = sin(a)
    val m = identity()
    when (axis) {
        0 -> { m[5] = c; m[6] = s; m[9] = -s; m[10] = c }
        1 -> { m[0] = c; m[2] = -s; m[8] = s; m[10] = c }
        else -> { m[0] = c; m[1] = s; m[4] = -s; m[5] = c }
    }
    return m
}

fun trs(t: FloatArray, q: FloatArray): FloatArray {
    val (x, y, z, w) = q
    val m = identity()
    m[0] = 1 - 2 * (y * y + z * z); m[1] = 2 * (x * y + z * w); m[2] = 2 * (x * z - y * w)
    m[4] = 2 * (x * y - z * w); m[5] = 1 - 2 * (x * x + z * z); m[6] = 2 * (y * z + x * w)
    m[8] = 2 * (x * z + y * w); m[9] = 2 * (y * z - x * w); m[10] = 1 - 2 * (x * x + y * y)
    m[12] = t[0]; m[13] = t[1]; m[14] = t[2]
    return m
}

/** A camera at [eye] looking at [at], the sky up. */
fun lookAt(eye: FloatArray, at: FloatArray): FloatArray {
    fun unit(v: FloatArray) = sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2]).let { l -> FloatArray(3) { v[it] / l } }
    fun cross(a: FloatArray, b: FloatArray) = floatArrayOf(a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0])
    val f = unit(FloatArray(3) { at[it] - eye[it] })
    val s = unit(cross(f, floatArrayOf(0f, 1f, 0f)))
    val u = cross(s, f)
    val m = identity()
    m[0] = s[0]; m[4] = s[1]; m[8] = s[2]
    m[1] = u[0]; m[5] = u[1]; m[9] = u[2]
    m[2] = -f[0]; m[6] = -f[1]; m[10] = -f[2]
    m[12] = -(s[0] * eye[0] + s[1] * eye[1] + s[2] * eye[2])
    m[13] = -(u[0] * eye[0] + u[1] * eye[1] + u[2] * eye[2])
    m[14] = f[0] * eye[0] + f[1] * eye[1] + f[2] * eye[2]
    return m
}

/** A lens that sees [halfHeight] and [halfWidth] metres either side of the middle at one metre. */
fun lens(halfWidth: Float, halfHeight: Float, near: Float, far: Float): FloatArray {
    val m = FloatArray(16)
    m[0] = 1f / halfWidth
    m[5] = 1f / halfHeight
    m[10] = -(far + near) / (far - near)
    m[11] = -1f
    m[14] = -2f * far * near / (far - near)
    return m
}
