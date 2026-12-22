@file:OptIn(ExperimentalForeignApi::class)

package com.macedonga.visor.core.media

import com.macedonga.visor.core.protocol.Monitor
import kotlin.concurrent.Volatile
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.usePinned
import platform.Foundation.NSFileManager
import platform.posix.FILE
import platform.posix.SEEK_SET
import platform.posix.S_IFDIR
import platform.posix.S_IFMT
import platform.posix.fclose
import platform.posix.fopen
import platform.posix.fread
import platform.posix.fseeko
import platform.posix.fwrite
import platform.posix.remove
import platform.posix.rename
import platform.posix.stat

actual class DiskFile actual constructor(path: String) {
    private val path = path

    actual constructor(parent: DiskFile, child: String) : this(parent.getPath().trimEnd('/') + "/" + child)

    /** What the file system says of it, or null when it is not there. */
    private fun <T> stated(read: (stat) -> T): T? = memScoped {
        val status = alloc<stat>()
        if (stat(path, status.ptr) == 0) read(status) else null
    }

    actual fun getPath(): String = path
    actual fun getName(): String = path.trimEnd('/').substringAfterLast('/')
    actual fun exists(): Boolean = NSFileManager.defaultManager.fileExistsAtPath(path)
    actual fun isDirectory(): Boolean = stated { (it.st_mode.toInt() and S_IFMT) == S_IFDIR } ?: false
    actual fun length(): Long = stated { it.st_size } ?: 0L
    actual fun lastModified(): Long = stated { it.st_mtimespec.tv_sec * 1000 + it.st_mtimespec.tv_nsec / 1_000_000 } ?: 0L

    actual fun delete(): Boolean = remove(path) == 0

    actual fun mkdirs(): Boolean =
        NSFileManager.defaultManager.createDirectoryAtPath(path, withIntermediateDirectories = true, attributes = null, error = null)

    override fun equals(other: Any?): Boolean = other is DiskFile && other.path == path
    override fun hashCode(): Int = path.hashCode()
    override fun toString(): String = path
}

actual fun DiskFile.children(): List<DiskFile> =
    NSFileManager.defaultManager.contentsOfDirectoryAtPath(getPath(), null).orEmpty().map { DiskFile(this, it as String) }

private fun open(file: DiskFile, mode: String): CPointer<FILE> = fopen(file.getPath(), mode) ?: error("could not open ${file.getName()}")

private fun CPointer<FILE>.take(count: Int): ByteArray {
    val bytes = ByteArray(count)
    if (count == 0) return bytes
    val n = bytes.usePinned { fread(it.addressOf(0), 1.convert(), count.convert(), this) }.toInt()
    return if (n == count) bytes else bytes.copyOf(n)
}

actual fun DiskFile.head(count: Int): ByteArray {
    val file = fopen(getPath(), "rb") ?: return ByteArray(0)
    try {
        return file.take(count)
    } finally {
        fclose(file)
    }
}

actual fun DiskFile.copyOver(to: DiskFile) {
    val files = NSFileManager.defaultManager
    files.removeItemAtPath(to.getPath(), null)
    check(files.copyItemAtPath(getPath(), toPath = to.getPath(), error = null)) { "could not copy ${getName()}" }
}

actual fun DiskFile.moveOver(to: DiskFile) {
    if (rename(getPath(), to.getPath()) == 0) return
    copyOver(to)
    delete()
}

actual fun DiskFile.removeAll(): Boolean = NSFileManager.defaultManager.removeItemAtPath(getPath(), null)

actual fun DiskFile.text(): String = head(length().toInt()).decodeToString()

actual fun DiskFile.bytes(): ByteArray = head(length().toInt())

actual fun DiskFile.putBytes(bytes: ByteArray) {
    val sink = FileSink(this)
    try {
        sink.write(bytes)
    } finally {
        sink.close()
    }
}

actual fun DiskFile.put(text: String) {
    val sink = FileSink(this)
    try {
        sink.write(text.encodeToByteArray())
    } finally {
        sink.close()
    }
}

actual class FileSink actual constructor(file: DiskFile) {
    private val name = file.getName()
    private val out = open(file, "wb")

    actual fun write(bytes: ByteArray) {
        if (bytes.isEmpty()) return
        val n = bytes.usePinned { fwrite(it.addressOf(0), 1.convert(), bytes.size.convert(), out) }.toInt()
        check(n == bytes.size) { "could not write $name" }
    }

    actual fun close() {
        fclose(out)
    }
}

actual class FileSource actual constructor(file: DiskFile) {
    private val name = file.getName()
    private val source = open(file, "rb")

    actual fun read(at: Long, count: Int): ByteArray {
        check(fseeko(source, at, SEEK_SET) == 0) { "could not read $name" }
        return source.take(count).also { check(it.size == count) { "$name ended early" } }
    }

    actual fun close() {
        fclose(source)
    }
}

actual class Adler actual constructor() {
    private var a = 1L
    private var b = 0L

    actual val value: Long get() = (b shl 16) or a

    actual fun update(bytes: ByteArray) {
        var at = 0
        while (at < bytes.size) {
            // 5552 bytes is the most the two sums take before they must be reduced.
            val end = minOf(at + 5552, bytes.size)
            while (at < end) {
                a += bytes[at++].toInt() and 0xFF
                b += a
            }
            a %= 65521
            b %= 65521
        }
    }

    actual fun reset() {
        a = 1L
        b = 0L
    }
}

actual fun <E> sharedList(): MutableList<E> = SnapshotList()

/** Each change makes a new list, so a reader keeps the one it began with. */
private class SnapshotList<E> : AbstractMutableList<E>() {
    private val monitor = Monitor()

    @Volatile
    private var items: List<E> = emptyList()

    override val size: Int get() = items.size
    override fun get(index: Int): E = items[index]

    override fun add(index: Int, element: E) = monitor.locked { items = items.toMutableList().apply { add(index, element) } }
    override fun removeAt(index: Int): E = monitor.locked { items[index].also { items = items.toMutableList().apply { removeAt(index) } } }
    override fun set(index: Int, element: E): E = monitor.locked { items[index].also { items = items.toMutableList().apply { set(index, element) } } }

    override fun iterator(): MutableIterator<E> {
        val snapshot = items.iterator()
        return object : MutableIterator<E> {
            override fun hasNext() = snapshot.hasNext()
            override fun next() = snapshot.next()
            override fun remove() = throw UnsupportedOperationException()
        }
    }
}

actual fun sizeWords(bytes: Long): String = when {
    bytes >= 1_000_000 -> ((bytes + 50_000) / 100_000).let { "${it / 10}.${it % 10} MB" }
    bytes >= 1_000 -> "${bytes / 1_000} KB"
    else -> "$bytes B"
}
