@file:OptIn(ExperimentalForeignApi::class)

package com.macedonga.visor.core.assistant

import com.macedonga.visor.core.protocol.OnceFlag
import com.macedonga.visor.core.transport.IOException
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import platform.posix.AF_INET
import platform.posix.EAGAIN
import platform.posix.EWOULDBLOCK
import platform.posix.F_GETFL
import platform.posix.F_SETFL
import platform.posix.O_NONBLOCK
import platform.posix.SOCK_STREAM
import platform.posix.SOL_SOCKET
import platform.posix.SO_NOSIGPIPE
import platform.posix.SO_RCVTIMEO
import platform.posix.SO_REUSEADDR
import platform.posix.accept
import platform.posix.bind
import platform.posix.errno
import platform.posix.fcntl
import platform.posix.getsockname
import platform.posix.listen
import platform.posix.memset
import platform.posix.recv
import platform.posix.send
import platform.posix.setsockopt
import platform.posix.sockaddr_in
import platform.posix.socket
import platform.posix.socklen_tVar
import platform.posix.timeval

// A BSD socket on 127.0.0.1. Its accept does not block, so a wait can be cancelled between tries.

internal actual class Loopback(private val fd: Int, actual val port: Int) {
    private val closed = OnceFlag()

    actual suspend fun await(path: String): String {
        try {
            var target = ""
            while (!target.startsWith(path)) {
                val client = accept(fd, null, null)
                if (client < 0) {
                    if (errno != EAGAIN && errno != EWOULDBLOCK) throw IOException("the sign-in's socket closed ($errno)", null)
                    delay(POLL_MS)
                    continue
                }
                target = withContext(Dispatchers.IO) { answer(client) }
            }
            return "http://127.0.0.1:$port$target"
        } finally {
            close()
        }
    }

    // The request line's target; the browser gets the page back.
    private fun answer(client: Int): String {
        try {
            // An accepted socket keeps the listener's O_NONBLOCK on Darwin; this one waits, for five seconds at most.
            fcntl(client, F_SETFL, fcntl(client, F_GETFL) and O_NONBLOCK.inv())
            memScoped {
                val one = alloc<IntVar>().apply { value = 1 }
                setsockopt(client, SOL_SOCKET, SO_NOSIGPIPE, one.ptr, sizeOf<IntVar>().convert())
                val wait = alloc<timeval>().apply {
                    tv_sec = 5
                    tv_usec = 0
                }
                setsockopt(client, SOL_SOCKET, SO_RCVTIMEO, wait.ptr, sizeOf<timeval>().convert())
            }
            val line = ByteArray(MAX_LINE)
            var size = 0
            while (size < line.size) {
                val n = line.usePinned { recv(client, it.addressOf(size), (line.size - size).convert(), 0) }.toInt()
                if (n <= 0) break
                size += n
                if (line.copyOf(size).any { it == '\n'.code.toByte() }) break
            }
            LOOPBACK_ANSWER.usePinned { send(client, it.addressOf(0), LOOPBACK_ANSWER.size.convert(), 0) }
            return line.copyOf(size).decodeToString().substringBefore('\n').trim().split(' ').getOrNull(1).orEmpty()
        } finally {
            platform.posix.close(client)
        }
    }

    actual fun close() {
        if (closed.raise()) platform.posix.close(fd)
    }
}

internal actual fun loopback(port: Int): Loopback {
    val fd = socket(AF_INET, SOCK_STREAM, 0)
    if (fd < 0) throw IOException("no socket ($errno)", null)
    try {
        val bound = memScoped {
            val one = alloc<IntVar>().apply { value = 1 }
            setsockopt(fd, SOL_SOCKET, SO_REUSEADDR, one.ptr, sizeOf<IntVar>().convert())
            val address = alloc<sockaddr_in>()
            memset(address.ptr, 0, sizeOf<sockaddr_in>().convert())
            address.sin_len = sizeOf<sockaddr_in>().convert()
            address.sin_family = AF_INET.convert()
            address.sin_port = swapped(port).convert()
            // 127.0.0.1, its bytes in network order.
            address.sin_addr.s_addr = 0x0100007Fu
            if (bind(fd, address.ptr.reinterpret(), sizeOf<sockaddr_in>().convert()) != 0) throw IOException("port $port is taken ($errno)", null)
            if (listen(fd, 1) != 0) throw IOException("the socket does not listen ($errno)", null)
            val length = alloc<socklen_tVar>().apply { value = sizeOf<sockaddr_in>().convert() }
            getsockname(fd, address.ptr.reinterpret(), length.ptr)
            swapped(address.sin_port.toInt())
        }
        fcntl(fd, F_SETFL, fcntl(fd, F_GETFL) or O_NONBLOCK)
        return Loopback(fd, bound)
    } catch (error: Throwable) {
        platform.posix.close(fd)
        throw error
    }
}

// A port between this phone's byte order and the network's.
private fun swapped(port: Int): Int = ((port and 0xFF) shl 8) or ((port shr 8) and 0xFF)

private const val POLL_MS = 200L
private const val MAX_LINE = 8192
