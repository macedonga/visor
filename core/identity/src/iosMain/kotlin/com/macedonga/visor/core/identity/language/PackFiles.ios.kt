@file:OptIn(ExperimentalForeignApi::class, ExperimentalUnsignedTypes::class)

package com.macedonga.visor.core.identity.language

import com.macedonga.visor.core.transport.IOException
import kotlin.coroutines.coroutineContext
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.autoreleasepool
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.refTo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import platform.CoreCrypto.CC_SHA256_CTX
import platform.CoreCrypto.CC_SHA256_DIGEST_LENGTH
import platform.CoreCrypto.CC_SHA256_Final
import platform.CoreCrypto.CC_SHA256_Init
import platform.CoreCrypto.CC_SHA256_Update
import platform.Foundation.NSFileHandle
import platform.Foundation.NSFileManager
import platform.Foundation.NSFileSize
import platform.Foundation.NSFileSystemFreeSize
import platform.Foundation.NSHTTPURLResponse
import platform.Foundation.NSMutableURLRequest
import platform.Foundation.NSNumber
import platform.Foundation.NSNumberFormatter
import platform.Foundation.NSURL
import platform.Foundation.NSURLSession
import platform.Foundation.closeFile
import platform.Foundation.downloadTaskWithRequest
import platform.Foundation.fileHandleForReadingAtPath
import platform.Foundation.readDataOfLength
import platform.darwin.DISPATCH_TIME_NOW
import platform.darwin.dispatch_semaphore_create
import platform.darwin.dispatch_semaphore_signal
import platform.darwin.dispatch_semaphore_wait
import platform.darwin.dispatch_time

actual object PackFiles {
    private val files get() = NSFileManager.defaultManager

    actual fun length(path: String): Long? = (files.attributesOfItemAtPath(path, null)?.get(NSFileSize) as? NSNumber)?.longLongValue

    actual fun delete(path: String) {
        files.removeItemAtPath(path, null)
    }

    actual fun rename(from: String, to: String): Boolean {
        files.removeItemAtPath(to, null)
        return files.moveItemAtPath(from, toPath = to, error = null)
    }

    actual fun makeDir(dir: String) {
        files.createDirectoryAtPath(dir, withIntermediateDirectories = true, attributes = null, error = null)
    }

    actual fun names(dir: String): List<String> = files.contentsOfDirectoryAtPath(dir, null).orEmpty().mapNotNull { it as? String }

    actual fun freeSpace(dir: String): Long =
        (files.attributesOfFileSystemForPath(dir, null)?.get(NSFileSystemFreeSize) as? NSNumber)?.longLongValue ?: Long.MAX_VALUE

    actual fun sha256(path: String): String = memScoped {
        val handle = NSFileHandle.fileHandleForReadingAtPath(path) ?: throw IOException("no file at $path", null)
        val context = alloc<CC_SHA256_CTX>()
        CC_SHA256_Init(context.ptr)
        try {
            // A pool for each block: a pack is far larger than what one read may keep.
            while (autoreleasepool {
                    val block = handle.readDataOfLength((1024 * 1024).convert())
                    if (block.length.toLong() > 0L) CC_SHA256_Update(context.ptr, block.bytes, block.length.convert())
                    block.length.toLong() > 0L
                }
            ) Unit
        } finally {
            handle.closeFile()
        }
        val out = UByteArray(CC_SHA256_DIGEST_LENGTH)
        CC_SHA256_Final(out.refTo(0), context.ptr)
        out.asByteArray().toHexString()
    }
}

// The file comes whole or not at all: the system keeps a download in a place of its own until it is done.
internal actual suspend fun httpGetToFile(url: String, path: String, from: Long, onBytes: (Long) -> Unit): Int {
    val address = NSURL.URLWithString(url) ?: throw IllegalArgumentException("invalid URL")
    val request = NSMutableURLRequest.requestWithURL(address).apply { setTimeoutInterval(60.0) }
    val done = dispatch_semaphore_create(0)
    var status = 0
    var failure: String? = null
    val task = NSURLSession.sharedSession.downloadTaskWithRequest(request) { location, response, error ->
        status = (response as? NSHTTPURLResponse)?.statusCode?.toInt() ?: 0
        if (error != null) {
            failure = error.localizedDescription
        } else if (status == 200 && location != null) {
            NSFileManager.defaultManager.removeItemAtPath(path, null)
            if (!NSFileManager.defaultManager.moveItemAtURL(location, NSURL.fileURLWithPath(path), null)) failure = "could not keep the download"
        }
        dispatch_semaphore_signal(done)
    }
    task.resume()
    onBytes(0)
    try {
        while (dispatch_semaphore_wait(done, dispatch_time(DISPATCH_TIME_NOW, 300_000_000L)) != 0L) {
            coroutineContext.ensureActive()
            onBytes(task.countOfBytesReceived)
        }
    } catch (e: CancellationException) {
        task.cancel()
        throw e
    }
    failure?.let { throw IOException(it, null) }
    if (status == 200) onBytes(PackFiles.length(path) ?: 0L)
    return status
}

internal actual fun oneDecimal(value: Double): String {
    val formatter = NSNumberFormatter()
    formatter.minimumFractionDigits = 1u
    formatter.maximumFractionDigits = 1u
    return formatter.stringFromNumber(NSNumber(value)) ?: value.toString()
}
