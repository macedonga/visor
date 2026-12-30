package com.macedonga.visor.core.assistant

import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okio.ByteString
import okio.ByteString.Companion.toByteString

private val sockets: OkHttpClient by lazy {
    OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()
}

internal actual fun openWebSocket(url: String, headers: Map<String, String>, listener: WebSocketListener): WebSocket {
    checkOnline()
    val socket = OkSocket()
    val request = Request.Builder().url(url).apply { headers.forEach { (name, value) -> header(name, value) } }.build()
    socket.inner = sockets.newWebSocket(request, object : okhttp3.WebSocketListener() {
        // A callback can come before newWebSocket returns, so each one names the socket.
        private fun on(webSocket: okhttp3.WebSocket): WebSocket = socket.also { it.inner = webSocket }

        override fun onOpen(webSocket: okhttp3.WebSocket, response: Response) = listener.onOpen(on(webSocket))
        override fun onMessage(webSocket: okhttp3.WebSocket, text: String) = listener.onMessage(on(webSocket), text)
        override fun onMessage(webSocket: okhttp3.WebSocket, bytes: ByteString) = listener.onMessage(on(webSocket), bytes.toByteArray())
        override fun onClosing(webSocket: okhttp3.WebSocket, code: Int, reason: String) = listener.onClosing(on(webSocket), code, reason)
        override fun onClosed(webSocket: okhttp3.WebSocket, code: Int, reason: String) = listener.onClosed(on(webSocket), code, reason)
        override fun onFailure(webSocket: okhttp3.WebSocket, t: Throwable, response: Response?) {
            val socket = on(webSocket)
            if (response == null) {
                return listener.onFailure(socket, t, null)
            }
            // The body is read only by a listener that wants the service's words: the first 8 KB, within two seconds
            // as a whole, where the socket set no earlier end.
            listener.onRefused(socket, t, response.code) {
                runCatching {
                    val source = response.body.source()
                    val timeout = source.timeout()
                    val end = System.nanoTime() + 2_000_000_000L
                    if (!timeout.hasDeadline() || timeout.deadlineNanoTime() > end) timeout.deadlineNanoTime(end)
                    source.request(8_192)
                    source.buffer.readString(minOf(source.buffer.size, 8_192L), Charsets.UTF_8)
                }.getOrNull()
            }
        }
    })
    return socket
}

private class OkSocket : WebSocket {
    @Volatile
    var inner: okhttp3.WebSocket? = null

    override fun send(text: String): Boolean = inner?.send(text) ?: false
    override fun send(bytes: ByteArray): Boolean = inner?.send(bytes.toByteString()) ?: false
    override fun close(code: Int, reason: String?): Boolean = inner?.close(code, reason) ?: false
}
