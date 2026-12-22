package com.macedonga.visor.core.media

// What the import needs of the phone's disk. On Android each of these is the JDK's own.

/** A file or folder on this phone: java.io.File on Android. */
expect class DiskFile {
    constructor(path: String)
    constructor(parent: DiskFile, child: String)

    fun getPath(): String
    fun getName(): String
    fun exists(): Boolean
    fun isDirectory(): Boolean
    fun length(): Long

    /** When it last changed, in milliseconds since 1970, or 0. */
    fun lastModified(): Long

    /** Removes a file, or a folder that is empty. */
    fun delete(): Boolean
    fun mkdirs(): Boolean
}

/** What is in this folder; nothing when it is not one. */
expect fun DiskFile.children(): List<DiskFile>

/** The first [count] bytes, or all of a shorter file. */
expect fun DiskFile.head(count: Int): ByteArray

/** A copy at [to], over what is there. */
expect fun DiskFile.copyOver(to: DiskFile)

/** This file at [to] instead, over what is there. */
expect fun DiskFile.moveOver(to: DiskFile)

/** This file or folder and all in it, gone. */
expect fun DiskFile.removeAll(): Boolean

/** All of it, as UTF-8 text. */
expect fun DiskFile.text(): String

/** All of it. */
expect fun DiskFile.bytes(): ByteArray

/** [bytes] as all of it. */
expect fun DiskFile.putBytes(bytes: ByteArray)

/** [text] as all of it. */
expect fun DiskFile.put(text: String)

/** Bytes written one after another to a file that starts empty. */
expect class FileSink(file: DiskFile) {
    fun write(bytes: ByteArray)
    fun close()
}

/** A file read from any place in it. */
expect class FileSource(file: DiskFile) {
    /** [count] bytes from [at]. */
    fun read(at: Long, count: Int): ByteArray
    fun close()
}

/** The adler32 of what it was given, from seed 1, as zlib counts it. */
expect class Adler() {
    val value: Long
    fun update(bytes: ByteArray)
    fun reset()
}

/** A list many threads read while one changes it: a reader sees it as it was when it began. */
expect fun <E> sharedList(): MutableList<E>

/** 14.9 MB, 380 KB, 22 B. */
expect fun sizeWords(bytes: Long): String
