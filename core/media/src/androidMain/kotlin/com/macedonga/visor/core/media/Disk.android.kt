package com.macedonga.visor.core.media

import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.CopyOnWriteArrayList
import java.util.zip.Adler32

actual typealias DiskFile = File

actual fun DiskFile.children(): List<DiskFile> = listFiles().orEmpty().toList()

actual fun DiskFile.head(count: Int): ByteArray {
    val head = ByteArray(count)
    val n = inputStream().use { it.read(head) }
    return if (n <= 0) ByteArray(0) else head.copyOf(n)
}

actual fun DiskFile.copyOver(to: DiskFile) {
    copyTo(to, overwrite = true)
}

actual fun DiskFile.moveOver(to: DiskFile) {
    Files.move(toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING)
}

actual fun DiskFile.removeAll(): Boolean = deleteRecursively()

actual fun DiskFile.text(): String = readText()

actual fun DiskFile.put(text: String) = writeText(text)

actual fun DiskFile.bytes(): ByteArray = readBytes()

actual fun DiskFile.putBytes(bytes: ByteArray) = writeBytes(bytes)

actual class FileSink actual constructor(file: DiskFile) {
    private val out = FileOutputStream(file)

    actual fun write(bytes: ByteArray) = out.write(bytes)
    actual fun close() = out.close()
}

actual class FileSource actual constructor(file: DiskFile) {
    private val raf = RandomAccessFile(file, "r")

    actual fun read(at: Long, count: Int): ByteArray = ByteArray(count).also { raf.seek(at); raf.readFully(it) }
    actual fun close() = raf.close()
}

actual class Adler actual constructor() {
    private val adler = Adler32()

    actual val value: Long get() = adler.value
    actual fun update(bytes: ByteArray) = adler.update(bytes)
    actual fun reset() = adler.reset()
}

actual fun <E> sharedList(): MutableList<E> = CopyOnWriteArrayList()

actual fun sizeWords(bytes: Long): String = when {
    bytes >= 1_000_000 -> "%.1f MB".format(bytes / 1_000_000.0)
    bytes >= 1_000 -> "${bytes / 1_000} KB"
    else -> "$bytes B"
}
