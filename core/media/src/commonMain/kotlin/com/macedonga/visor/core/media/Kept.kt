package com.macedonga.visor.core.media

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/** How a photo was changed in Visor: which instant of a live photo, the straightening angle, the crop. */
data class Edit(
    /** The clip's frame used as the photo, or null for the still itself. */
    val frameUs: Long? = null,
    /** Degrees, clockwise. */
    val angle: Float = 0f,
    /** Left, top, right, bottom as fractions of the straightened image. */
    val crop: List<Float> = FULL,
) {
    val isOriginal: Boolean get() = frameUs == null && angle == 0f && crop == FULL

    companion object {
        val FULL = listOf(0f, 0f, 1f, 1f)
    }
}

/**
 * A capture brought to this phone: where it went in the phone's library and what the library cannot hold. A live
 * photo's clip sits at the end of its JPEG, [clipBytes] long.
 */
data class Kept(
    val handle: String,
    val uri: String,
    val type: CaptureType,
    val takenAt: Long,
    val clipBytes: Long = 0,
    val keyFrameUs: Long = -1,
    /** The photo's instant on the sensor logs' clock, or 0. */
    val shutterNs: Long = 0,
    val lat: Double? = null,
    val lon: Double? = null,
    val edit: Edit = Edit(),
)

/** How much a w×h image turned by [degrees] has to grow to cover its own frame with no empty corners. */
fun coverScale(w: Float, h: Float, degrees: Float): Float {
    val r = abs(degrees).toDouble() * PI / 180.0
    val c = cos(r).toFloat()
    val s = sin(r).toFloat()
    return max((w * c + h * s) / w, (w * s + h * c) / h)
}
