package com.macedonga.visor.desktop

import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * The app's own log, a text file beside its other data: what the link found, what failed and why. It stays on this
 * computer and is there to be read when something does not work. Never a code or a key.
 */
class Journal(private val file: File) {
    @Synchronized
    fun add(line: String) {
        try {
            file.parentFile?.mkdirs()
            // Kept small: past the limit the older half goes.
            if (file.length() > LIMIT) file.writeText(file.readText().takeLast(LIMIT.toInt() / 2).substringAfter('\n'))
            file.appendText("${STAMP.format(LocalDateTime.now())}  $line\n")
        } catch (e: Exception) {
            // A log that cannot be written must not take the app with it.
        }
    }

    fun add(what: String, error: Throwable) {
        add(what + ": " + StringWriter().also { error.printStackTrace(PrintWriter(it)) }.toString().trim())
    }

    private companion object {
        const val LIMIT = 512 * 1024L
        val STAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS")
    }
}
