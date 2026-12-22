package com.macedonga.visor.core.link

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.net.Socket
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket

/**
 * One connection's bytes: lines of JSON, and on the files channel the raw bytes between them. The TLS socket sits on
 * a plain one, and closing goes to the plain one: closing a TLS socket waits for its writer, which may be stuck.
 */
internal class Wire(private val plain: Socket, val socket: SSLSocket) {
    private val input = BufferedInputStream(socket.inputStream, BUFFER)
    private val output = BufferedOutputStream(socket.outputStream, BUFFER)

    /** When the last bytes came or went: a stuck transfer shows as this standing still. */
    @Volatile
    var moved: Long = System.currentTimeMillis()
        private set

    val closed: Boolean get() = plain.isClosed

    /** The next line, without its newline. Null when the other side closed between lines. */
    fun line(max: Int): String? {
        val bytes = ByteArrayOutputStream(256)
        while (true) {
            val b = input.read()
            if (b < 0) {
                if (bytes.size() == 0) return null
                throw EOFException("Cut off in a line")
            }
            if (b == '\n'.code) {
                moved = System.currentTimeMillis()
                return String(bytes.toByteArray(), Charsets.UTF_8)
            }
            if (bytes.size() >= max) throw IOException("A line over $max bytes")
            bytes.write(b)
        }
    }

    /** Fills [into] up to [length], or throws when the bytes stop early. */
    fun read(into: ByteArray, length: Int = into.size) {
        var at = 0
        while (at < length) {
            val n = input.read(into, at, length - at)
            if (n < 0) throw EOFException("Cut off in a file")
            at += n
            moved = System.currentTimeMillis()
        }
    }

    @Synchronized
    fun send(line: String) {
        output.write(line.toByteArray(Charsets.UTF_8))
        output.write('\n'.code)
        output.flush()
        moved = System.currentTimeMillis()
    }

    /** Raw bytes; [flush] sends what is waiting. */
    @Synchronized
    fun write(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size) {
        output.write(bytes, offset, length)
        moved = System.currentTimeMillis()
    }

    @Synchronized
    fun flush() {
        output.flush()
        moved = System.currentTimeMillis()
    }

    fun timeout(ms: Int) {
        plain.soTimeout = ms
    }

    fun close() {
        runCatching { plain.close() }
    }

    companion object {
        private const val BUFFER = 64 * 1024

        /** TLS 1.3 over [plain], which is already connected. Throws when the handshake fails; [plain] is closed then. */
        fun over(plain: Socket, context: SSLContext, server: Boolean): Wire {
            try {
                plain.tcpNoDelay = true
                plain.keepAlive = true
                plain.soTimeout = Link.GREETING_MS
                val socket = context.socketFactory.createSocket(plain, plain.inetAddress.hostAddress, plain.port, true) as SSLSocket
                socket.enabledProtocols = arrayOf("TLSv1.3")
                if (server) {
                    socket.useClientMode = false
                    socket.needClientAuth = true
                }
                socket.startHandshake()
                return Wire(plain, socket)
            } catch (e: Exception) {
                runCatching { plain.close() }
                throw e
            }
        }
    }
}
