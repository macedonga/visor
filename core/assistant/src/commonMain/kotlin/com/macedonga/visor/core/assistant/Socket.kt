package com.macedonga.visor.core.assistant

/** A WebSocket, which a live model talks over. */
internal interface WebSocket {
    /** False when the socket is closing or gone. */
    fun send(text: String): Boolean
    fun close(code: Int, reason: String?): Boolean
}

/** What a [WebSocket] hears. Text and binary frames both come as text: the models send UTF-8 JSON in either. */
internal interface WebSocketListener {
    fun onOpen(webSocket: WebSocket)
    fun onMessage(webSocket: WebSocket, text: String)

    /** The server began to close. */
    fun onClosing(webSocket: WebSocket, code: Int, reason: String)
    fun onClosed(webSocket: WebSocket, code: Int, reason: String)

    /** [status] is the server's HTTP status when it refused the socket. */
    fun onFailure(webSocket: WebSocket, error: Throwable, status: Int?)
}

/** Opens a WebSocket to [url]: ten seconds to connect, no limit on a quiet read, a ping every 20 s. */
internal expect fun openWebSocket(url: String, headers: Map<String, String>, listener: WebSocketListener): WebSocket
