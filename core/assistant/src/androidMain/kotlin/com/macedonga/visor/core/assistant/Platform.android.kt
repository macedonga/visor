package com.macedonga.visor.core.assistant

import android.content.res.Resources
import android.icu.text.Transliterator
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.text.Normalizer
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Collections
import java.util.concurrent.CopyOnWriteArrayList
import java.util.zip.GZIPInputStream
import java.util.zip.Inflater
import kotlin.concurrent.thread
import kotlin.contracts.ExperimentalContracts
import kotlin.contracts.InvocationKind
import kotlin.contracts.contract
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.io.copyTo as ioCopyTo
import kotlin.io.deleteRecursively as ioDeleteRecursively
import kotlin.io.readBytes as ioReadBytes
import kotlin.io.readText as ioReadText
import kotlin.io.writeBytes as ioWriteBytes
import kotlin.io.writeText as ioWriteText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

actual typealias Locale = java.util.Locale

actual fun localeOf(tag: String): Locale = java.util.Locale.forLanguageTag(tag)

actual val Locale.language: String get() = getLanguage()

internal actual fun systemLocale(): Locale? = Resources.getSystem().configuration.locales[0]

actual typealias LocalDate = java.time.LocalDate

actual fun dayOf(epochMillis: Long): LocalDate = Instant.ofEpochMilli(epochMillis).atZone(ZoneId.systemDefault()).toLocalDate()

actual fun parseDay(text: String): LocalDate = java.time.LocalDate.parse(text)

internal actual fun epochAt(day: LocalDate, minute: Int, zone: String): Long =
    day.atTime(minute / 60, minute % 60).atZone(if (zone.isEmpty()) ZoneId.systemDefault() else ZoneId.of(zone)).toInstant().toEpochMilli()

internal actual fun formatTime(epochMillis: Long, pattern: String): String =
    Instant.ofEpochMilli(epochMillis).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern(pattern, java.util.Locale.ENGLISH))

internal actual fun epochSecondsOf(iso: String): Long = Instant.parse(iso).epochSecond

internal actual fun monoNanos(): Long = System.nanoTime()

internal actual fun String.nfc(): String = Normalizer.normalize(this, Normalizer.Form.NFC)

internal actual fun String.nfd(): String = Normalizer.normalize(this, Normalizer.Form.NFD)

private val toLatin: Transliterator? by lazy {
    runCatching { Transliterator.getInstance("Any-Latin; NFD; [:Nonspacing Mark:] Remove; Latin-ASCII") }.getOrNull()
}

internal actual fun String.latin(): String = toLatin?.transliterate(this) ?: this

actual typealias File = java.io.File

actual val File.name: String get() = getName()
actual val File.path: String get() = getPath()
actual val File.parentFile: File? get() = getParentFile()
actual fun File.readBytes(): ByteArray = ioReadBytes()
actual fun File.writeBytes(array: ByteArray) = ioWriteBytes(array)
actual fun File.readText(): String = ioReadText()

internal actual fun File.readAt(at: Long, count: Int): ByteArray = RandomAccessFile(this, "r").use {
    it.seek(at)
    val out = ByteArray(minOf(count.toLong(), it.length() - at).coerceAtLeast(0).toInt())
    it.readFully(out)
    out
}

internal actual fun File.writeAt(at: Long, bytes: ByteArray) = RandomAccessFile(this, "rw").use {
    it.seek(at)
    it.write(bytes)
}

actual fun File.writeText(text: String) = ioWriteText(text)
actual fun File.copyTo(target: File, overwrite: Boolean): File = ioCopyTo(target, overwrite)
actual fun File.deleteRecursively(): Boolean = ioDeleteRecursively()

actual typealias Prefs = android.content.SharedPreferences

internal actual fun resourceBytes(name: String): ByteArray? = Assistant::class.java.getResourceAsStream(name)?.use { it.ioReadBytes() }

@OptIn(ExperimentalContracts::class)
internal actual inline fun <T> synchronized(lock: Any, block: () -> T): T {
    contract { callsInPlace(block, InvocationKind.EXACTLY_ONCE) }
    return kotlin.synchronized(lock, block)
}

actual typealias ConcurrentHashMap<K, V> = java.util.concurrent.ConcurrentHashMap<K, V>

internal actual fun <T : Any> concurrentSet(): MutableSet<T> = Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap())

internal actual fun <T> concurrentList(): MutableList<T> = CopyOnWriteArrayList()

actual typealias AtomicInteger = java.util.concurrent.atomic.AtomicInteger

actual typealias ByteArrayOutputStream = java.io.ByteArrayOutputStream

internal actual fun inflate(data: ByteArray): ByteArray {
    val inflater = Inflater()
    inflater.setInput(data)
    val out = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    try {
        while (!inflater.finished()) {
            val n = inflater.inflate(buffer)
            if (n == 0 && (inflater.needsInput() || inflater.needsDictionary())) break
            out.write(buffer, 0, n)
        }
    } finally {
        inflater.end()
    }
    return out.toByteArray()
}

internal actual fun gunzip(data: ByteArray): ByteArray = GZIPInputStream(data.inputStream()).use { it.ioReadBytes() }

// A blocking read ignores cancellation, so the connection is closed under it.
internal actual suspend fun speechHttp(
    url: String, headers: Map<String, String>, body: ByteArray?, connectMs: Int, readMs: Int, waitMs: Long,
): HttpAnswer {
    val holder = arrayOfNulls<HttpURLConnection>(1)
    return speechBoundedSuspend(waitMs, abandon = { holder[0]?.disconnect() }) {
        checkOnline()
        val http = URL(url).openConnection() as HttpURLConnection
        holder[0] = http
        try {
            if (body != null) http.requestMethod = "POST"
            http.connectTimeout = connectMs
            http.readTimeout = readMs
            http.instanceFollowRedirects = false
            headers.forEach(http::setRequestProperty)
            if (body != null) {
                http.doOutput = true
                http.outputStream.use { it.write(body) }
            }
            val code = http.responseCode
            val bytes = (if (code in 200..299) http.inputStream else http.errorStream)?.use { it.ioReadBytes() } ?: ByteArray(0)
            HttpAnswer(code, bytes)
        } finally {
            http.disconnect()
        }
    }
}

internal actual suspend fun http(
    url: String, headers: Map<String, String>, body: ByteArray?, connectMs: Int, readMs: Int, followRedirects: Boolean,
): HttpAnswer =
    suspendCancellableCoroutine { call ->
        checkOnline()
        val http = URL(url).openConnection() as HttpURLConnection
        // disconnect can wait on the read it ends, so not on the cancelling thread.
        call.invokeOnCancellation { thread { http.disconnect() } }
        try {
            if (body != null) http.requestMethod = "POST"
            http.connectTimeout = connectMs
            http.readTimeout = readMs
            if (body != null) http.doOutput = true
            if (!followRedirects) http.instanceFollowRedirects = false
            headers.forEach(http::setRequestProperty)
            if (body != null) http.outputStream.use { it.write(body) }
            val code = http.responseCode
            val bytes = (if (code in 200..299) http.inputStream else http.errorStream)?.use { it.ioReadBytes() } ?: ByteArray(0)
            call.resume(HttpAnswer(code, bytes))
        } catch (error: Exception) {
            call.resumeWithException(error)
        } finally {
            http.disconnect()
        }
    }

internal actual suspend fun <T> httpLines(
    url: String, headers: Map<String, String>, body: ByteArray, connectMs: Int, readMs: Int, read: suspend (code: Int, line: suspend () -> String?) -> T,
): T = coroutineScope {
    checkOnline()
    val http = URL(url).openConnection() as HttpURLConnection
    val finished = java.util.concurrent.atomic.AtomicBoolean(false)
    // disconnect can wait on the read it ends, so not on the cancelling thread.
    val watcher = launch { try { awaitCancellation() } finally { if (!finished.get()) thread { http.disconnect() } } }
    try {
        withContext(Dispatchers.IO) {
            http.requestMethod = "POST"
            http.connectTimeout = connectMs
            http.readTimeout = readMs
            http.doOutput = true
            headers.forEach(http::setRequestProperty)
            http.outputStream.use { it.write(body) }
            val code = http.responseCode
            val reader = (if (code in 200..299) http.inputStream else http.errorStream)?.bufferedReader()
            try {
                read(code) { reader?.readLine() }
            } finally {
                reader?.close()
            }
        }
    } finally {
        finished.set(true)
        watcher.cancel()
        http.disconnect()
    }
}
