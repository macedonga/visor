@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class, ExperimentalNativeApi::class)

package com.macedonga.visor.core.link

import kotlin.experimental.ExperimentalNativeApi
import kotlin.native.ref.createCleaner
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ObjCObjectVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.free
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.nativeHeap
import kotlinx.cinterop.ptr
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import platform.CoreCrypto.CC_SHA256_CTX
import platform.CoreCrypto.CC_SHA256_DIGEST_LENGTH
import platform.CoreCrypto.CC_SHA256_Final
import platform.CoreCrypto.CC_SHA256_Init
import platform.CoreCrypto.CC_SHA256_Update
import platform.Foundation.NSError
import platform.Foundation.NSFileHandle
import platform.Foundation.NSFileManager
import platform.Foundation.NSString
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.create
import platform.Foundation.fileHandleForReadingAtPath
import platform.Foundation.stringWithContentsOfFile
import platform.Foundation.writeToFile
import platform.posix.memcpy

/** A folder on the iPhone, by its path. */
actual class StoreDir(val path: String)

internal actual fun StoreDir.read(name: String): String? = NSString.stringWithContentsOfFile("$path/$name", NSUTF8StringEncoding, null)

internal actual fun StoreDir.save(name: String, text: String) {
    NSFileManager.defaultManager.createDirectoryAtPath(path, withIntermediateDirectories = true, attributes = null, error = null)
    // Atomically: a whole file or the old one.
    check(NSString.create(string = text).writeToFile("$path/$name", atomically = true, encoding = NSUTF8StringEncoding, error = null)) {
        "$name could not be written"
    }
}

internal actual fun StoreDir.identity(): LinkIdentity = KeychainIdentity.load()

/** A file's bytes as the door reads them. Each phone's library gives its own. */
actual abstract class ByteInput : AutoCloseable {
    actual open fun read(buffer: ByteArray, offset: Int, length: Int): Int = -1

    actual override fun close() {}
}

/** The file at [path], read from the start. */
class FileBytes(path: String) : ByteInput() {
    private val handle = NSFileHandle.fileHandleForReadingAtPath(path) ?: throw IllegalStateException("$path could not be opened")

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int = memScoped {
        if (length == 0) return 0
        val error = alloc<ObjCObjectVar<NSError?>>()
        val data = handle.readDataUpToLength(length.toULong(), error.ptr) ?: throw IllegalStateException(error.value?.localizedDescription ?: "the file could not be read")
        val read = data.length.toInt()
        if (read == 0) return -1
        buffer.usePinned { memcpy(it.addressOf(offset), data.bytes, read.convert()) }
        read
    }

    override fun close() {
        handle.closeAndReturnError(null)
    }
}

internal actual class Digest actual constructor() {
    private val context = nativeHeap.alloc<CC_SHA256_CTX>().also { CC_SHA256_Init(it.ptr) }
    private var done = false

    @Suppress("unused")
    private val freed = createCleaner(context) { nativeHeap.free(it) }

    actual fun update(bytes: ByteArray, offset: Int, length: Int) {
        if (length == 0) return
        bytes.usePinned { CC_SHA256_Update(context.ptr, it.addressOf(offset), length.convert()) }
    }

    actual fun digest(): ByteArray {
        check(!done) { "the digest was taken" }
        done = true
        val out = UByteArray(CC_SHA256_DIGEST_LENGTH)
        out.usePinned { CC_SHA256_Final(it.addressOf(0), context.ptr) }
        return out.toByteArray()
    }
}

/** The door picks no address on an iPhone: it listens on every network the phone is on. */
actual class Host

// Sessions wait on their reads without holding a thread; the files' reads do hold one.
internal actual fun doorDispatcher(): CoroutineDispatcher = Dispatchers.IO.limitedParallelism(DOOR_THREADS)

private const val DOOR_THREADS = 32
