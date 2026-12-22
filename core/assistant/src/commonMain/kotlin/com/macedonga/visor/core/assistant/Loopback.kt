package com.macedonga.visor.core.assistant

import com.macedonga.visor.core.assistant.mcp.OAuthRedirects

/** A socket on 127.0.0.1 that a sign-in's browser comes back to. */
internal expect class Loopback {
    val port: Int

    /**
     * The first request to [path], as its full address; every request gets [LOOPBACK_ANSWER]. The socket is closed
     * after, and cancelling closes it.
     */
    suspend fun await(path: String): String
    fun close()
}

/** A [Loopback] at [port] or, with 0, any free one; bound before the browser opens. Throws when the port is taken. */
internal expect fun loopback(port: Int): Loopback

/** The answer to the browser: a page that sends the person back to the app. */
internal val LOOPBACK_ANSWER: ByteArray by lazy {
    val page = ("<!doctype html><meta name=viewport content='width=device-width'><body style='font:16px sans-serif;" +
        "background:#000;color:#fff;display:grid;place-items:center;height:90vh'><div style='text-align:center'>" +
        "<a href='${OAuthRedirects.APP}' style='background:#fff;color:#000;padding:12px 24px;border-radius:999px;text-decoration:none'>Visor</a></div>" +
        "<script>location.href='${OAuthRedirects.APP}'</script>").encodeToByteArray()
    "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${page.size}\r\nConnection: close\r\n\r\n".encodeToByteArray() + page
}
