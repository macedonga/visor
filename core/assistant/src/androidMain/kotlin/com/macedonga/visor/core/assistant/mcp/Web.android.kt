package com.macedonga.visor.core.assistant.mcp

import android.graphics.BitmapFactory
import com.macedonga.visor.core.assistant.offline
import com.macedonga.visor.core.transport.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLHandshakeException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull as okHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

internal actual typealias HttpUrl = okhttp3.HttpUrl

internal actual fun String.toHttpUrlOrNull(): HttpUrl? = okHttpUrl()

private val JSON = "application/json".toMediaType()

internal actual class Web private constructor(private val http: OkHttpClient) {
    actual constructor(connectMs: Long, readMs: Long, writeMs: Long, callMs: Long) : this(
        OkHttpClient.Builder()
            .connectTimeout(connectMs, TimeUnit.MILLISECONDS).readTimeout(readMs, TimeUnit.MILLISECONDS)
            .writeTimeout(writeMs, TimeUnit.MILLISECONDS).callTimeout(callMs, TimeUnit.MILLISECONDS)
            .build(),
    )

    // One connection pool for both.
    actual fun with(readMs: Long, callMs: Long): Web =
        Web(http.newBuilder().readTimeout(readMs, TimeUnit.MILLISECONDS).callTimeout(callMs, TimeUnit.MILLISECONDS).build())

    actual suspend fun <T> fetch(request: WebRequest, read: suspend (Reply) -> T): T {
        if (offline) throw IOException("offline", null).asMcp()
        return http.newCall(request.ok()).fetch(read)
    }

    actual fun fire(request: WebRequest) {
        if (offline) return
        http.newCall(request.ok()).enqueue(object : Callback {
            override fun onFailure(call: Call, e: java.io.IOException) = Unit
            override fun onResponse(call: Call, response: Response) = response.close()
        })
    }
}

private fun WebRequest.ok(): Request = Request.Builder().url(url).apply {
    headers.forEach { (name, value) -> header(name, value) }
    when {
        json != null -> method(method, json.toRequestBody(JSON))
        form != null -> method(method, FormBody.Builder().apply { form.forEach { (name, value) -> add(name, value) } }.build())
        method == "DELETE" -> delete()
        else -> method(method, null)
    }
}.build()

/** Runs the call, cancelled for real with the coroutine; [read] gets the response, which is closed after. */
private suspend fun <T> Call.fetch(read: suspend (Reply) -> T): T = coroutineScope {
    val call = this@fetch
    val watcher = launch { try { awaitCancellation() } finally { call.cancel() } }
    try {
        withContext(Dispatchers.IO) { call.execute().use { read(OkReply(it)) } }
    } catch (error: IOException) {
        currentCoroutineContext().ensureActive()
        throw error.asMcp()
    } finally {
        watcher.cancel()
    }
}

private class OkReply(private val response: Response) : Reply {
    override val code: Int get() = response.code
    override val isSuccessful: Boolean get() = response.isSuccessful
    override val url: HttpUrl get() = response.request.url
    override val contentType: String? get() = response.body.contentType()?.let { "${it.type}/${it.subtype}" }
    override val contentLength: Long get() = response.body.contentLength()
    override fun header(name: String): String? = response.header(name)
    override suspend fun string(): String = response.body.string()
    override suspend fun peek(bytes: Long): ByteArray = response.peekBody(bytes).bytes()
    override suspend fun readLine(): String? = response.body.source().readUtf8Line()
}

internal actual fun IOException.asMcp(): McpException = when {
    this is McpException -> this
    // Android 16's local network protection refuses the connect with EPERM.
    "EPERM" in message.orEmpty() || message.orEmpty().contains("permission denied", ignoreCase = true) ->
        McpException(McpException.Kind.LOCAL_NETWORK, "Android refused the local network", cause = this)
    this is InterruptedIOException -> McpException(McpException.Kind.TIMEOUT, "the server took too long", cause = this)
    this is UnknownHostException -> McpException(McpException.Kind.UNREACHABLE, "no such address (${message.orEmpty()})", cause = this)
    this is ConnectException || this is NoRouteToHostException -> McpException(McpException.Kind.UNREACHABLE, "nothing answers there", cause = this)
    this is SSLHandshakeException -> McpException(McpException.Kind.UNREACHABLE, "secure connection failed: ${message.orEmpty()}", cause = this)
    else -> McpException(McpException.Kind.LOST, message ?: javaClass.simpleName, cause = this)
}

internal actual fun imageSides(bytes: ByteArray): Pair<Int, Int>? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    return if (bounds.outWidth > 0 && bounds.outHeight > 0) bounds.outWidth to bounds.outHeight else null
}
