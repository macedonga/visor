package com.macedonga.visor.core.assistant.mcp

import com.macedonga.visor.core.transport.IOException

// What the MCP servers are spoken to with. On Android these are OkHttp's own classes, so every request is what it was;
// an iPhone has URLSession under the same names (Web.ios.kt).

/** A web address, parsed and resolved as OkHttp does. */
internal expect class HttpUrl {
    val scheme: String
    val host: String
    val port: Int
    val encodedPath: String

    /** [link] read against this address; null when it is not one. */
    fun resolve(link: String): HttpUrl?
    fun newBuilder(): Builder

    class Builder {
        fun host(host: String): Builder
        fun port(port: Int): Builder
        fun encodedPath(encodedPath: String): Builder
        fun query(query: String?): Builder
        fun fragment(fragment: String?): Builder
        fun addQueryParameter(name: String, value: String?): Builder
        fun build(): HttpUrl
    }

    companion object {
        fun defaultPort(scheme: String): Int
    }
}

/** This text as a web address of http or https; null when it is none. */
internal expect fun String.toHttpUrlOrNull(): HttpUrl?

/** One request: a body of [json], or of [form] fields, or none. Each header replaces one of the same name before it. */
internal class WebRequest(
    val method: String,
    val url: HttpUrl,
    val headers: List<Pair<String, String>> = emptyList(),
    val json: String? = null,
    val form: List<Pair<String, String>>? = null,
)

/** The answer to a request, read while it is open. */
internal interface Reply {
    val code: Int
    val isSuccessful: Boolean get() = code in 200..299

    /** Where the answer came from, after any redirect. */
    val url: HttpUrl

    /** "type/subtype", without parameters; null when the answer names none. */
    val contentType: String?

    /** The body's length, -1 when unknown. */
    val contentLength: Long
    fun header(name: String): String?
    suspend fun string(): String

    /** Up to [bytes] of the body, which is still there to read after. */
    suspend fun peek(bytes: Long): ByteArray

    /** The next line of the body without its end; null at the end. */
    suspend fun readLine(): String?
}

/** A client with these timeouts in ms, 0 for none: [callMs] bounds a whole call. */
internal expect class Web(connectMs: Long, readMs: Long, writeMs: Long, callMs: Long) {
    /** The same client, with another read timeout and limit on a call. */
    fun with(readMs: Long, callMs: Long): Web

    /**
     * Runs [request]: [read] gets the answer, closed after. Cancelling the coroutine ends the call for real. A request
     * that gets no answer, or an answer cut off, throws [McpException].
     */
    suspend fun <T> fetch(request: WebRequest, read: suspend (Reply) -> T): T

    /** Sends [request] and forgets it. */
    fun fire(request: WebRequest)
}

/** An I/O failure in the words of [McpException]. */
internal expect fun IOException.asMcp(): McpException
