package com.macedonga.visor.core.assistant

/** A WebSocket, which a live model and Muse talk over. */
internal interface WebSocket {
    /** False when the socket is closing or gone. */
    fun send(text: String): Boolean
    fun send(bytes: ByteArray): Boolean
    fun close(code: Int, reason: String?): Boolean
}

/** What a [WebSocket] hears. */
internal interface WebSocketListener {
    fun onOpen(webSocket: WebSocket)
    fun onMessage(webSocket: WebSocket, text: String)

    /** A binary frame: the models send UTF-8 JSON in these too. */
    fun onMessage(webSocket: WebSocket, bytes: ByteArray) = onMessage(webSocket, bytes.decodeToString())

    /** The server began to close. */
    fun onClosing(webSocket: WebSocket, code: Int, reason: String)
    fun onClosed(webSocket: WebSocket, code: Int, reason: String)

    /** [status] is the server's HTTP status when it refused the socket. */
    fun onFailure(webSocket: WebSocket, error: Throwable, status: Int?)

    /**
     * The server refused the socket with [status] and [error]; [body] gives the start of its answer, read only by a
     * listener that asks for the service's own words.
     */
    fun onRefused(webSocket: WebSocket, error: Throwable, status: Int, body: () -> String?) = onFailure(webSocket, error, status)
}

/** Opens a WebSocket to [url]: ten seconds to connect, no limit on a quiet read, a ping every 20 s. */
internal expect fun openWebSocket(url: String, headers: Map<String, String>, listener: WebSocketListener): WebSocket
