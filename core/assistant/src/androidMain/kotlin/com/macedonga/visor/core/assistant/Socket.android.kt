package com.macedonga.visor.core.assistant

import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okio.ByteString
import okio.ByteString.Companion.toByteString

private fun socketClient(followRedirects: Boolean): OkHttpClient = OkHttpClient.Builder()
    .connectTimeout(10, TimeUnit.SECONDS)
    .readTimeout(0, TimeUnit.MILLISECONDS)
    .pingInterval(20, TimeUnit.SECONDS)
    .followRedirects(followRedirects)
    .followSslRedirects(followRedirects)
    .build()

private val sockets: OkHttpClient by lazy { socketClient(true) }
private val stayingSockets: OkHttpClient by lazy { socketClient(false) }

internal actual fun openWebSocket(
    url: String,
    headers: Map<String, String>,
    listener: WebSocketListener,
    followRedirects: Boolean,
): WebSocket {
    checkOnline()
    val socket = OkSocket()
    val request = Request.Builder().url(url).apply { headers.forEach { (name, value) -> header(name, value) } }.build()
    val client = if (followRedirects) sockets else stayingSockets
    socket.inner = client.newWebSocket(request, object : okhttp3.WebSocketListener() {
        // A callback can come before newWebSocket returns, so each one names the socket.
        private fun on(webSocket: okhttp3.WebSocket): WebSocket = socket.also { it.inner = webSocket }

        override fun onOpen(webSocket: okhttp3.WebSocket, response: Response) = listener.onOpen(on(webSocket))
        override fun onMessage(webSocket: okhttp3.WebSocket, text: String) = listener.onMessage(on(webSocket), text)
        override fun onMessage(webSocket: okhttp3.WebSocket, bytes: ByteString) = listener.onMessage(on(webSocket), bytes.toByteArray())
        override fun onClosing(webSocket: okhttp3.WebSocket, code: Int, reason: String) = listener.onClosing(on(webSocket), code, reason)
        override fun onClosed(webSocket: okhttp3.WebSocket, code: Int, reason: String) = listener.onClosed(on(webSocket), code, reason)
        override fun onFailure(webSocket: okhttp3.WebSocket, t: Throwable, response: Response?) = listener.onFailure(on(webSocket), t, response?.code)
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
