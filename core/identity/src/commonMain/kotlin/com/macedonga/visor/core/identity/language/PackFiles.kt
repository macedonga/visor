package com.macedonga.visor.core.identity.language

/** The files a pack's download is kept in until the glasses have it, by path. */
expect object PackFiles {
    /** Null when there is no such file. */
    fun length(path: String): Long?
    fun delete(path: String)

    /** [from] takes [to]'s place. */
    fun rename(from: String, to: String): Boolean
    fun makeDir(dir: String)

    /** The names of the files in [dir]. */
    fun names(dir: String): List<String>
    fun freeSpace(dir: String): Long

    /** The file's SHA-256 in lowercase hex. */
    fun sha256(path: String): String
}

/**
 * GET [url] into the file at [path], asking for the bytes after [from] when there are some. The status: 206 when the
 * bytes went after those the file had, 200 when the file was written from its start, else nothing was written.
 * [onBytes] hears how many bytes the file holds as they come.
 */
internal expect suspend fun httpGetToFile(url: String, path: String, from: Long, onBytes: (Long) -> Unit): Int

/** [value] with one digit after the point, as the phone's language writes it. */
internal expect fun oneDecimal(value: Double): String
