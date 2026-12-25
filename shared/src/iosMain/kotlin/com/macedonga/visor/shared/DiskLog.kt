@file:OptIn(ExperimentalForeignApi::class)

package com.macedonga.visor.shared

import com.macedonga.visor.log.LogFile
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import platform.Foundation.NSData
import platform.Foundation.NSFileManager
import platform.Foundation.NSFileProtectionKey
import platform.Foundation.NSFileProtectionNone
import platform.Foundation.NSURL
import platform.Foundation.NSURLIsExcludedFromBackupKey
import platform.Foundation.dataWithContentsOfFile
import platform.posix.SEEK_SET
import platform.posix.fclose
import platform.posix.fflush
import platform.posix.fileno
import platform.posix.fopen
import platform.posix.fseek
import platform.posix.ftruncate
import platform.posix.fwrite

/** The event log's file at [path], left out of the iPhone's backups: it stays on this iPhone. */
internal class DiskLog(private val path: String) : LogFile {
    override fun read(): String = NSData.dataWithContentsOfFile(path)?.toByteArray()?.decodeToString().orEmpty()

    override fun write(at: Long, bytes: ByteArray) {
        val files = NSFileManager.defaultManager
        if (!files.fileExistsAtPath(path)) {
            // Without the usual protection: iOS can start Visor before the first unlock, and a log it cannot read then is lost.
            files.createFileAtPath(path, null, mapOf<Any?, Any?>(NSFileProtectionKey to NSFileProtectionNone))
            NSURL.fileURLWithPath(path).setResourceValue(true, NSURLIsExcludedFromBackupKey, null)
        }
        val file = fopen(path, "r+b") ?: error("could not open the log")
        try {
            fseek(file, at.convert(), SEEK_SET)
            val size = bytes.size
            check(size == 0 || bytes.usePinned { fwrite(it.addressOf(0), 1.convert(), size.convert(), file) }.toInt() == size) { "the log was not written whole" }
            fflush(file)
            ftruncate(fileno(file), at + size)
        } finally {
            fclose(file)
        }
    }
}
