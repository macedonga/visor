@file:OptIn(ExperimentalForeignApi::class)

package com.macedonga.visor.core.assistant

import com.macedonga.visor.core.protocol.OnceFlag
import com.macedonga.visor.core.transport.IOException
import kotlin.concurrent.Volatile
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import platform.Foundation.NSData
import platform.Foundation.NSError
import platform.Foundation.NSHTTPURLResponse
import platform.Foundation.NSMutableURLRequest
import platform.Foundation.NSURL
import platform.Foundation.NSURLSession
import platform.Foundation.NSURLSessionConfiguration
import platform.Foundation.NSURLSessionTask
import platform.Foundation.NSURLSessionTaskStateRunning
import platform.Foundation.NSURLSessionWebSocketCloseCode
import platform.Foundation.NSURLSessionWebSocketDelegateProtocol
import platform.Foundation.NSURLSessionWebSocketMessage
import platform.Foundation.NSURLSessionWebSocketTask
import platform.Foundation.setValue
import platform.darwin.NSObject

// URLSession's WebSocket task. It pings by hand: URLSession keeps no interval of its own.
internal actual fun openWebSocket(
    url: String,
    headers: Map<String, String>,
    listener: WebSocketListener,
    followRedirects: Boolean,
): WebSocket {
    checkOnline()
    val request = NSMutableURLRequest.requestWithURL(NSURL.URLWithString(url) ?: throw IllegalArgumentException("no URL: $url")).apply {
        headers.forEach { (name, value) -> setValue(value, forHTTPHeaderField = name) }
    }
    val socket = UrlSocket(listener)
    val session = NSURLSession.sessionWithConfiguration(NSURLSessionConfiguration.defaultSessionConfiguration, delegate = SocketDelegate(socket, followRedirects), delegateQueue = null)
    socket.start(session, session.webSocketTaskWithRequest(request))
    return socket
}

private class UrlSocket(private val listener: WebSocketListener) : WebSocket {
    private val ended = OnceFlag()
    private val pings = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var task: NSURLSessionWebSocketTask? = null

    @Volatile
    private var opened = false

    fun start(session: NSURLSession, task: NSURLSessionWebSocketTask) {
        this.task = task
        task.resume()
        receive(task)
        // A socket that never opens is given up after ten seconds.
        pings.launch {
            delay(CONNECT_MS)
            if (opened) return@launch
            end { listener.onFailure(this@UrlSocket, IOException("no connection in 10 s", null), null) }
            task.cancel()
            session.finishTasksAndInvalidate()
        }
    }

    private fun receive(task: NSURLSessionWebSocketTask) {
        task.receiveMessageWithCompletionHandler { message: NSURLSessionWebSocketMessage?, error: NSError? ->
            if (error != null || message == null) return@receiveMessageWithCompletionHandler
            message.string?.let { listener.onMessage(this, it) } ?: message.data?.let { listener.onMessage(this, it.toByteArray()) }
            receive(task)
        }
    }

    // One of closed and failed is told, once.
    private fun end(tell: () -> Unit) {
        if (!ended.raise()) return
        pings.cancel()
        tell()
    }

    override fun send(text: String): Boolean = send(NSURLSessionWebSocketMessage(string = text))

    override fun send(bytes: ByteArray): Boolean = send(NSURLSessionWebSocketMessage(data = bytes.toNSData()))

    private fun send(message: NSURLSessionWebSocketMessage): Boolean {
        val t = task ?: return false
        if (t.state != NSURLSessionTaskStateRunning) return false
        t.sendMessage(message) { _: NSError? -> }
        return true
    }

    override fun close(code: Int, reason: String?): Boolean {
        val t = task ?: return false
        if (t.state != NSURLSessionTaskStateRunning) return false
        t.cancelWithCloseCode(code.toLong(), reason = reason?.encodeToByteArray()?.toNSData())
        return true
    }

    fun opened(webSocketTask: NSURLSessionWebSocketTask) {
        opened = true
        pings.launch {
            while (true) {
                delay(PING_MS)
                webSocketTask.sendPingWithPongReceiveHandler { _: NSError? -> }
            }
        }
        listener.onOpen(this)
    }

    fun closed(code: Int, reason: String) = end {
        listener.onClosing(this, code, reason)
        listener.onClosed(this, code, reason)
    }

    fun failed(error: NSError?, status: Int?, code: Int) = end {
        if (error != null) listener.onFailure(this, IOException(error.localizedDescription, null), status)
        else listener.onClosed(this, code, "")
    }
}

// The session's delegate: an Objective-C object, so apart from the Kotlin socket it speaks for.
private class SocketDelegate(private val socket: UrlSocket, private val followRedirects: Boolean) : NSObject(), NSURLSessionWebSocketDelegateProtocol {
    override fun URLSession(
        session: NSURLSession,
        task: NSURLSessionTask,
        willPerformHTTPRedirection: NSHTTPURLResponse,
        newRequest: platform.Foundation.NSURLRequest,
        completionHandler: (platform.Foundation.NSURLRequest?) -> Unit,
    ) {
        completionHandler(if (followRedirects) newRequest else null)
    }

    override fun URLSession(session: NSURLSession, webSocketTask: NSURLSessionWebSocketTask, didOpenWithProtocol: String?) = socket.opened(webSocketTask)

    override fun URLSession(session: NSURLSession, webSocketTask: NSURLSessionWebSocketTask, didCloseWithCode: NSURLSessionWebSocketCloseCode, reason: NSData?) {
        socket.closed(didCloseWithCode.toInt(), reason?.toByteArray()?.decodeToString().orEmpty())
        session.finishTasksAndInvalidate()
    }

    override fun URLSession(session: NSURLSession, task: NSURLSessionTask, didCompleteWithError: NSError?) {
        val status = (task.response as? NSHTTPURLResponse)?.statusCode?.toInt()?.takeIf { it != 101 }
        socket.failed(didCompleteWithError, status, (task as? NSURLSessionWebSocketTask)?.closeCode?.toInt() ?: 1000)
        session.finishTasksAndInvalidate()
    }
}

private const val CONNECT_MS = 10_000L
private const val PING_MS = 20_000L
