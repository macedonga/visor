@file:OptIn(ExperimentalForeignApi::class)

package com.macedonga.visor.core.media

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.usePinned
import platform.Foundation.NSDate
import platform.Foundation.NSDateFormatter
import platform.Foundation.NSLocale
import platform.Foundation.NSTimeZone
import platform.Foundation.dateWithTimeIntervalSince1970
import platform.Foundation.localTimeZone
import platform.Foundation.timeIntervalSince1970
import platform.Foundation.timeZoneWithName
import platform.zlib.ZLIB_VERSION
import platform.zlib.Z_DEFAULT_COMPRESSION
import platform.zlib.Z_DEFAULT_STRATEGY
import platform.zlib.Z_DEFLATED
import platform.zlib.Z_FINISH
import platform.zlib.Z_OK
import platform.zlib.Z_STREAM_END
import platform.zlib.crc32
import platform.zlib.deflate
import platform.zlib.deflateBound
import platform.zlib.deflateEnd
import platform.zlib.deflateInit2_
import platform.zlib.inflate
import platform.zlib.inflateEnd
import platform.zlib.inflateInit2_
import platform.zlib.z_stream

/** A zip that does not read. */
class ZipProblem(message: String) : Exception(message)

internal actual fun zipEntries(file: DiskFile, paths: Set<String>): Map<String, ByteArray> {
    val zip = file.bytes()
    // The end of the central directory, within the last 64 KB and its own 22 bytes.
    var end = zip.size - 22
    val first = maxOf(0, zip.size - 22 - 0xFFFF)
    while (end >= first && zip.u32(end) != END_SIGNATURE) end--
    if (end < first) throw ZipProblem("${file.getName()} is not a zip")
    val count = zip.u16(end + 10)
    var at = zip.u32(end + 16).toInt()
    val out = HashMap<String, ByteArray>()
    repeat(count) {
        if (at + 46 > zip.size || zip.u32(at) != CENTRAL_SIGNATURE) throw ZipProblem("${file.getName()} has a broken directory")
        val method = zip.u16(at + 10)
        val packed = zip.u32(at + 20).toInt()
        val size = zip.u32(at + 24).toInt()
        val nameLength = zip.u16(at + 28)
        val name = zip.decodeToString(at + 46, at + 46 + nameLength)
        if (name in paths) {
            val local = zip.u32(at + 42).toInt()
            val data = local + 30 + zip.u16(local + 26) + zip.u16(local + 28)
            if (data + packed > zip.size) throw ZipProblem("$name runs past the end of ${file.getName()}")
            val raw = zip.copyOfRange(data, data + packed)
            out[name] = when (method) {
                STORED -> raw
                DEFLATED -> inflateRaw(raw, size)
                else -> throw ZipProblem("$name is packed with method $method")
            }
        }
        at += 46 + nameLength + zip.u16(at + 30) + zip.u16(at + 32)
    }
    return out
}

internal actual fun zipOf(entries: List<Pair<String, ByteArray?>>): ByteArray {
    val out = ByteRun(1024)
    val central = ByteRun(256)
    for ((name, data) in entries) {
        val path = name.encodeToByteArray()
        val bytes = data ?: ByteArray(0)
        val packed = if (data == null) bytes else deflateRaw(bytes)
        val method = if (data == null) STORED else DEFLATED
        val crc = crcOf(bytes)
        val offset = out.size
        // Version 2.0, no flags, a 1980 date: the glasses go by the archive's name, not its entries' times.
        fun header(into: ByteRun) {
            into.u16(20); into.u16(0); into.u16(method); into.u16(0); into.u16(0x21)
            into.u32(crc); into.u32(packed.size.toLong()); into.u32(bytes.size.toLong()); into.u16(path.size)
        }
        out.u32(LOCAL_SIGNATURE)
        header(out)
        out.u16(0)
        out.write(path)
        out.write(packed)
        central.u32(CENTRAL_SIGNATURE)
        central.u16(20)
        header(central)
        central.u16(0); central.u16(0); central.u16(0); central.u16(0)
        central.u32(if (data == null) 0x10L else 0L)
        central.u32(offset.toLong())
        central.write(path)
    }
    val directory = out.size
    out.write(central.toByteArray())
    out.u32(END_SIGNATURE)
    out.u16(0); out.u16(0); out.u16(entries.size); out.u16(entries.size)
    out.u32(central.size.toLong()); out.u32(directory.toLong()); out.u16(0)
    return out.toByteArray()
}

private const val LOCAL_SIGNATURE = 0x04034b50L
private const val CENTRAL_SIGNATURE = 0x02014b50L
private const val END_SIGNATURE = 0x06054b50L
private const val STORED = 0
private const val DEFLATED = 8

private fun ByteArray.u16(at: Int): Int = (this[at].toInt() and 0xFF) or ((this[at + 1].toInt() and 0xFF) shl 8)

private fun ByteArray.u32(at: Int): Long = (u16(at).toLong()) or (u16(at + 2).toLong() shl 16)

private fun ByteRun.u16(v: Int) {
    write(v)
    write(v ushr 8)
}

private fun ByteRun.u32(v: Long) {
    u16(v.toInt() and 0xFFFF)
    u16((v ushr 16).toInt() and 0xFFFF)
}

private fun crcOf(bytes: ByteArray): Long =
    if (bytes.isEmpty()) 0L else bytes.usePinned { crc32(0u, it.addressOf(0).reinterpret(), bytes.size.convert()).toLong() }

// Raw DEFLATE, as zips carry it: no zlib header, a window of 2^15.
private fun inflateRaw(raw: ByteArray, size: Int): ByteArray = memScoped {
    val out = ByteArray(size)
    if (size == 0 || raw.isEmpty()) return out
    val z = alloc<z_stream>()
    z.zalloc = null
    z.zfree = null
    z.opaque = null
    raw.usePinned { input ->
        out.usePinned { output ->
            z.next_in = input.addressOf(0).reinterpret()
            z.avail_in = raw.size.convert()
            z.next_out = output.addressOf(0).reinterpret()
            z.avail_out = size.convert()
            if (inflateInit2_(z.ptr, -15, ZLIB_VERSION, sizeOf<z_stream>().toInt()) != Z_OK) throw ZipProblem("no inflater")
            val result = inflate(z.ptr, Z_FINISH)
            inflateEnd(z.ptr)
            if (result != Z_STREAM_END) throw ZipProblem("a part does not inflate ($result)")
        }
    }
    out
}

private fun deflateRaw(data: ByteArray): ByteArray = memScoped {
    val z = alloc<z_stream>()
    z.zalloc = null
    z.zfree = null
    z.opaque = null
    if (deflateInit2_(z.ptr, Z_DEFAULT_COMPRESSION, Z_DEFLATED, -15, 8, Z_DEFAULT_STRATEGY, ZLIB_VERSION, sizeOf<z_stream>().toInt()) != Z_OK) {
        throw ZipProblem("no deflater")
    }
    val out = ByteArray(deflateBound(z.ptr, data.size.convert()).toInt() + 16)
    val result = out.usePinned { output ->
        z.next_out = output.addressOf(0).reinterpret()
        z.avail_out = out.size.convert()
        if (data.isEmpty()) {
            z.next_in = null
            z.avail_in = 0u
            deflate(z.ptr, Z_FINISH)
        } else {
            data.usePinned { input ->
                z.next_in = input.addressOf(0).reinterpret()
                z.avail_in = data.size.convert()
                deflate(z.ptr, Z_FINISH)
            }
        }
    }
    val n = z.total_out.toInt()
    deflateEnd(z.ptr)
    if (result != Z_STREAM_END) throw ZipProblem("a part does not deflate ($result)")
    out.copyOf(n)
}

internal actual class ArchiveClock actual constructor(pattern: String, now: Long, local: Boolean) {
    private val fmt = NSDateFormatter().apply {
        locale = NSLocale("en_US_POSIX")
        dateFormat = pattern
        val own = NSTimeZone.localTimeZone
        timeZone = if (local || own.secondsFromGMTForDate(NSDate.dateWithTimeIntervalSince1970(now / 1000.0)) > 0) own else NSTimeZone.timeZoneWithName("UTC")!!
    }

    actual fun format(at: Long): String = fmt.stringFromDate(NSDate.dateWithTimeIntervalSince1970(at / 1000.0))

    actual fun parse(text: String): Long? = fmt.dateFromString(text)?.let { (it.timeIntervalSince1970 * 1000).toLong() }
}
