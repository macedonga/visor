package com.macedonga.visor.core.identity.language

import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.ensureActive

actual object PackFiles {
    actual fun length(path: String): Long? = File(path).takeIf { it.exists() }?.length()

    actual fun delete(path: String) {
        File(path).delete()
    }

    actual fun rename(from: String, to: String): Boolean = File(from).renameTo(File(to))

    actual fun makeDir(dir: String) {
        File(dir).mkdirs()
    }

    actual fun names(dir: String): List<String> = File(dir).list()?.toList().orEmpty()
    actual fun freeSpace(dir: String): Long = File(dir).absoluteFile.usableSpace

    actual fun sha256(path: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        File(path).inputStream().use { input ->
            val buffer = ByteArray(1024 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().toHexString()
    }
}

internal actual suspend fun httpGetToFile(url: String, path: String, from: Long, onBytes: (Long) -> Unit): Int {
    val c = URL(url).openConnection() as HttpURLConnection
    try {
        c.connectTimeout = 30_000
        c.readTimeout = 60_000
        if (from > 0) c.setRequestProperty("Range", "bytes=$from-")
        val status = c.responseCode
        if (status != 206 && status != 200) return status
        var have = if (status == 206) from else 0L
        onBytes(have)
        FileOutputStream(File(path), have > 0).use { out ->
            c.inputStream.use { input ->
                val buffer = ByteArray(256 * 1024)
                while (true) {
                    coroutineContext.ensureActive()
                    val n = input.read(buffer)
                    if (n < 0) break
                    out.write(buffer, 0, n)
                    have += n
                    onBytes(have)
                }
            }
        }
        return status
    } finally {
        c.disconnect()
    }
}

internal actual fun oneDecimal(value: Double): String = "%.1f".format(value)
