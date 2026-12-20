package com.macedonga.visor.desktop

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** How a photo says it was taken. */
data class Shot(val model: String? = null, val exposureSeconds: Double? = null, val aperture: Double? = null, val iso: Int? = null, val focalMm: Double? = null)

/** The Exif of the JPEG [file], or null when it has none to read. */
fun readShot(file: File): Shot? = runCatching {
    val head = ByteArray(minOf(file.length(), 256L * 1024).toInt())
    RandomAccessFile(file, "r").use { it.readFully(head) }
    if (head.size < 4 || head[0] != 0xFF.toByte() || head[1] != 0xD8.toByte()) return@runCatching null
    var at = 2
    while (at + 4 <= head.size && head[at] == 0xFF.toByte()) {
        val marker = head[at + 1].toInt() and 0xFF
        val length = ((head[at + 2].toInt() and 0xFF) shl 8) or (head[at + 3].toInt() and 0xFF)
        if (marker == 0xE1 && at + 10 <= head.size && String(head, at + 4, 4, Charsets.US_ASCII) == "Exif") {
            return@runCatching tiff(ByteBuffer.wrap(head, at + 10, minOf(length - 8, head.size - at - 10)).slice())
        }
        // The picture itself starts: no Exif before it.
        if (marker == 0xDA) break
        at += 2 + length
    }
    null
}.getOrNull()

private fun tiff(data: ByteBuffer): Shot? {
    data.order(if (data.get(0) == 'I'.code.toByte()) ByteOrder.LITTLE_ENDIAN else ByteOrder.BIG_ENDIAN)
    val first = directory(data, data.getInt(4))
    val exif = (first[0x8769] as? Number)?.let { directory(data, it.toInt()) }.orEmpty()
    val model = listOfNotNull(first[0x010F] as? String, first[0x0110] as? String).joinToString(" ").ifBlank { null }
    val shot = Shot(
        model = model,
        exposureSeconds = (exif[0x829A] as? Double)?.takeIf { it > 0 },
        aperture = (exif[0x829D] as? Double)?.takeIf { it > 0 },
        iso = (exif[0x8827] as? Number)?.toInt()?.takeIf { it > 0 },
        focalMm = (exif[0x920A] as? Double)?.takeIf { it > 0 },
    )
    return shot.takeIf { it != Shot() }
}

/** The entries of the directory at [offset] this file reads: text, a whole number or a fraction, by tag. */
private fun directory(data: ByteBuffer, offset: Int): Map<Int, Any> {
    val found = HashMap<Int, Any>()
    if (offset < 0 || offset + 2 > data.limit()) return found
    val count = data.getShort(offset).toInt() and 0xFFFF
    for (n in 0 until count) {
        val at = offset + 2 + n * 12
        if (at + 12 > data.limit()) break
        val tag = data.getShort(at).toInt() and 0xFFFF
        val type = data.getShort(at + 2).toInt() and 0xFFFF
        val length = data.getInt(at + 4)
        val value = at + 8
        when (type) {
            // ASCII, in place when it fits in four bytes.
            2 -> {
                val from = if (length <= 4) value else data.getInt(value)
                if (from >= 0 && length in 1..256 && from + length <= data.limit()) {
                    val bytes = ByteArray(length).also { for (i in it.indices) it[i] = data.get(from + i) }
                    found[tag] = String(bytes, Charsets.US_ASCII).trimEnd('\u0000', ' ')
                }
            }
            3 -> found[tag] = data.getShort(value).toInt() and 0xFFFF
            4 -> found[tag] = data.getInt(value)
            5, 10 -> {
                val from = data.getInt(value)
                if (from >= 0 && from + 8 <= data.limit()) {
                    val below = data.getInt(from + 4)
                    if (below != 0) found[tag] = (data.getInt(from).toLong() and 0xFFFFFFFFL).toDouble() / (below.toLong() and 0xFFFFFFFFL)
                }
            }
        }
    }
    return found
}
