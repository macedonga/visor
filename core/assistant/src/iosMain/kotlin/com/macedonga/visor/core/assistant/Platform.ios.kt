@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)

package com.macedonga.visor.core.assistant

import com.macedonga.visor.core.protocol.Monitor
import com.macedonga.visor.core.transport.IOException
import kotlin.contracts.ExperimentalContracts
import kotlin.contracts.InvocationKind
import kotlin.contracts.contract
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.experimental.ExperimentalNativeApi
import kotlin.native.identityHashCode
import kotlin.native.ref.WeakReference
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.suspendCancellableCoroutine
import platform.Foundation.NSBundle
import platform.Foundation.NSCalendar
import platform.Foundation.NSCalendarIdentifierGregorian
import platform.Foundation.NSCalendarUnitDay
import platform.Foundation.NSCalendarUnitMonth
import platform.Foundation.NSCalendarUnitYear
import platform.Foundation.NSData
import platform.Foundation.NSDate
import platform.Foundation.NSDateComponents
import platform.Foundation.NSDateFormatter
import platform.Foundation.NSFileManager
import platform.Foundation.NSHTTPURLResponse
import platform.Foundation.NSISO8601DateFormatter
import platform.Foundation.NSLocale
import platform.Foundation.NSMutableURLRequest
import platform.Foundation.NSProcessInfo
import platform.Foundation.NSLock
import platform.Foundation.NSRecursiveLock
import platform.Foundation.NSString
import platform.Foundation.NSTimeZone
import platform.Foundation.NSURL
import platform.Foundation.NSURLRequest
import platform.Foundation.NSURLSession
import platform.Foundation.NSURLSessionConfiguration
import platform.Foundation.NSURLSessionTask
import platform.Foundation.NSURLSessionTaskDelegateProtocol
import platform.Foundation.NSUserDefaults
import platform.Foundation.create
import platform.Foundation.dataTaskWithRequest
import platform.Foundation.dataWithContentsOfFile
import platform.Foundation.dateWithTimeIntervalSince1970
import platform.Foundation.decomposedStringWithCanonicalMapping
import platform.Foundation.localizedStringForLanguageCode
import platform.Foundation.localizedStringForLocaleIdentifier
import platform.Foundation.precomposedStringWithCanonicalMapping
import platform.Foundation.preferredLanguages
import platform.Foundation.setHTTPBody
import platform.Foundation.setHTTPMethod
import platform.Foundation.setValue
import platform.Foundation.stringByApplyingTransform
import platform.Foundation.timeIntervalSince1970
import platform.Foundation.timeZoneWithName
import platform.Foundation.writeToFile
import platform.darwin.NSObject
import platform.posix.SEEK_END
import platform.posix.SEEK_SET
import platform.posix.fclose
import platform.posix.fopen
import platform.posix.fread
import platform.posix.fseek
import platform.posix.ftell
import platform.posix.fwrite
import platform.posix.memcpy
import platform.posix.remove
import platform.posix.rename
import platform.zlib.Z_BUF_ERROR
import platform.zlib.Z_NEED_DICT
import platform.zlib.Z_NO_FLUSH
import platform.zlib.Z_OK
import platform.zlib.Z_STREAM_END
import platform.zlib.inflate as zInflate
import platform.zlib.inflateEnd
import platform.zlib.inflateInit2
import platform.zlib.z_stream

// The iPhone's side of Platform.kt, over Foundation and zlib.

// --- language and time -----------------------------------------------------

actual class Locale internal constructor(internal val tag: String) {
    private val id: String get() = tag.replace('-', '_')

    // As Java: a locale of no language is "und".
    actual fun toLanguageTag(): String = tag.ifEmpty { "und" }

    actual fun getDisplayLanguage(inLocale: Locale): String =
        NSLocale(localeIdentifier = inLocale.id).localizedStringForLanguageCode(language) ?: language

    actual fun getDisplayName(inLocale: Locale): String = NSLocale(localeIdentifier = inLocale.id).localizedStringForLocaleIdentifier(id)

    override fun equals(other: Any?): Boolean = other is Locale && other.tag == tag
    override fun hashCode(): Int = tag.hashCode()
    override fun toString(): String = id
}

// The language in lowercase, a script with its capital and a country in capitals, as Java writes a tag.
actual fun localeOf(tag: String): Locale {
    val parts = tag.trim().split('-', '_').filter { it.isNotEmpty() }
    val language = parts.firstOrNull()?.lowercase()?.takeIf { it.length in 2..3 && it != "und" && it.all { c -> c in 'a'..'z' } }
        ?: return Locale("")
    val rest = parts.drop(1).map { part ->
        when (part.length) {
            4 -> part.lowercase().replaceFirstChar(Char::uppercaseChar)
            2 -> part.uppercase()
            else -> part
        }
    }
    return Locale((listOf(language) + rest).joinToString("-"))
}

actual val Locale.language: String get() = tag.substringBefore('-')

internal actual fun systemLocale(): Locale? = (NSLocale.preferredLanguages.firstOrNull() as? String)?.let(::localeOf)

actual class LocalDate internal constructor(internal val year: Int, internal val month: Int, internal val day: Int) {
    override fun equals(other: Any?): Boolean = other is LocalDate && other.year == year && other.month == month && other.day == day
    override fun hashCode(): Int = (year * 16 + month) * 32 + day
    override fun toString(): String = "${year.toString().padStart(4, '0')}-${month.toString().padStart(2, '0')}-${day.toString().padStart(2, '0')}"
}

private fun date(epochMillis: Long): NSDate = NSDate.dateWithTimeIntervalSince1970(epochMillis / 1000.0)

// By the Gregorian calendar, whichever one the phone shows.
actual fun dayOf(epochMillis: Long): LocalDate {
    val parts = NSCalendar(calendarIdentifier = NSCalendarIdentifierGregorian)
        .components(NSCalendarUnitYear or NSCalendarUnitMonth or NSCalendarUnitDay, fromDate = date(epochMillis))
    return LocalDate(parts.year.toInt(), parts.month.toInt(), parts.day.toInt())
}

actual fun parseDay(text: String): LocalDate {
    val (year, month, day) = requireNotNull(DAY.matchEntire(text)) { "no day: $text" }.destructured.toList().map { it.toInt() }
    val days = when (month) {
        2 -> if (year % 4 == 0 && (year % 100 != 0 || year % 400 == 0)) 29 else 28
        4, 6, 9, 11 -> 30
        else -> 31
    }
    require(month in 1..12 && day in 1..days) { "no day: $text" }
    return LocalDate(year, month, day)
}

private val DAY = Regex("""(\d{4})-(\d{2})-(\d{2})""")

internal actual fun epochAt(day: LocalDate, minute: Int, zone: String): Long {
    val calendar = NSCalendar(calendarIdentifier = NSCalendarIdentifierGregorian)
    if (zone.isNotEmpty()) calendar.timeZone = requireNotNull(NSTimeZone.timeZoneWithName(zone)) { "no time zone: $zone" }
    val parts = NSDateComponents()
    parts.year = day.year.toLong()
    parts.month = day.month.toLong()
    parts.day = day.day.toLong()
    parts.hour = minute / 60L
    parts.minute = minute % 60L
    val at = requireNotNull(calendar.dateFromComponents(parts)) { "no such time: $day, $minute" }
    return (at.timeIntervalSince1970 * 1000).toLong()
}

internal actual fun formatTime(epochMillis: Long, pattern: String): String =
    NSDateFormatter().apply {
        locale = NSLocale(localeIdentifier = "en_US_POSIX")
        dateFormat = pattern
    }.stringFromDate(date(epochMillis))

// The formatter reads no fraction of a second, so it is cut off.
internal actual fun epochSecondsOf(iso: String): Long =
    requireNotNull(NSISO8601DateFormatter().dateFromString(iso.replace(FRACTION, ""))) { "no instant: $iso" }.timeIntervalSince1970.toLong()

private val FRACTION = Regex("""\.\d+""")

internal actual fun monoNanos(): Long = (NSProcessInfo.processInfo.systemUptime * 1_000_000_000).toLong()

@Suppress("CAST_NEVER_SUCCEEDS")
internal actual fun String.nfc(): String = (this as NSString).precomposedStringWithCanonicalMapping

@Suppress("CAST_NEVER_SUCCEEDS")
internal actual fun String.nfd(): String = (this as NSString).decomposedStringWithCanonicalMapping

@Suppress("CAST_NEVER_SUCCEEDS")
internal actual fun String.latin(): String =
    (this as NSString).stringByApplyingTransform("Any-Latin; NFD; [:Nonspacing Mark:] Remove; Latin-ASCII", reverse = false) ?: this

// --- files and settings ----------------------------------------------------

actual class File actual constructor(pathname: String) {
    internal val location: String = if (pathname.length > 1) pathname.trimEnd('/') else pathname

    actual constructor(parent: File?, child: String) : this(if (parent == null) child else parent.location.trimEnd('/') + "/" + child)

    actual fun exists(): Boolean = NSFileManager.defaultManager.fileExistsAtPath(location)

    actual fun mkdirs(): Boolean =
        !exists() && NSFileManager.defaultManager.createDirectoryAtPath(location, withIntermediateDirectories = true, attributes = null, error = null)

    // As Java: a file, or a folder with nothing in it.
    actual fun delete(): Boolean = remove(location) == 0

    actual fun renameTo(dest: File): Boolean = rename(location, dest.location) == 0

    // As Java: 0 when there is none.
    actual fun length(): Long {
        val file = fopen(location, "rb") ?: return 0
        fseek(file, 0, SEEK_END)
        return ftell(file).also { fclose(file) }
    }

    actual fun listFiles(): Array<File>? =
        NSFileManager.defaultManager.contentsOfDirectoryAtPath(location, error = null)?.map { File(this, it as String) }?.toTypedArray()

    override fun equals(other: Any?): Boolean = other is File && other.location == location
    override fun hashCode(): Int = location.hashCode()
    override fun toString(): String = location
}

actual val File.name: String get() = location.substringAfterLast('/')
actual val File.path: String get() = location
actual val File.parentFile: File?
    get() = when (val slash = location.lastIndexOf('/')) {
        -1 -> null
        0 -> if (location.length > 1) File("/") else null
        else -> File(location.substring(0, slash))
    }

actual fun File.readBytes(): ByteArray = NSData.dataWithContentsOfFile(location)?.toByteArray() ?: throw IOException("$location could not be read", null)

actual fun File.writeBytes(array: ByteArray) {
    if (!array.toNSData().writeToFile(location, atomically = false)) throw IOException("$location could not be written", null)
}

actual fun File.readText(): String = readBytes().decodeToString()

internal actual fun File.readAt(at: Long, count: Int): ByteArray {
    val file = fopen(location, "rb") ?: throw IOException("$location could not be read", null)
    val out = ByteArray(count)
    fseek(file, at, SEEK_SET)
    val n = out.usePinned { fread(it.addressOf(0), 1u, count.toULong(), file) }
    fclose(file)
    return out.copyOf(n.toInt())
}

internal actual fun File.writeAt(at: Long, bytes: ByteArray) {
    val file = fopen(location, "r+b") ?: throw IOException("$location could not be written", null)
    fseek(file, at, SEEK_SET)
    val n = bytes.usePinned { fwrite(it.addressOf(0), 1u, bytes.size.toULong(), file) }
    // A full disk can show only as the file is closed.
    if (fclose(file) != 0 || n.toInt() != bytes.size) throw IOException("$location could not be written", null)
}

actual fun File.writeText(text: String) = writeBytes(text.encodeToByteArray())

actual fun File.copyTo(target: File, overwrite: Boolean): File {
    if (target.exists() && !(overwrite && target.delete())) throw IOException("${target.location} is in the way", null)
    target.parentFile?.mkdirs()
    if (!NSFileManager.defaultManager.copyItemAtPath(location, toPath = target.location, error = null)) throw IOException("$location could not be copied", null)
    return target
}

actual fun File.deleteRecursively(): Boolean = !exists() || NSFileManager.defaultManager.removeItemAtPath(location, error = null)

actual interface Prefs {
    actual fun getString(key: String, defValue: String?): String?
    actual fun getBoolean(key: String, defValue: Boolean): Boolean
    actual fun getInt(key: String, defValue: Int): Int
    actual fun getLong(key: String, defValue: Long): Long
    actual fun getStringSet(key: String, defValues: Set<String>?): Set<String>?
    actual fun edit(): Editor

    actual interface Editor {
        actual fun putString(key: String, value: String?): Editor
        actual fun putBoolean(key: String, value: Boolean): Editor
        actual fun putInt(key: String, value: Int): Editor
        actual fun putLong(key: String, value: Long): Editor
        actual fun putStringSet(key: String, values: Set<String>?): Editor
        actual fun remove(key: String): Editor
        actual fun apply()
        actual fun commit(): Boolean
    }
}

/** Settings in the app's user defaults, the keys of each [name] apart: what a named SharedPreferences is on Android. */
class UserDefaultsPrefs(name: String) : Prefs {
    private val defaults = NSUserDefaults.standardUserDefaults
    private val prefix = "$name."

    private fun has(key: String): Boolean = defaults.objectForKey(prefix + key) != null

    override fun getString(key: String, defValue: String?): String? = defaults.stringForKey(prefix + key) ?: defValue
    override fun getBoolean(key: String, defValue: Boolean): Boolean = if (has(key)) defaults.boolForKey(prefix + key) else defValue
    override fun getInt(key: String, defValue: Int): Int = if (has(key)) defaults.integerForKey(prefix + key).toInt() else defValue
    override fun getLong(key: String, defValue: Long): Long = if (has(key)) defaults.integerForKey(prefix + key) else defValue
    override fun getStringSet(key: String, defValues: Set<String>?): Set<String>? =
        defaults.stringArrayForKey(prefix + key)?.mapTo(LinkedHashSet()) { it as String } ?: defValues

    override fun edit(): Prefs.Editor = Changes()

    private inner class Changes : Prefs.Editor {
        private val changes = ArrayList<() -> Unit>()

        private fun later(change: () -> Unit): Prefs.Editor {
            changes += change
            return this
        }

        private fun store(key: String, value: Any?): Prefs.Editor =
            later { if (value == null) defaults.removeObjectForKey(prefix + key) else defaults.setObject(value, prefix + key) }

        override fun putString(key: String, value: String?): Prefs.Editor = store(key, value)
        override fun putBoolean(key: String, value: Boolean): Prefs.Editor = later { defaults.setBool(value, prefix + key) }
        override fun putInt(key: String, value: Int): Prefs.Editor = later { defaults.setInteger(value.toLong(), prefix + key) }
        override fun putLong(key: String, value: Long): Prefs.Editor = later { defaults.setInteger(value, prefix + key) }
        override fun putStringSet(key: String, values: Set<String>?): Prefs.Editor = store(key, values?.toList())
        override fun remove(key: String): Prefs.Editor = store(key, null)

        override fun apply() {
            changes.forEach { it() }
            changes.clear()
        }

        override fun commit(): Boolean {
            apply()
            return true
        }
    }
}

// The files are in the app's bundle, by their names.
internal actual fun resourceBytes(name: String): ByteArray? {
    val path = NSBundle.mainBundle.pathForResource(name.substringBeforeLast('.'), name.substringAfterLast('.')) ?: return null
    return NSData.dataWithContentsOfFile(path)?.toByteArray()
}

// --- threads ---------------------------------------------------------------

// An object here has no monitor of its own, as it has on the JVM, so each one locked gets a lock made for it: found by
// its identity, held no longer than the object, and taken again by the thread that has it. A block waits only for a
// block on the same object, as on Android, so the audio's blocks do not wait for the network's or the main thread's.
private val locksLock = NSLock()
private val locks = HashMap<Int, ArrayList<ObjectLock>>()
private var locksMade = 0

@OptIn(ExperimentalNativeApi::class)
private class ObjectLock(val of: WeakReference<Any>, val lock: NSRecursiveLock)

@OptIn(ExperimentalNativeApi::class)
internal fun lockOf(target: Any): NSRecursiveLock {
    val key = target.identityHashCode()
    locksLock.lock()
    try {
        val same = locks.getOrPut(key) { ArrayList(1) }
        same.firstOrNull { it.of.value === target }?.let { return it.lock }
        val made = ObjectLock(WeakReference(target), NSRecursiveLock())
        same += made
        // Now and then the locks of objects gone are let go.
        if (++locksMade % SWEEP_EVERY == 0) {
            val gone = locks.entries.filter { (_, held) -> held.removeAll { it.of.value == null } && held.isEmpty() }.map { it.key }
            gone.forEach(locks::remove)
        }
        return made.lock
    } finally {
        locksLock.unlock()
    }
}

private const val SWEEP_EVERY = 256

@OptIn(ExperimentalContracts::class)
internal actual inline fun <T> synchronized(lock: Any, block: () -> T): T {
    contract { callsInPlace(block, InvocationKind.EXACTLY_ONCE) }
    val held = lockOf(lock)
    held.lock()
    try {
        return block()
    } finally {
        held.unlock()
    }
}

// A map behind a lock. Its keys, values and entries are copies: safe to walk while it changes, and changing one does
// not change the map.
actual class ConcurrentHashMap<K, V> actual constructor() : MutableMap<K, V> {
    private val lock = Monitor()
    private val map = HashMap<K, V>()

    override val size: Int get() = lock.locked { map.size }
    override val keys: MutableSet<K> get() = lock.locked { map.keys.toMutableSet() }
    override val values: MutableCollection<V> get() = lock.locked { map.values.toMutableList() }
    override val entries: MutableSet<MutableMap.MutableEntry<K, V>> get() = lock.locked { HashMap(map).entries }

    override fun isEmpty(): Boolean = lock.locked { map.isEmpty() }
    override fun containsKey(key: K): Boolean = lock.locked { map.containsKey(key) }
    override fun containsValue(value: V): Boolean = lock.locked { map.containsValue(value) }
    override fun get(key: K): V? = lock.locked { map[key] }
    override fun put(key: K, value: V): V? = lock.locked { map.put(key, value) }
    override fun remove(key: K): V? = lock.locked { map.remove(key) }
    override fun putAll(from: Map<out K, V>) = lock.locked { map.putAll(from) }
    override fun clear() = lock.locked { map.clear() }

    actual fun putIfAbsent(key: K, value: V): V? = lock.locked {
        val had = map[key]
        if (had == null) map[key] = value
        had
    }
}

internal actual fun <T : Any> concurrentSet(): MutableSet<T> = SharedSet()

internal actual fun <T> concurrentList(): MutableList<T> = SharedList()

// Both are walked over a copy, as the map is.
private class SharedSet<T> : AbstractMutableSet<T>() {
    private val lock = Monitor()
    private val items = HashSet<T>()

    override val size: Int get() = lock.locked { items.size }
    override fun add(element: T): Boolean = lock.locked { items.add(element) }
    override fun remove(element: T): Boolean = lock.locked { items.remove(element) }
    override fun contains(element: T): Boolean = lock.locked { items.contains(element) }
    override fun clear() = lock.locked { items.clear() }
    override fun iterator(): MutableIterator<T> = lock.locked { items.toMutableList() }.iterator()
}

private class SharedList<T> : AbstractMutableList<T>() {
    private val lock = Monitor()
    private val items = ArrayList<T>()

    override val size: Int get() = lock.locked { items.size }
    override fun get(index: Int): T = lock.locked { items[index] }
    override fun add(element: T): Boolean = lock.locked { items.add(element) }
    override fun add(index: Int, element: T) = lock.locked { items.add(index, element) }
    override fun removeAt(index: Int): T = lock.locked { items.removeAt(index) }
    override fun set(index: Int, element: T): T = lock.locked { items.set(index, element) }
    override fun iterator(): MutableIterator<T> = lock.locked { ArrayList(items) }.iterator()
}

actual class AtomicInteger actual constructor(initialValue: Int) {
    private val lock = Monitor()
    private var value = initialValue

    actual fun getAndIncrement(): Int = lock.locked { value++ }
}

// --- bytes and the network -------------------------------------------------

actual class ByteArrayOutputStream actual constructor() {
    private val lock = Monitor()
    private var bytes = ByteArray(32)
    private var count = 0

    actual fun write(b: ByteArray): Unit = lock.locked {
        if (count + b.size > bytes.size) bytes = bytes.copyOf(maxOf(bytes.size * 2, count + b.size))
        b.copyInto(bytes, count)
        count += b.size
    }

    actual fun reset(): Unit = lock.locked { count = 0 }
    actual fun size(): Int = lock.locked { count }
    actual fun toByteArray(): ByteArray = lock.locked { bytes.copyOf(count) }
}

internal actual fun inflate(data: ByteArray): ByteArray = unzip(data, 15, whole = false)

internal actual fun gunzip(data: ByteArray): ByteArray = unzip(data, 15 + 16, whole = true)

// A window of 15 reads zlib's wrapping, 15 + 16 gzip's. Unless [whole], a stream cut short gives what it held.
private fun unzip(data: ByteArray, window: Int, whole: Boolean): ByteArray = memScoped {
    val stream = alloc<z_stream>()
    check(inflateInit2(stream.ptr, window) == Z_OK) { "zlib did not start" }
    val out = ByteArrayOutputStream()
    val chunk = ByteArray(8192)
    try {
        data.usePinned { input ->
            if (data.isNotEmpty()) {
                stream.next_in = input.addressOf(0).reinterpret()
                stream.avail_in = data.size.convert()
            }
            while (true) {
                val status = chunk.usePinned { buffer ->
                    stream.next_out = buffer.addressOf(0).reinterpret()
                    stream.avail_out = chunk.size.convert()
                    zInflate(stream.ptr, Z_NO_FLUSH)
                }
                val produced = chunk.size - stream.avail_out.toInt()
                if (produced > 0) out.write(chunk.copyOf(produced))
                if (status == Z_STREAM_END) break
                // Out of input, or a dictionary asked for: the stream is cut short.
                val short = status == Z_BUF_ERROR || status == Z_NEED_DICT || (status == Z_OK && produced == 0 && stream.avail_in == 0u)
                check(status == Z_OK || short) { "zlib could not read the data ($status)" }
                if (short) {
                    check(!whole) { "the data is cut short" }
                    break
                }
            }
        }
    } finally {
        inflateEnd(stream.ptr)
    }
    out.toByteArray()
}

// A request has one timeout here, the wait for data: the connection's is left out.
internal actual suspend fun speechHttp(
    url: String, headers: Map<String, String>, body: ByteArray?, connectMs: Int, readMs: Int, waitMs: Long,
): HttpAnswer = http(url, headers, body, connectMs, readMs, followRedirects = false)

internal actual suspend fun http(
    url: String, headers: Map<String, String>, body: ByteArray?, connectMs: Int, readMs: Int, followRedirects: Boolean,
): HttpAnswer =
    suspendCancellableCoroutine { call ->
        checkOnline()
        val request = NSMutableURLRequest.requestWithURL(NSURL.URLWithString(url) ?: throw IllegalArgumentException("no URL: $url")).apply {
            setHTTPMethod(if (body != null) "POST" else "GET")
            setTimeoutInterval(readMs / 1000.0)
            headers.forEach { (name, value) -> setValue(value, forHTTPHeaderField = name) }
            if (body != null) setHTTPBody(body.toNSData())
        }
        val task = (if (followRedirects) NSURLSession.sharedSession else staying).dataTaskWithRequest(request) { data, response, error ->
            if (error != null) {
                call.resumeWithException(NetError(error.code, error.localizedDescription))
            } else {
                call.resume(HttpAnswer((response as? NSHTTPURLResponse)?.statusCode?.toInt() ?: 0, data?.toByteArray() ?: ByteArray(0)))
            }
        }
        call.invokeOnCancellation { task.cancel() }
        task.resume()
    }

// A session that stays at the address it was given: the redirect itself comes back as the answer.
private val staying by lazy {
    NSURLSession.sessionWithConfiguration(NSURLSessionConfiguration.defaultSessionConfiguration, delegate = Stay(), delegateQueue = null)
}

private class Stay : NSObject(), NSURLSessionTaskDelegateProtocol {
    override fun URLSession(
        session: NSURLSession, task: NSURLSessionTask, willPerformHTTPRedirection: NSHTTPURLResponse, newRequest: NSURLRequest,
        completionHandler: (NSURLRequest?) -> Unit,
    ) = completionHandler(null)
}

internal fun ByteArray.toNSData(): NSData =
    if (isEmpty()) NSData() else usePinned { NSData.create(bytes = it.addressOf(0), length = size.convert()) }

internal fun NSData.toByteArray(): ByteArray {
    val size = length.toInt()
    if (size == 0) return ByteArray(0)
    val out = ByteArray(size)
    out.usePinned { memcpy(it.addressOf(0), bytes, size.convert()) }
    return out
}
