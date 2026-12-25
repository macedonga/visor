package com.macedonga.visor.core.media

import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

internal actual fun zipEntries(file: DiskFile, paths: Set<String>): Map<String, ByteArray> = ZipFile(file).use { z ->
    paths.mapNotNull { path -> z.getEntry(path)?.let { e -> path to z.getInputStream(e).use { it.readBytes() } } }.toMap()
}

internal actual fun zipOf(entries: List<Pair<String, ByteArray?>>): ByteArray = ByteArrayOutputStream().also { bytes ->
    ZipOutputStream(bytes).use { z ->
        for ((name, data) in entries) {
            z.putNextEntry(ZipEntry(name))
            data?.let(z::write)
            z.closeEntry()
        }
    }
}.toByteArray()

internal actual class ArchiveClock actual constructor(pattern: String, now: Long, local: Boolean) {
    private val fmt = SimpleDateFormat(pattern, Locale.US).apply {
        val own = TimeZone.getDefault()
        timeZone = if (local || own.getOffset(now) > 0) own else TimeZone.getTimeZone("UTC")
    }

    actual fun format(at: Long): String = fmt.format(Date(at))

    actual fun parse(text: String): Long? = fmt.parse(text)?.time
}
