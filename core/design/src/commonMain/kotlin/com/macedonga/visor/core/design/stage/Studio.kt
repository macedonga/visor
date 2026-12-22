package com.macedonga.visor.core.design.stage

import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * What the glasses reflect, as on the Android phone (its stage/Studio.kt): a black studio with a softbox overhead and
 * a side strip. The same numbers, so the same reflections.
 */
object Studio {
    const val SIZE = 64

    /** The studio's light in every texel of the cube, RGB: the faces +X, -X, +Y, -Y, +Z, -Z, rows from the top. */
    fun radiance(): FloatArray {
        val out = FloatArray(SIZE * SIZE * 6 * 3)
        var i = 0
        forEachTexel { d, _ ->
            val (all, cool) = studioAt(d[0], d[1], d[2])
            // Warm overhead, a touch cooler from the side strip.
            out[i * 3] = all
            out[i * 3 + 1] = all * 0.985f + cool * 0.02f
            out[i * 3 + 2] = all * 0.95f + cool * 0.08f
            i++
        }
        return out
    }

    /** Two bands of irradiance, already divided by pi: sh[0] + sh[1] y + sh[2] z + sh[3] x, per channel. */
    fun irradiance(radiance: FloatArray): FloatArray {
        var weight = 0.0
        val mean = DoubleArray(3)
        val axis = Array(3) { DoubleArray(3) }
        var i = 0
        forEachTexel { d, w ->
            for (c in 0 until 3) {
                val l = radiance[i * 3 + c] * w
                mean[c] += l
                for (k in 0 until 3) axis[k][c] += l * d[k]
            }
            weight += w
            i++
        }
        val sh = FloatArray(12)
        for (c in 0 until 3) {
            sh[c] = (mean[c] / weight).toFloat()
            sh[3 + c] = (2 * axis[1][c] / weight).toFloat()
            sh[6 + c] = (2 * axis[2][c] / weight).toFloat()
            sh[9 + c] = (2 * axis[0][c] / weight).toFloat()
        }
        return sh
    }

    /** (overall, cool part) towards a direction; every panel fades over a wide band, so reflections stay soft. */
    private fun studioAt(x: Float, y: Float, z: Float): Pair<Float, Float> {
        val room = 0.006f + 0.012f * ((y + 1) / 2).pow(2)
        val overhead = smooth(y, 0.62f, 0.98f) * smooth(-abs(x), -0.85f, -0.3f) * 1.7f
        val strip = smooth(x, 0.62f, 0.97f) * smooth(-abs(y - 0.1f), -0.7f, -0.25f) * smooth(-abs(z), -0.8f, -0.15f) * 1.3f
        val back = smooth(-z, 0.5f, 0.97f) * smooth(y, -0.2f, 0.6f) * 0.4f
        // A broad panel behind the camera, so the front of the frame has something to reflect.
        val front = smooth(z, 0.35f, 0.92f) * smooth(-abs(y - 0.3f), -0.75f, -0.15f) * smooth(-abs(x), -0.9f, -0.2f) * 0.45f
        return Pair(room + overhead + strip + back + front, strip + back)
    }

    private fun smooth(v: Float, from: Float, to: Float): Float {
        val t = ((v - from) / (to - from)).coerceIn(0f, 1f)
        return t * t * (3 - 2 * t)
    }

    private inline fun forEachTexel(block: (FloatArray, Double) -> Unit) {
        for (face in 0 until 6) for (row in 0 until SIZE) for (col in 0 until SIZE) {
            val u = (col + 0.5f) / SIZE * 2 - 1
            val v = (row + 0.5f) / SIZE * 2 - 1
            block(direction(face, u, v), 1.0 / (1.0 + u * u + v * v).pow(1.5))
        }
    }

    private fun direction(face: Int, u: Float, v: Float): FloatArray {
        val (x, y, z) = when (face) {
            0 -> Triple(1f, -v, -u)
            1 -> Triple(-1f, -v, u)
            2 -> Triple(u, 1f, v)
            3 -> Triple(u, -1f, -v)
            4 -> Triple(u, -v, 1f)
            else -> Triple(-u, -v, -1f)
        }
        val len = sqrt(x * x + y * y + z * z)
        return floatArrayOf(x / len, y / len, z / len)
    }
}
