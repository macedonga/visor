package com.macedonga.visor.core.media

import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import kotlin.concurrent.withLock

internal actual fun rtmpServer(url: String): RtmpServer {
    val uri = URI(url)
    val secure = uri.scheme.equals("rtmps", ignoreCase = true)
    val port = if (uri.port > 0) uri.port else if (secure) 443 else 1935
    return RtmpServer(secure, uri.host, port, uri.path.trim('/'), uri.toString())
}

internal actual class RtmpLink actual constructor(private val server: RtmpServer) {
    private lateinit var socket: Socket
    @Volatile private var tcp: Socket? = null
    private lateinit var input: DataInputStream
    private lateinit var output: OutputStream

    actual fun connect() {
        val plain = Socket().apply { tcpNoDelay = true }
        tcp = plain
        plain.connect(InetSocketAddress(server.host, server.port), 8_000)
        // Bounds the TLS and RTMP handshakes against a server that accepts and never answers.
        plain.soTimeout = 10_000
        socket = if (server.secure) {
            val tls = (SSLSocketFactory.getDefault() as SSLSocketFactory).createSocket(plain, server.host, server.port, true) as SSLSocket
            tls.startHandshake()
            // A bare SSLSocket checks the chain but not the name.
            if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(server.host, tls.session)) {
                tls.close()
                throw SSLPeerUnverifiedException("the certificate is not for ${server.host}")
            }
            tls
        } else plain
        input = DataInputStream(socket.getInputStream().buffered(64 * 1024))
        output = BufferedOutputStream(socket.getOutputStream(), 64 * 1024)
    }

    actual fun handshaken() {
        socket.soTimeout = 0
    }

    actual fun read(): Int = input.readUnsignedByte()

    actual fun readFully(into: ByteArray) = input.readFully(into)

    actual fun write(b: Int) = output.write(b)

    actual fun write(bytes: ByteArray, from: Int, count: Int) = output.write(bytes, from, count)

    actual fun flush() = output.flush()

    actual fun close() = socket.close()

    actual fun abort() {
        runCatching { tcp?.close() }
    }
}

internal actual class TimedLock actual constructor() {
    private val lock = ReentrantLock()

    actual fun <T> withLock(block: () -> T): T = lock.withLock(block)

    actual fun tryLock(ms: Long): Boolean = lock.tryLock(ms, TimeUnit.MILLISECONDS)

    actual fun unlock() = lock.unlock()
}
