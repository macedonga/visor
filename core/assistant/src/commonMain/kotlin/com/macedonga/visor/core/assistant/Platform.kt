package com.macedonga.visor.core.assistant

// What the assistant's common code asks of the platform. On Android each class here is the JVM's or Android's own, so
// its requests, its files and its timing are what they were. An iPhone has small ones of its own (Platform.ios.kt).

// --- language and time -----------------------------------------------------

/** A language, perhaps with its country: what a BCP 47 tag such as "it-IT" names. */
expect class Locale {
    fun toLanguageTag(): String

    /** The language's name, and the language and country's, in [inLocale]'s words. */
    fun getDisplayLanguage(inLocale: Locale): String
    fun getDisplayName(inLocale: Locale): String
}

/** The language [tag] names; one with an empty [language] when it names none. */
expect fun localeOf(tag: String): Locale

/** "it" of "it-IT". */
expect val Locale.language: String

internal val ENGLISH: Locale get() = localeOf("en")

/** The language the phone is set to, not the app; null when it says none. */
internal expect fun systemLocale(): Locale?

/** A day of the calendar. Its text is "2026-12-21". */
expect class LocalDate

/** The day [epochMillis] falls on, by this phone's clock. */
expect fun dayOf(epochMillis: Long): LocalDate

/** The day "2026-12-21" names. Throws when it names none. */
expect fun parseDay(text: String): LocalDate

/**
 * When the clock shows [minute], in minutes since midnight, on [day]: this phone's clock, or the one of [zone], a name
 * such as "Europe/Rome". An hour the clocks skip counts on past it. Throws when no zone has that name.
 */
internal expect fun epochAt(day: LocalDate, minute: Int, zone: String = ""): Long

/** [epochMillis] by this phone's clock, in English, after a pattern such as "EEEE d MMMM yyyy, HH:mm". */
internal expect fun formatTime(epochMillis: Long, pattern: String): String

/** The seconds since 1970 of an ISO 8601 instant such as "2025-02-19T00:00:00Z". Throws when it is none. */
internal expect fun epochSecondsOf(iso: String): Long

/** Nanoseconds on a clock that only runs forward: the phone's uptime. */
internal expect fun monoNanos(): Long

/** [this] composed (NFC) and decomposed (NFD), as Unicode orders an accent and its letter. */
internal expect fun String.nfc(): String
internal expect fun String.nfd(): String

/** [this] in plain Latin letters, whatever alphabet it is in; as it is when the phone cannot. Slow the first time. */
internal expect fun String.latin(): String

// --- files and settings ----------------------------------------------------

/** A file or a folder, by its path. */
expect class File(pathname: String) {
    constructor(parent: File?, child: String)

    fun exists(): Boolean
    fun mkdirs(): Boolean
    fun delete(): Boolean
    fun renameTo(dest: File): Boolean
    fun length(): Long

    /** The files in this folder; null when it is none. */
    fun listFiles(): Array<File>?
}

expect val File.name: String
expect val File.path: String
expect val File.parentFile: File?
expect fun File.readBytes(): ByteArray
expect fun File.writeBytes(array: ByteArray)
expect fun File.readText(): String

/** Up to [count] bytes from [at] on; fewer at the end, none past it. Throws when the file cannot be read. */
internal expect fun File.readAt(at: Long, count: Int): ByteArray

/** [bytes] at [at] over what is there, the file growing as needed. Throws when they cannot be written. */
internal expect fun File.writeAt(at: Long, bytes: ByteArray)
expect fun File.writeText(text: String)
expect fun File.copyTo(target: File, overwrite: Boolean): File
expect fun File.deleteRecursively(): Boolean

/** Small settings kept across launches: SharedPreferences on Android, the user defaults on an iPhone. */
expect interface Prefs {
    fun getString(key: String, defValue: String?): String?
    fun getBoolean(key: String, defValue: Boolean): Boolean
    fun getInt(key: String, defValue: Int): Int
    fun getLong(key: String, defValue: Long): Long
    fun getStringSet(key: String, defValues: Set<String>?): Set<String>?
    fun edit(): Editor

    /** Nothing is kept until [apply] or [commit]. */
    interface Editor {
        fun putString(key: String, value: String?): Editor
        fun putBoolean(key: String, value: Boolean): Editor
        fun putInt(key: String, value: Int): Editor
        fun putLong(key: String, value: Long): Editor
        fun putStringSet(key: String, values: Set<String>?): Editor
        fun remove(key: String): Editor
        fun apply()
        fun commit(): Boolean
    }
}

/** A file packed with the assistant's code (events.tsv, varm_template.bin); null when it is missing. */
internal expect fun resourceBytes(name: String): ByteArray?

// --- threads ---------------------------------------------------------------

/** As the JVM's: [block] runs while no other thread is in a block on the same [lock]. */
internal expect inline fun <T> synchronized(lock: Any, block: () -> T): T

/** A map several threads may read and change at once. */
expect class ConcurrentHashMap<K, V>() : MutableMap<K, V> {
    /** [value] goes in only when [key] has none; the value it had, else null. */
    fun putIfAbsent(key: K, value: V): V?
}

/** As the JVM's for a concurrent map: when two threads ask at once, both get the one value that went in. */
internal inline fun <K, V : Any> ConcurrentHashMap<K, V>.getOrPut(key: K, defaultValue: () -> V): V =
    this[key] ?: defaultValue().let { default -> putIfAbsent(key, default) ?: default }

/** A set several threads may change at once. */
internal expect fun <T : Any> concurrentSet(): MutableSet<T>

/** A list several threads may read while another adds to it. */
internal expect fun <T> concurrentList(): MutableList<T>

expect class AtomicInteger(initialValue: Int) {
    fun getAndIncrement(): Int
}

// --- bytes and the network -------------------------------------------------

/** Bytes gathered into one array. */
expect class ByteArrayOutputStream() {
    fun write(b: ByteArray)
    fun reset()
    fun size(): Int
    fun toByteArray(): ByteArray
}

/** [value] as four bytes, the lowest first. */
internal fun le32(value: Int): ByteArray =
    byteArrayOf(value.toByte(), (value shr 8).toByte(), (value shr 16).toByte(), (value ushr 24).toByte())

/** The four bytes at [at] as an int, the lowest first ([le32At]) or the highest first ([be32At]). */
internal fun ByteArray.le32At(at: Int): Int =
    (this[at].toInt() and 0xFF) or ((this[at + 1].toInt() and 0xFF) shl 8) or ((this[at + 2].toInt() and 0xFF) shl 16) or (this[at + 3].toInt() shl 24)

internal fun ByteArray.be32At(at: Int): Int =
    (this[at].toInt() shl 24) or ((this[at + 1].toInt() and 0xFF) shl 16) or ((this[at + 2].toInt() and 0xFF) shl 8) or (this[at + 3].toInt() and 0xFF)

/** zlib's inflate: what [data] held, as far as it could be read. */
internal expect fun inflate(data: ByteArray): ByteArray

/** [data] out of its gzip. Throws when it is not gzip. */
internal expect fun gunzip(data: ByteArray): ByteArray

/** What a server answered: its status and the body, an error's too. */
internal class HttpAnswer(val code: Int, val bytes: ByteArray) {
    val text: String get() = bytes.decodeToString()
}

/**
 * One HTTP request: a POST of [body] when there is one, else a GET. Cancelling the coroutine ends the request. Throws
 * when no answer comes. Without [followRedirects] a redirect is the answer.
 */
internal expect suspend fun http(
    url: String, headers: Map<String, String>, body: ByteArray?, connectMs: Int, readMs: Int, followRedirects: Boolean = true,
): HttpAnswer

/** Speech-only HTTP. The waiter returns by [waitMs] even if the platform call stays blocked. */
internal expect suspend fun speechHttp(
    url: String, headers: Map<String, String>, body: ByteArray?, connectMs: Int, readMs: Int, waitMs: Long,
): HttpAnswer

/**
 * A POST of [body] whose answer is read as it comes: [read] gets the status and the body's lines one by one, an
 * error's body too, and may stop before the end. Cancelling the coroutine ends the request. Throws when no answer comes.
 */
internal expect suspend fun <T> httpLines(
    url: String, headers: Map<String, String>, body: ByteArray, connectMs: Int, readMs: Int, read: suspend (code: Int, line: suspend () -> String?) -> T,
): T
