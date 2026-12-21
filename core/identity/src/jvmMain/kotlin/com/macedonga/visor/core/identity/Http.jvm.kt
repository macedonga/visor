package com.macedonga.visor.core.identity

import java.net.HttpURLConnection
import java.net.URL

actual fun httpPost(url: String, headers: Map<String, String>, body: ByteArray): HttpReply {
    val connection = URL(url).openConnection() as HttpURLConnection
    try {
        connection.requestMethod = "POST"
        connection.doOutput = true
        connection.connectTimeout = TIMEOUT_MILLIS
        connection.readTimeout = TIMEOUT_MILLIS
        headers.forEach { (name, value) -> connection.setRequestProperty(name, value) }
        connection.outputStream.use { it.write(body) }
        val status = connection.responseCode
        val stream = if (status >= 400) connection.errorStream else connection.inputStream
        return HttpReply(status, stream?.use { it.readBytes() } ?: ByteArray(0))
    } finally {
        connection.disconnect()
    }
}

/** 30 s connect and read timeouts. */
object UrlConnectionPost : HttpPost {
    override fun post(url: String, headers: Map<String, String>, body: ByteArray): HttpReply =
        httpPost(url, headers, body)
}

private const val TIMEOUT_MILLIS = 30_000
