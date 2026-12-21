@file:OptIn(ExperimentalForeignApi::class)

package com.macedonga.visor.core.identity

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import platform.zlib.Z_DEFAULT_COMPRESSION
import platform.zlib.Z_DEFAULT_STRATEGY
import platform.zlib.Z_DEFLATED
import platform.zlib.Z_FINISH
import platform.zlib.Z_OK
import platform.zlib.Z_STREAM_END
import platform.zlib.deflate
import platform.zlib.deflateEnd
import platform.zlib.deflateInit2
import platform.zlib.z_stream

internal actual fun gzip(data: ByteArray): ByteArray = memScoped {
    val stream = alloc<z_stream>()
    // 15 + 16 requests a standard gzip header and trailer.
    val init = deflateInit2(stream.ptr, Z_DEFAULT_COMPRESSION, Z_DEFLATED, 15 + 16, 8, Z_DEFAULT_STRATEGY)
    check(init == Z_OK) { "zlib deflateInit2 failed ($init)" }
    val out = mutableListOf<ByteArray>()
    val chunk = ByteArray(4096)
    try {
        data.usePinned { input ->
            if (data.isNotEmpty()) {
                stream.next_in = input.addressOf(0).reinterpret()
                stream.avail_in = data.size.convert()
            }
            while (true) {
                val status = chunk.usePinned { buf ->
                    stream.next_out = buf.addressOf(0).reinterpret()
                    stream.avail_out = chunk.size.convert()
                    deflate(stream.ptr, Z_FINISH)
                }
                val produced = chunk.size - stream.avail_out.toInt()
                if (produced > 0) out += chunk.copyOf(produced)
                if (status == Z_STREAM_END) break
                check(status == Z_OK) { "zlib deflate failed ($status)" }
            }
        }
    } finally {
        deflateEnd(stream.ptr)
    }
    val total = out.sumOf { it.size }
    val result = ByteArray(total)
    var at = 0
    for (part in out) {
        part.copyInto(result, at)
        at += part.size
    }
    result
}
