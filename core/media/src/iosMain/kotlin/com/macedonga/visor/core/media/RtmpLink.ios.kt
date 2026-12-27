@file:OptIn(ExperimentalForeignApi::class)

package com.macedonga.visor.core.media

import kotlin.concurrent.Volatile
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import platform.Foundation.CFBridgingRelease
import platform.Foundation.NSDate
import platform.Foundation.NSError
import platform.Foundation.NSRecursiveLock
import platform.Foundation.NSURLComponents
import platform.Foundation.dateWithTimeIntervalSinceNow
import platform.Network._nw_parameters_configure_protocol_default_configuration
import platform.Network.nw_connection_cancel
import platform.Network.nw_connection_create
import platform.Network.nw_connection_force_cancel
import platform.Network.nw_connection_receive
import platform.Network.nw_connection_send
import platform.Network.nw_connection_set_queue
import platform.Network.nw_connection_set_state_changed_handler
import platform.Network.nw_connection_start
import platform.Network.nw_connection_state_cancelled
import platform.Network.nw_connection_state_failed
import platform.Network.nw_connection_state_ready
import platform.Network.nw_connection_state_waiting
import platform.Network.nw_connection_t
import platform.Network.nw_content_context_create
import platform.Network.nw_endpoint_create_host
import platform.Network.nw_error_copy_cf_error
import platform.Network.nw_error_t
import platform.Network.nw_parameters_copy_default_protocol_stack
import platform.Network.nw_parameters_create
import platform.Network.nw_parameters_create_secure_tcp
import platform.Network.nw_protocol_stack_set_transport_protocol
import platform.Network.nw_tcp_create_options
import platform.Network.nw_tcp_options_set_connection_timeout
import platform.Network.nw_tcp_options_set_no_delay
import platform.darwin.DISPATCH_TIME_FOREVER
import platform.darwin.DISPATCH_TIME_NOW
import platform.darwin.dispatch_data_apply
import platform.darwin.dispatch_data_create
import platform.darwin.dispatch_data_get_size
import platform.darwin.dispatch_data_t
import platform.darwin.dispatch_queue_create
import platform.darwin.dispatch_semaphore_create
import platform.darwin.dispatch_semaphore_signal
import platform.darwin.dispatch_semaphore_wait
import platform.darwin.dispatch_time

internal actual fun rtmpServer(url: String): RtmpServer {
    val parts = NSURLComponents.componentsWithString(url) ?: throw RtmpException("$url does not read as an address")
    val secure = parts.scheme?.lowercase() == "rtmps"
    val port = parts.port?.intValue?.takeIf { it > 0 } ?: if (secure) 443 else 1935
    return RtmpServer(secure, parts.host, port, parts.path.orEmpty().trim('/'), url)
}

/**
 * The iPhone's connection to an RTMP server, on Network.framework: TCP with no delay, TLS for rtmps with the system's
 * own checks of the certificate and its name. Reads and writes block the calling thread, as a socket's do.
 */
internal actual class RtmpLink actual constructor(private val server: RtmpServer) {
    private val queue = dispatch_queue_create("visor.rtmp", null)
    @Volatile private var connection: nw_connection_t = null
    @Volatile private var readTimeoutMs = HANDSHAKE_MS
    private var chunk = ByteArray(0)
    private var at = 0
    private val out = ByteRun(BUFFER)

    actual fun connect() {
        val host = server.host ?: throw RtmpException("the server address has no host")
        val tcp: (platform.Network.nw_protocol_options_t) -> Unit = { options ->
            nw_tcp_options_set_no_delay(options, true)
            nw_tcp_options_set_connection_timeout(options, CONNECT_S)
        }
        val parameters = if (server.secure) {
            nw_parameters_create_secure_tcp(_nw_parameters_configure_protocol_default_configuration, tcp)
        } else {
            // Kotlin would hand iOS a wrapper of its "no TLS" constant, not the constant.
            nw_parameters_create().also { plain ->
                val options = nw_tcp_create_options()
                tcp(options)
                nw_protocol_stack_set_transport_protocol(nw_parameters_copy_default_protocol_stack(plain), options)
            }
        }
        val made = nw_connection_create(nw_endpoint_create_host(host, server.port.toString()), parameters)
        connection = made
        val settled = dispatch_semaphore_create(0)
        var up = false
        var why: String? = null
        nw_connection_set_state_changed_handler(made) { state, error ->
            when (state) {
                nw_connection_state_ready -> up = true
                // Waiting is a connection that could not be made, tried again when the network changes.
                nw_connection_state_waiting, nw_connection_state_failed -> why = words(error)
                nw_connection_state_cancelled -> why = why ?: "the connection closed"
                else -> return@nw_connection_set_state_changed_handler
            }
            dispatch_semaphore_signal(settled)
        }
        nw_connection_set_queue(made, queue)
        nw_connection_start(made)
        val answered = dispatch_semaphore_wait(settled, dispatch_time(DISPATCH_TIME_NOW, SETTLE_MS * 1_000_000)) == 0L
        if (!answered || !up) {
            abort()
            throw RtmpException(if (!answered) "nothing answered on $host:${server.port}" else why ?: "no connection to $host")
        }
    }

    actual fun handshaken() {
        readTimeoutMs = 0
    }

    actual fun read(): Int {
        if (at >= chunk.size) fill()
        return chunk[at++].toInt() and 0xFF
    }

    actual fun readFully(into: ByteArray) {
        var got = 0
        while (got < into.size) {
            if (at >= chunk.size) fill()
            val n = minOf(into.size - got, chunk.size - at)
            chunk.copyInto(into, got, at, at + n)
            at += n
            got += n
        }
    }

    // The next bytes the server sent, waited for.
    private fun fill() {
        val c = connection ?: throw RtmpException("the connection closed")
        val done = dispatch_semaphore_create(0)
        var data: ByteArray? = null
        var why: String? = null
        nw_connection_receive(c, 1u, BUFFER.convert()) { content, _, _, error ->
            if (content != null) data = bytesOf(content)
            if (error != null) why = words(error)
            dispatch_semaphore_signal(done)
        }
        val limit = readTimeoutMs
        val until = if (limit > 0) dispatch_time(DISPATCH_TIME_NOW, limit * 1_000_000) else DISPATCH_TIME_FOREVER
        if (dispatch_semaphore_wait(done, until) != 0L) {
            abort()
            throw RtmpException("the server did not answer in time")
        }
        val got = data
        if (got == null || got.isEmpty()) throw RtmpException(why ?: "the connection closed")
        chunk = got
        at = 0
    }

    actual fun write(b: Int) {
        out.write(b)
        if (out.size >= BUFFER) flush()
    }

    actual fun write(bytes: ByteArray, from: Int, count: Int) {
        var off = from
        val end = from + count
        while (off < end) {
            val n = minOf(end - off, BUFFER - out.size)
            out.write(bytes, off, n)
            off += n
            if (out.size >= BUFFER) flush()
        }
    }

    /** Sends what is buffered and waits until the network has taken it, as a blocking socket does. */
    actual fun flush() {
        if (out.size == 0) return
        val bytes = out.toByteArray()
        out.reset()
        val c = connection ?: throw RtmpException("the connection closed")
        // A null destructor copies the bytes.
        val content = bytes.usePinned { dispatch_data_create(it.addressOf(0), bytes.size.convert(), null, null) }
        // Not _nw_content_context_default_message: Kotlin takes that constant for a block and throws, which ends the app.
        val context = nw_content_context_create("visor")
        val done = dispatch_semaphore_create(0)
        var why: String? = null
        nw_connection_send(c, content, context, true) { error ->
            if (error != null) why = words(error)
            dispatch_semaphore_signal(done)
        }
        dispatch_semaphore_wait(done, DISPATCH_TIME_FOREVER)
        why?.let { throw RtmpException(it) }
    }

    actual fun close() {
        connection?.let { nw_connection_cancel(it) }
    }

    actual fun abort() {
        val c = connection ?: return
        connection = null
        nw_connection_force_cancel(c)
    }

    private companion object {
        const val BUFFER = 64 * 1024
        const val CONNECT_S = 8u
        // The TLS and RTMP handshakes, bounded against a server that accepts and never answers.
        const val HANDSHAKE_MS = 10_000L
        const val SETTLE_MS = 18_000L
    }
}

private fun words(error: nw_error_t): String =
    (CFBridgingRelease(nw_error_copy_cf_error(error)) as? NSError)?.localizedDescription ?: "the network refused"

private fun bytesOf(data: dispatch_data_t): ByteArray {
    val out = ByteArray(dispatch_data_get_size(data).toInt())
    dispatch_data_apply(data) { _, offset, buffer, size ->
        val n = size.toInt()
        if (n > 0 && buffer != null) buffer.reinterpret<ByteVar>().readBytes(n).copyInto(out, offset.toInt())
        true
    }
    return out
}

internal actual class TimedLock actual constructor() {
    private val lock = NSRecursiveLock()

    actual fun <T> withLock(block: () -> T): T {
        lock.lock()
        try {
            return block()
        } finally {
            lock.unlock()
        }
    }

    actual fun tryLock(ms: Long): Boolean = lock.lockBeforeDate(NSDate.dateWithTimeIntervalSinceNow(ms / 1000.0))

    actual fun unlock() = lock.unlock()
}
