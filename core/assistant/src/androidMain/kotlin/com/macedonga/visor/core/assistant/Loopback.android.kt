package com.macedonga.visor.core.assistant

import java.net.InetAddress
import java.net.ServerSocket
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal actual class Loopback(private val server: ServerSocket) {
    actual val port: Int get() = server.localPort

    actual suspend fun await(path: String): String = coroutineScope {
        val port = server.localPort
        val watcher = launch { try { awaitCancellation() } finally { close() } }
        try {
            withContext(Dispatchers.IO) {
                var target = ""
                while (!target.startsWith(path)) {
                    target = server.accept().use { socket ->
                        val line = socket.getInputStream().bufferedReader().readLine().orEmpty()
                        socket.getOutputStream().apply {
                            write(LOOPBACK_ANSWER)
                            flush()
                        }
                        line.split(' ').getOrNull(1).orEmpty()
                    }
                }
                "http://127.0.0.1:$port$target"
            }
        } finally {
            watcher.cancel()
            close()
        }
    }

    actual fun close() {
        runCatching { server.close() }
    }
}

internal actual fun loopback(port: Int): Loopback = Loopback(ServerSocket(port, 1, InetAddress.getByName("127.0.0.1")))
