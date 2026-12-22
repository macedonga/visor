@file:OptIn(ExperimentalForeignApi::class)

package com.macedonga.visor.core.assistant.mcp

import com.macedonga.visor.core.assistant.NetError
import com.macedonga.visor.core.assistant.UrlStream
import com.macedonga.visor.core.assistant.toNSData
import com.macedonga.visor.core.assistant.urlEncode
import com.macedonga.visor.core.assistant.urlRequest
import com.macedonga.visor.core.assistant.offline
import com.macedonga.visor.core.transport.IOException
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import platform.Foundation.NSHTTPURLResponse
import platform.Foundation.NSURL
import platform.Foundation.NSURLComponents
import platform.UIKit.UIImage

// The iPhone's side of Web.kt: addresses read by Foundation, requests by URLSession.

internal actual class HttpUrl private constructor(
    actual val scheme: String,
    private val user: String,
    actual val host: String,
    actual val port: Int,
    actual val encodedPath: String,
    private val query: String?,
    private val fragment: String?,
) {
    actual fun resolve(link: String): HttpUrl? = NSURL.URLWithString(link, relativeToURL = NSURL.URLWithString(toString()))?.absoluteString?.toHttpUrlOrNull()

    actual fun newBuilder(): Builder = Builder(scheme, user, host, port, encodedPath, query, fragment)

    // As OkHttp writes one: the port only when it is not the scheme's own.
    override fun toString(): String = buildString {
        append(scheme).append("://")
        if (user.isNotEmpty()) append(user).append('@')
        append(if (':' in host) "[$host]" else host)
        if (port != defaultPort(scheme)) append(':').append(port)
        append(encodedPath)
        query?.let { append('?').append(it) }
        fragment?.let { append('#').append(it) }
    }

    override fun equals(other: Any?): Boolean = other is HttpUrl && other.toString() == toString()
    override fun hashCode(): Int = toString().hashCode()

    actual class Builder internal constructor(
        private val scheme: String,
        private val user: String,
        private var host: String,
        private var port: Int,
        private var encodedPath: String,
        private var query: String?,
        private var fragment: String?,
    ) {
        actual fun host(host: String): Builder = apply { this.host = host.lowercase() }
        actual fun port(port: Int): Builder = apply { this.port = port }
        actual fun encodedPath(encodedPath: String): Builder = apply { this.encodedPath = encodedPath }
        actual fun query(query: String?): Builder = apply { this.query = query }
        actual fun fragment(fragment: String?): Builder = apply { this.fragment = fragment }

        actual fun addQueryParameter(name: String, value: String?): Builder = apply {
            val pair = urlEncode(name).replace("+", "%20") + (value?.let { "=" + urlEncode(it).replace("+", "%20") } ?: "")
            query = query?.let { "$it&$pair" } ?: pair
        }

        actual fun build(): HttpUrl = HttpUrl(scheme, user, host, port, encodedPath.ifEmpty { "/" }, query, fragment)
    }

    actual companion object {
        actual fun defaultPort(scheme: String): Int = when (scheme) {
            "http" -> 80
            "https" -> 443
            else -> -1
        }

        fun parse(text: String): HttpUrl? {
            val parts = NSURLComponents.componentsWithString(text.trim()) ?: return null
            val scheme = parts.scheme?.lowercase()?.takeIf { it == "http" || it == "https" } ?: return null
            val host = parts.host?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
            val user = listOfNotNull(parts.percentEncodedUser, parts.percentEncodedPassword).joinToString(":")
            return HttpUrl(
                scheme, user, host, parts.port?.intValue ?: defaultPort(scheme), (parts.percentEncodedPath ?: "").ifEmpty { "/" },
                parts.percentEncodedQuery, parts.percentEncodedFragment,
            )
        }
    }
}

internal actual fun String.toHttpUrlOrNull(): HttpUrl? = HttpUrl.parse(this)

internal actual class Web actual constructor(private val connectMs: Long, private val readMs: Long, private val writeMs: Long, private val callMs: Long) {
    actual fun with(readMs: Long, callMs: Long): Web = Web(connectMs, readMs, writeMs, callMs)

    actual suspend fun <T> fetch(request: WebRequest, read: suspend (Reply) -> T): T {
        if (offline) throw IOException("offline", null).asMcp()
        val stream = start(request)
        try {
            val head = try {
                stream.head.await()
            } catch (error: IOException) {
                throw error.asMcp()
            }
            return try {
                read(UrlReply(head, stream, request.url))
            } catch (error: IOException) {
                throw error.asMcp()
            }
        } finally {
            stream.cancel()
        }
    }

    actual fun fire(request: WebRequest) {
        if (!offline) start(request)
    }

    private fun start(request: WebRequest): UrlStream {
        val body = when {
            request.json != null -> request.json.encodeToByteArray()
            request.form != null -> request.form.joinToString("&") { (k, v) -> urlEncode(k) + "=" + urlEncode(v) }.encodeToByteArray()
            else -> null
        }
        val type = when {
            request.json != null -> listOf("Content-Type" to "application/json; charset=utf-8")
            request.form != null -> listOf("Content-Type" to "application/x-www-form-urlencoded")
            else -> emptyList()
        }
        return UrlStream.start(urlRequest(request.method, request.url.toString(), type + request.headers, body), readMs, callMs)
    }
}

private class UrlReply(private val head: NSHTTPURLResponse, private val stream: UrlStream, asked: HttpUrl) : Reply {
    override val code: Int = head.statusCode.toInt()
    override val url: HttpUrl = head.URL?.absoluteString?.toHttpUrlOrNull() ?: asked
    override val contentType: String? = header("Content-Type")?.substringBefore(';')?.trim()?.lowercase()?.ifEmpty { null }
    override val contentLength: Long = head.expectedContentLength
    override fun header(name: String): String? = head.valueForHTTPHeaderField(name)
    override suspend fun string(): String = stream.readAll().decodeToString()
    override suspend fun peek(bytes: Long): ByteArray = stream.peek(bytes)
    override suspend fun readLine(): String? = stream.readLine()
}

internal actual fun IOException.asMcp(): McpException = when {
    this is McpException -> this
    this is NetError -> when (code) {
        -1001L -> McpException(McpException.Kind.TIMEOUT, "the server took too long", cause = this)
        -1003L, -1006L -> McpException(McpException.Kind.UNREACHABLE, "no such address (${message.orEmpty()})", cause = this)
        -1004L, -1005L, -1009L -> McpException(McpException.Kind.UNREACHABLE, "nothing answers there", cause = this)
        in -1206L..-1200L -> McpException(McpException.Kind.UNREACHABLE, "secure connection failed: ${message.orEmpty()}", cause = this)
        else -> McpException(McpException.Kind.UNREACHABLE, message.orEmpty(), cause = this)
    }
    else -> McpException(McpException.Kind.UNREACHABLE, message ?: this::class.simpleName.orEmpty(), cause = this)
}

internal actual fun imageSides(bytes: ByteArray): Pair<Int, Int>? =
    UIImage.imageWithData(bytes.toNSData())?.size?.useContents { if (width > 0 && height > 0) width.toInt() to height.toInt() else null }
