@file:OptIn(ExperimentalForeignApi::class)

package com.macedonga.visor.core.assistant

import com.macedonga.visor.core.transport.IOException
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import platform.Foundation.NSData
import platform.Foundation.NSError
import platform.Foundation.NSHTTPURLResponse
import platform.Foundation.NSMutableURLRequest
import platform.Foundation.NSURL
import platform.Foundation.NSURLRequest
import platform.Foundation.NSURLResponse
import platform.Foundation.NSURLSession
import platform.Foundation.NSURLSessionConfiguration
import platform.Foundation.NSURLSessionDataDelegateProtocol
import platform.Foundation.NSURLSessionDataTask
import platform.Foundation.NSURLSessionResponseAllow
import platform.Foundation.NSURLSessionResponseDisposition
import platform.Foundation.NSURLSessionTask
import platform.Foundation.setHTTPBody
import platform.Foundation.setHTTPMethod
import platform.Foundation.setValue
import platform.darwin.NSObject

/** A failure of URLSession, with its NSURLError code. A timeout is named as Android names it, not in the phone's language. */
internal class NetError(val code: Long, message: String) : IOException(if (code == -1001L) "timed out" else message, null)

/** One request whose answer is read as it comes: the head first, then the body in the pieces URLSession hands over. */
internal class UrlStream private constructor() {
    val head = CompletableDeferred<NSHTTPURLResponse>()
    private val pieces = Channel<ByteArray>(Channel.UNLIMITED)
    private var buffer = ByteArray(0)
    private var ended = false
    private var task: NSURLSessionDataTask? = null

    fun cancel() {
        task?.cancel()
    }

    fun answered(response: NSURLResponse) {
        if (response is NSHTTPURLResponse) head.complete(response) else head.completeExceptionally(IOException("not an HTTP answer", null))
    }

    fun received(data: NSData) {
        pieces.trySend(data.toByteArray())
    }

    fun finished(error: NSError?) {
        val failure = error?.let { NetError(it.code, it.localizedDescription) }
        head.completeExceptionally(failure ?: IOException("no answer", null))
        pieces.close(failure)
    }

    // Reads on until the buffer holds [bytes] or the body has ended.
    private suspend fun fill(bytes: Int) {
        while (buffer.size < bytes && !ended) {
            val next = pieces.receiveCatching()
            if (next.isClosed) {
                next.exceptionOrNull()?.let { throw it }
                ended = true
            } else {
                buffer += next.getOrThrow()
            }
        }
    }

    /** The next line without its end, as okio reads one; null at the end. */
    suspend fun readLine(): String? {
        var from = 0
        while (true) {
            for (i in from until buffer.size) {
                if (buffer[i] == NEWLINE) {
                    val line = buffer.copyOfRange(0, i).decodeToString().removeSuffix("\r")
                    buffer = buffer.copyOfRange(i + 1, buffer.size)
                    return line
                }
            }
            from = buffer.size
            if (ended) return if (buffer.isEmpty()) null else buffer.decodeToString().removeSuffix("\r").also { buffer = ByteArray(0) }
            fill(buffer.size + 1)
        }
    }

    suspend fun readAll(): ByteArray {
        fill(Int.MAX_VALUE)
        return buffer.also { buffer = ByteArray(0) }
    }

    /** Up to [bytes] of what is still to read, left to read. */
    suspend fun peek(bytes: Long): ByteArray {
        val want = bytes.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        fill(want)
        return buffer.copyOf(minOf(want, buffer.size))
    }

    companion object {
        private const val NEWLINE = '\n'.code.toByte()

        /** Starts [request]. [readMs] bounds each wait for data and [callMs] the whole call; 0 is no limit. */
        fun start(request: NSURLRequest, readMs: Long, callMs: Long): UrlStream {
            val stream = UrlStream()
            val config = NSURLSessionConfiguration.defaultSessionConfiguration.apply {
                timeoutIntervalForRequest = if (readMs > 0) readMs / 1000.0 else WEEK_S
                timeoutIntervalForResource = if (callMs > 0) callMs / 1000.0 else WEEK_S
            }
            val session = NSURLSession.sessionWithConfiguration(config, delegate = StreamDelegate(stream), delegateQueue = null)
            stream.task = session.dataTaskWithRequest(request).also { it.resume() }
            // The session lets its delegate go once the task is done.
            session.finishTasksAndInvalidate()
            return stream
        }

        private const val WEEK_S = 7 * 24 * 3600.0
    }
}

private class StreamDelegate(private val stream: UrlStream) : NSObject(), NSURLSessionDataDelegateProtocol {
    override fun URLSession(
        session: NSURLSession, dataTask: NSURLSessionDataTask, didReceiveResponse: NSURLResponse,
        completionHandler: (NSURLSessionResponseDisposition) -> Unit,
    ) {
        stream.answered(didReceiveResponse)
        completionHandler(NSURLSessionResponseAllow)
    }

    override fun URLSession(session: NSURLSession, dataTask: NSURLSessionDataTask, didReceiveData: NSData) = stream.received(didReceiveData)

    override fun URLSession(session: NSURLSession, task: NSURLSessionTask, didCompleteWithError: NSError?) = stream.finished(didCompleteWithError)
}

/** A request to [url] by [method], with [headers] in order and [body]. */
internal fun urlRequest(method: String, url: String, headers: List<Pair<String, String>>, body: ByteArray?): NSMutableURLRequest =
    NSMutableURLRequest.requestWithURL(NSURL.URLWithString(url) ?: throw IllegalArgumentException("no URL: $url")).apply {
        setHTTPMethod(method)
        headers.forEach { (name, value) -> setValue(value, forHTTPHeaderField = name) }
        if (body != null) setHTTPBody(body.toNSData())
    }

internal actual suspend fun <T> httpLines(
    url: String, headers: Map<String, String>, body: ByteArray, connectMs: Int, readMs: Int, read: suspend (code: Int, line: suspend () -> String?) -> T,
): T {
    checkOnline()
    val stream = UrlStream.start(urlRequest("POST", url, headers.toList(), body), readMs.toLong(), 0)
    try {
        val head = stream.head.await()
        return read(head.statusCode.toInt()) { stream.readLine() }
    } finally {
        stream.cancel()
    }
}
