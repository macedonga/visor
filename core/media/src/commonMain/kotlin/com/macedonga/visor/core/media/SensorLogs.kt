package com.macedonga.visor.core.media

/** One IMU sample, ~960 Hz. Monotonic nanoseconds; m/s², rad/s, and the IMU die's own temperature in °C. */
class ImuSample(
    val timeNs: Long,
    val ax: Float, val ay: Float, val az: Float,
    val gx: Float, val gy: Float, val gz: Float,
    val dieC: Float,
)

/** One camera frame: the camera's own frame counter, the time on the IMU's clock, and the exposure. */
class FrameRecord(val frame: Int, val timeNs: Long, val exposureNs: Long)

// Sensor logs: 2 ASCII magic bytes, a uint16 version, then fixed little-endian records; a file that is not whole records is refused.
private const val HEADER = 4
private const val IMU_RECORD = 38
private const val FRAME_RECORD = 18

/** `SI`, asset kind 3: 38-byte records. */
fun imuRecords(data: ByteArray): List<ImuSample>? {
    if (!whole(data, "SI", IMU_RECORD)) return null
    return List((data.size - HEADER) / IMU_RECORD) { i ->
        val o = HEADER + i * IMU_RECORD
        ImuSample(
            data.long(o + 2),
            data.float(o + 10), data.float(o + 14), data.float(o + 18),
            data.float(o + 22), data.float(o + 26), data.float(o + 30),
            data.float(o + 34),
        )
    }
}

/** `SF`, asset kind 4: 18-byte records, one per frame. A still's log holds exactly one. */
fun frameRecords(data: ByteArray): List<FrameRecord>? {
    if (!whole(data, "SF", FRAME_RECORD)) return null
    return List((data.size - HEADER) / FRAME_RECORD) { i ->
        val o = HEADER + i * FRAME_RECORD
        FrameRecord(data.u16(o), data.long(o + 2), data.long(o + 10))
    }
}

private fun whole(data: ByteArray, magic: String, size: Int): Boolean =
    data.size >= HEADER && data[0] == magic[0].code.toByte() && data[1] == magic[1].code.toByte() && (data.size - HEADER) % size == 0

private fun ByteArray.u16(at: Int): Int = (this[at].toInt() and 0xFF) or ((this[at + 1].toInt() and 0xFF) shl 8)

private fun ByteArray.u32(at: Int): Int = u16(at) or (u16(at + 2) shl 16)

private fun ByteArray.long(at: Int): Long = (u32(at).toLong() and 0xFFFFFFFFL) or (u32(at + 4).toLong() shl 32)

private fun ByteArray.float(at: Int): Float = Float.fromBits(u32(at))
