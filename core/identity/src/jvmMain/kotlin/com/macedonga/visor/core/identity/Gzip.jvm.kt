package com.macedonga.visor.core.identity

import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream

internal actual fun gzip(data: ByteArray): ByteArray {
    val out = ByteArrayOutputStream()
    GZIPOutputStream(out).use { it.write(data) }
    return out.toByteArray()
}
