package com.macedonga.visor.core.settings

private const val INT = 1
private const val TEXT = 5
private const val MAP = 9
private const val BOOL = 26

/** A value of the map: itself in [value], or for a text the place where it starts. [width] is the bytes it needs. */
private class Slot(val name: String, val key: Int, val type: Int, val width: Int, val value: Long)

/**
 * One FlexBuffers map of texts, whole numbers and booleans, as RLDrive keeps contacts and permissions: the names and
 * the texts, the vector of names, then the values in the names' order. An offset counts back from where it stands.
 */
internal fun flexMap(vararg entries: Pair<String, Any>): ByteArray {
    val out = FlexOut()
    val slots = entries.map { (name, value) ->
        val key = out.size
        out.text(name.encodeToByteArray())
        when (value) {
            is String -> {
                val bytes = value.encodeToByteArray()
                val width = widthOf(bytes.size)
                out.align(width)
                out.number(bytes.size.toLong(), width)
                Slot(name, key, TEXT, width, out.size.toLong()).also { out.text(bytes) }
            }
            is Boolean -> Slot(name, key, BOOL, 1, if (value) 1 else 0)
            is Int -> Slot(name, key, INT, if (value in -128..127) 1 else 4, value.toLong())
            else -> error("a contact map holds no ${value::class}")
        }
    }.sortedBy { it.name }

    val nameWidth = slots.withIndex().maxOf { (i, s) -> reach(out.size, s.key, i + 1) }.coerceAtLeast(widthOf(slots.size))
    out.align(nameWidth)
    out.number(slots.size.toLong(), nameWidth)
    val names = out.size
    slots.forEach { out.offset(it.key, nameWidth) }

    // Before the values stand the names' offset, their width and the count.
    val width = maxOf(
        widthOf(slots.size),
        reach(out.size, names, 0),
        slots.withIndex().maxOf { (i, s) -> if (s.type == TEXT) reach(out.size, s.value.toInt(), i + 3) else s.width },
    )
    out.align(width)
    out.offset(names, width)
    out.number(nameWidth.toLong(), width)
    out.number(slots.size.toLong(), width)
    val map = out.size
    slots.forEach { if (it.type == TEXT) out.offset(it.value.toInt(), width) else out.number(it.value, width) }
    slots.forEach { out.typed(it.type, if (it.type == TEXT) it.width else width) }

    val root = reach(out.size, map, 0)
    out.align(root)
    out.offset(map, root)
    out.typed(MAP, width)
    out.number(root.toLong(), 1)
    return out.done()
}

/** The bytes a size or an offset of [n] takes. */
private fun widthOf(n: Int): Int = if (n <= 0xFF) 1 else if (n <= 0xFFFF) 2 else 4

private fun gap(at: Int, width: Int) = (width - at % width) % width

/** The bytes an offset back to [to] takes as element [index] of a vector that starts, aligned, at [from]. */
private fun reach(from: Int, to: Int, index: Int): Int =
    listOf(1, 2).firstOrNull { widthOf(from + gap(from, it) + index * it - to) <= it } ?: 4

private class FlexOut {
    private var held = ByteArray(256)
    var size = 0
        private set

    fun number(value: Long, width: Int) = repeat(width) { put((value shr (8 * it)).toByte()) }

    fun offset(to: Int, width: Int) = number((size - to).toLong(), width)

    // The type over the log2 of the width.
    fun typed(type: Int, width: Int) = put((type shl 2 or (width shr 1)).toByte())

    fun text(bytes: ByteArray) {
        bytes.forEach(::put)
        put(0)
    }

    fun align(width: Int) = repeat(gap(size, width)) { put(0) }

    fun done() = held.copyOf(size)

    private fun put(b: Byte) {
        if (size == held.size) held = held.copyOf(size * 2)
        held[size++] = b
    }
}
