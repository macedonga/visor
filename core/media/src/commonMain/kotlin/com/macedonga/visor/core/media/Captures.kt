package com.macedonga.visor.core.media

import com.macedonga.visor.core.session.DataXConnection

/** svc18, media management: lists the captures and re-queues one onto airship. */
const val SVC_MEDIA = 18

private const val MT_ENUMERATE = 1
const val MT_CAPTURE = 6
const val MT_LIST_DONE = 2
private const val MT_DELETE = 3
const val MT_DELETE_OK = 4
const val MT_DELETE_FAIL = 5
private const val MT_ASSET_REQUEST = 0x83
const val MT_ASSET_OK = 0x84
const val MT_ASSET_GONE = 0x85
private const val MT_LINK_CHANGE = 0x86
const val MT_LINK_CHANGE_OK = 0x87
const val MT_CAPTURE_GONE = 0x82

/** Link type 1 is the RFCOMM link already up. The glasses accept 1, 3 and 7. */
const val LINK_BLUETOOTH = 1

/** Ask for the capture list. Each capture comes back on its own as [MT_CAPTURE]. */
suspend fun enumerateCaptures(connection: DataXConnection) = request(connection, MT_ENUMERATE, ByteArray(0))

/** Put a whole capture back on the airship queue for [linkType]: payload `<handle>:<linkType>`. */
suspend fun requestCapture(connection: DataXConnection, handle: String, linkType: Int = LINK_BLUETOOTH) =
    request(connection, MT_LINK_CHANGE, "$handle:$linkType".encodeToByteArray())

/** Queue one asset of a capture: payload `<handle>:<assetId>`. Used for previews, which ride on Bluetooth. */
suspend fun requestAsset(connection: DataXConnection, handle: String, assetId: String) =
    request(connection, MT_ASSET_REQUEST, "$handle:$assetId".encodeToByteArray())

/**
 * Delete a capture from the glasses, as the Meta app does once it has one: payload `<handle>`. They answer
 * [MT_DELETE_OK] with the handle, or [MT_DELETE_FAIL] with `<handle>:<reason>`.
 */
suspend fun deleteCapture(connection: DataXConnection, handle: String) = request(connection, MT_DELETE, handle.encodeToByteArray())

private suspend fun request(connection: DataXConnection, type: Int, payload: ByteArray) =
    connection.sendOnService(SVC_MEDIA, type, payload)

/** One [MT_CAPTURE] flatbuffer, read without a schema: every string, table and vector is checked before use. */
fun parseCapture(payload: ByteArray): Capture? {
    if (payload.size < 4) return null
    val f = Flat(payload)
    val root = f.u32(0)
    if (!f.isTable(root)) return null
    val info = f.field(root.toInt(), 4)?.let(f::target) ?: return null
    if (!f.isTable(info.toLong())) return null
    val handle = f.field(info, 4)?.let(f::string)?.takeIf { it.isNotEmpty() } ?: return null
    val assets = f.field(info, 10)?.let(f::tables).orEmpty().mapNotNull { pos ->
        val id = f.field(pos, 4)?.let(f::string)?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
        Asset(id, f.number(f.field(pos, 6)), f.number(f.field(pos, 12)))
    }
    val meta = f.field(info, 12)?.let(f::target)?.takeIf { f.isTable(it.toLong()) }
    val timestamp = meta?.let { f.number(f.field(it, 4), wide = true) } ?: 0L
    // The capture's aspect ratio, a byte: 0 portrait 3:4, 1 landscape 4:3.
    val landscape = meta?.let { f.byte(f.field(it, 34)) } == 1
    // The capture's video settings, a table: 4 the stabilization, 6 the resolution mode.
    val video = meta?.let { f.field(it, 32) }?.let(f::target)?.takeIf { f.isTable(it.toLong()) }
    val steadiness = video?.let { f.byte(f.field(it, 4)) } ?: 0
    return Capture(handle, f.number(f.field(info, 8)), assets, timestamp, landscape, steadiness)
}

/** A flatbuffer read by its own vtables. Its numbers are little-endian. */
private class Flat(private val b: ByteArray) {
    private fun fits(o: Long, need: Int = 0) = o >= 0 && o + need <= b.size
    private fun u16(o: Int) = (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)
    private fun i32(o: Int) = u16(o) or (u16(o + 2) shl 16)
    fun u32(o: Int) = i32(o).toLong() and 0xFFFFFFFFL

    /** (vtable offset, vtable size) when [pos] holds a table. */
    private fun vtable(pos: Long): Pair<Int, Int>? {
        if (!fits(pos, 4)) return null
        val vt = pos - i32(pos.toInt())
        if (!fits(vt, 4)) return null
        val vtSize = u16(vt.toInt())
        val tableSize = u16(vt.toInt() + 2)
        if (vtSize < 4 || vtSize % 2 != 0 || !fits(vt, vtSize)) return null
        if (tableSize < 4 || !fits(pos, tableSize)) return null
        return vt.toInt() to vtSize
    }

    fun isTable(pos: Long) = vtable(pos) != null

    fun field(pos: Int, slot: Int): Int? {
        val (vt, vtSize) = vtable(pos.toLong()) ?: return null
        val index = (slot - 4) / 2
        if (index < 0 || 4 + index * 2 + 2 > vtSize) return null
        val offset = u16(vt + 4 + index * 2)
        if (offset == 0 || !fits(pos.toLong() + offset)) return null
        return pos + offset
    }

    fun target(fp: Int): Int? {
        if (!fits(fp.toLong(), 4)) return null
        val o = fp + u32(fp)
        return if (fits(o, 4)) o.toInt() else null
    }

    fun string(fp: Int): String? {
        val o = target(fp) ?: return null
        val n = u32(o)
        // Flatbuffers always writes a NUL after a string, which rules out a number posing as a length.
        if (n > 8192 || !fits(o + 4L, n.toInt() + 1) || b[o + 4 + n.toInt()] != 0.toByte()) return null
        return try {
            b.decodeToString(o + 4, o + 4 + n.toInt(), throwOnInvalidSequence = true)
        } catch (_: CharacterCodingException) {
            null
        }
    }

    fun tables(fp: Int): List<Int> {
        val o = target(fp) ?: return emptyList()
        val n = u32(o)
        if (n == 0L || n > 4096 || !fits(o + 4L, n.toInt() * 4)) return emptyList()
        return (0 until n.toInt()).map { k ->
            val element = o + 4 + k * 4
            val table = element + u32(element)
            if (!isTable(table)) return emptyList()
            table.toInt()
        }
    }

    fun byte(fp: Int?): Int = if (fp != null && fits(fp.toLong(), 1)) b[fp].toInt() and 0xFF else 0

    fun number(fp: Int?, wide: Boolean = false): Long = when {
        fp == null -> 0
        wide && fits(fp.toLong(), 8) -> u32(fp) or (u32(fp + 4) shl 32)
        fits(fp.toLong(), 4) -> u32(fp)
        else -> 0
    }
}
