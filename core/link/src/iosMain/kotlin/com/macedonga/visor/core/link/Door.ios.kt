@file:OptIn(ExperimentalForeignApi::class)

package com.macedonga.visor.core.link

import kotlin.concurrent.Volatile
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import platform.CoreFoundation.CFRelease
import platform.Foundation.CFBridgingRelease
import platform.Foundation.NSError
import platform.Network.nw_advertise_descriptor_create_bonjour_service
import platform.Network.nw_advertise_descriptor_set_txt_record_object
import platform.Network.nw_connection_cancel
import platform.Network.nw_connection_copy_protocol_metadata
import platform.Network.nw_connection_receive
import platform.Network.nw_connection_send
import platform.Network.nw_connection_set_queue
import platform.Network.nw_connection_set_state_changed_handler
import platform.Network.nw_connection_start
import platform.Network.nw_connection_state_cancelled
import platform.Network.nw_connection_state_failed
import platform.Network.nw_connection_state_ready
import platform.Network.nw_connection_t
import platform.Network.nw_content_context_create
import platform.Network.nw_error_copy_cf_error
import platform.Network.nw_error_domain_dns
import platform.Network.nw_error_domain_posix
import platform.Network.nw_error_get_error_code
import platform.Network.nw_error_get_error_domain
import platform.Network.nw_error_t
import platform.Network.nw_listener_cancel
import platform.Network.nw_listener_create_with_port
import platform.Network.nw_listener_get_port
import platform.Network.nw_listener_set_advertise_descriptor
import platform.Network.nw_listener_set_new_connection_handler
import platform.Network.nw_listener_set_queue
import platform.Network.nw_listener_set_state_changed_handler
import platform.Network.nw_listener_start
import platform.Network.nw_listener_state_cancelled
import platform.Network.nw_listener_state_failed
import platform.Network.nw_listener_state_ready
import platform.Network.nw_listener_state_waiting
import platform.Network.nw_parameters_create_secure_tcp
import platform.Network.nw_parameters_set_reuse_local_address
import platform.Network.nw_protocol_copy_tls_definition
import platform.Network.nw_protocol_options_t
import platform.Network.nw_tcp_options_set_enable_keepalive
import platform.Network.nw_tcp_options_set_no_delay
import platform.Network.nw_tls_copy_sec_protocol_metadata
import platform.Network.nw_tls_copy_sec_protocol_options
import platform.Network.nw_txt_record_create_dictionary
import platform.Network.nw_txt_record_set_key
import platform.Security.SecCertificateCopyData
import platform.Security.sec_certificate_copy_ref
import platform.Security.sec_identity_create
import platform.Security.sec_protocol_metadata_access_peer_certificate_chain
import platform.Security.sec_protocol_options_set_local_identity
import platform.Security.sec_protocol_options_set_min_tls_protocol_version
import platform.Security.sec_protocol_options_set_peer_authentication_required
import platform.Security.sec_protocol_options_set_verify_block
import platform.Security.tls_protocol_version_TLSv13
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
import platform.posix.EADDRINUSE
import platform.posix.memcpy

/**
 * The door on an iPhone: a Network.framework listener with TLS 1.3, the phone's identity from the Keychain and the
 * computer's certificate asked for. Any certificate passes the handshake, as on Android: the door then lets in only the
 * key a computer was linked with, or the one whose code the phone read. The listener also says on Bonjour where it is,
 * under the name and TXT an Android phone gives its NSD service.
 */
internal actual fun listen(port: Int, host: Host?, identity: LinkIdentity, hands: DoorHands): DoorListener {
    val queue = dispatch_queue_create("visor.door", null)
    val tls: (nw_protocol_options_t) -> Unit = { options ->
        val security = nw_tls_copy_sec_protocol_options(options)
        sec_protocol_options_set_local_identity(security, sec_identity_create(identity.tls))
        sec_protocol_options_set_min_tls_protocol_version(security, tls_protocol_version_TLSv13)
        sec_protocol_options_set_peer_authentication_required(security, true)
        sec_protocol_options_set_verify_block(security, { _, _, complete -> complete?.invoke(true) }, queue)
    }
    val tcp: (nw_protocol_options_t) -> Unit = { options ->
        nw_tcp_options_set_no_delay(options, true)
        nw_tcp_options_set_enable_keepalive(options, true)
    }
    val parameters = nw_parameters_create_secure_tcp(tls, tcp)
    nw_parameters_set_reuse_local_address(parameters, true)
    val listener = nw_listener_create_with_port(port.toString(), parameters) ?: error("no listener on port $port")

    val name = "Visor ${identity.id}"
    val advertise = nw_advertise_descriptor_create_bonjour_service(name, Link.SERVICE, null)
    val txt = nw_txt_record_create_dictionary()
    val id = identity.id.encodeToByteArray()
    id.asUByteArray().usePinned { nw_txt_record_set_key(txt, "id", it.addressOf(0), id.size.convert()) }
    nw_advertise_descriptor_set_txt_record_object(advertise, txt)
    nw_listener_set_advertise_descriptor(listener, advertise)

    val settled = dispatch_semaphore_create(0)
    var up = false
    var why: String? = null
    var refusal: nw_error_t = null
    var started = false
    nw_listener_set_state_changed_handler(listener) { state, error ->
        when (state) {
            nw_listener_state_ready -> if (!started) {
                started = true
                up = true
                dispatch_semaphore_signal(settled)
            }
            // Waiting, as for the local network: the listener is up once iOS lets it be.
            nw_listener_state_waiting -> if (error != null) {
                refusal = error
                why = words(error)
            }
            nw_listener_state_failed, nw_listener_state_cancelled -> {
                val reason = error?.let(::words) ?: "the listener stopped"
                if (!started) {
                    if (error != null) refusal = error
                    started = true
                    why = reason
                    dispatch_semaphore_signal(settled)
                } else if (state == nw_listener_state_failed) {
                    hands.shut(reason)
                }
            }
            else -> {}
        }
    }
    nw_listener_set_new_connection_handler(listener) { connection ->
        if (connection == null) return@nw_listener_set_new_connection_handler
        if (!hands.room()) {
            nw_connection_cancel(connection)
            return@nw_listener_set_new_connection_handler
        }
        hands.opened(NwLine(connection))
    }
    nw_listener_set_queue(listener, queue)
    nw_listener_start(listener)
    val answered = dispatch_semaphore_wait(settled, dispatch_time(DISPATCH_TIME_NOW, START_MS * 1_000_000)) == 0L
    if (!answered || !up) {
        nw_listener_cancel(listener)
        val code = refusal?.let { nw_error_get_error_code(it) }
        throw DoorShut(
            why ?: "the listener did not start",
            portTaken = refusal?.let { nw_error_get_error_domain(it) } == nw_error_domain_posix && code == EADDRINUSE,
            networkDenied = refusal?.let { nw_error_get_error_domain(it) } == nw_error_domain_dns && code == POLICY_DENIED,
        )
    }
    val bound = nw_listener_get_port(listener).toInt()
    return object : DoorListener {
        override val port: Int = bound

        override fun close() = nw_listener_cancel(listener)
    }
}

/** One computer's connection, read and written without holding a thread. */
private class NwLine(private val connection: nw_connection_t) : DoorLine {
    private val queue = dispatch_queue_create("visor.door.line", null)
    private val writing = Mutex()
    private val out = ByteArray(BUFFER)
    private var buffered = 0
    private var chunk = ByteArray(0)
    private var at = 0
    private var ended = false

    @Volatile
    private var readMs = Link.GREETING_MS

    @Volatile
    override var closed = false
        private set

    @Volatile
    override var moved: Long = com.macedonga.visor.core.protocol.currentTimeMillis()
        private set

    override lateinit var theirs: ByteArray

    override suspend fun open() {
        try {
            withTimeout(Link.GREETING_MS.toLong()) {
                suspendCancellableCoroutine { going ->
                    nw_connection_set_state_changed_handler(connection) { state, error ->
                        when (state) {
                            nw_connection_state_ready -> if (going.isActive) going.resume(Unit)
                            nw_connection_state_failed, nw_connection_state_cancelled -> {
                                closed = true
                                if (going.isActive) going.resumeWithException(DoorClosed(error?.let(::words) ?: "the connection closed"))
                            }
                            else -> {}
                        }
                    }
                    nw_connection_set_queue(connection, queue)
                    nw_connection_start(connection)
                }
            }
            theirs = sha256(spkiOf(peerCertificate() ?: throw DoorClosed("the computer showed no certificate")))
            moved = com.macedonga.visor.core.protocol.currentTimeMillis()
        } catch (e: Throwable) {
            close()
            throw e
        }
    }

    // The first certificate of the chain the computer showed, its leaf.
    private fun peerCertificate(): ByteArray? {
        val metadata = nw_connection_copy_protocol_metadata(connection, nw_protocol_copy_tls_definition()) ?: return null
        val security = nw_tls_copy_sec_protocol_metadata(metadata) ?: return null
        var leaf: ByteArray? = null
        sec_protocol_metadata_access_peer_certificate_chain(security) { certificate ->
            if (leaf != null) return@sec_protocol_metadata_access_peer_certificate_chain
            val ref = sec_certificate_copy_ref(certificate) ?: return@sec_protocol_metadata_access_peer_certificate_chain
            try {
                leaf = SecCertificateCopyData(ref)?.let { data -> bytesOf(data) }
            } finally {
                CFRelease(ref)
            }
        }
        return leaf
    }

    override suspend fun line(max: Int): String? {
        var bytes = ByteArray(256)
        var size = 0
        while (true) {
            if (at >= chunk.size && !fill()) {
                if (size == 0) return null
                throw DoorClosed("Cut off in a line")
            }
            val end = chunk.indexOf('\n'.code.toByte(), at)
            val stop = if (end < 0) chunk.size else end
            if (size + (stop - at) > max) throw DoorClosed("A line over $max bytes")
            if (size + (stop - at) > bytes.size) bytes = bytes.copyOf(maxOf(bytes.size * 2, size + (stop - at)))
            chunk.copyInto(bytes, size, at, stop)
            size += stop - at
            at = stop
            if (end >= 0) {
                at++
                moved = com.macedonga.visor.core.protocol.currentTimeMillis()
                return bytes.decodeToString(0, size)
            }
        }
    }

    // The next bytes the computer sent, waited for as long as a read may wait. False at their end.
    private suspend fun fill(): Boolean {
        if (ended || closed) return false
        val limit = readMs.toLong()
        val got = if (limit > 0) withTimeout(limit) { receive() } else receive()
        got ?: return false
        chunk = got
        at = 0
        moved = com.macedonga.visor.core.protocol.currentTimeMillis()
        return true
    }

    private suspend fun receive(): ByteArray? = suspendCancellableCoroutine { reading ->
        nw_connection_receive(connection, 1u, BUFFER.convert()) { content, _, complete, error ->
            val bytes = content?.let(::bytesOf)
            if (complete) ended = true
            when {
                bytes != null && bytes.isNotEmpty() -> reading.resume(bytes)
                error != null -> reading.resumeWithException(DoorClosed(words(error)))
                else -> reading.resume(null)
            }
        }
    }

    override suspend fun send(line: String) = writing.withLock {
        put(line.encodeToByteArray())
        put(byteArrayOf('\n'.code.toByte()))
        drain()
    }

    override suspend fun write(bytes: ByteArray, offset: Int, length: Int) = writing.withLock { put(bytes, offset, length) }

    override suspend fun flush() = writing.withLock { drain() }

    private suspend fun put(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size) {
        var from = offset
        val end = offset + length
        while (from < end) {
            val n = minOf(end - from, BUFFER - buffered)
            bytes.copyInto(out, buffered, from, from + n)
            buffered += n
            from += n
            if (buffered == BUFFER) drain()
        }
        moved = com.macedonga.visor.core.protocol.currentTimeMillis()
    }

    // Sends what is buffered and waits until the network has taken it, as a blocking socket does.
    private suspend fun drain() {
        if (buffered == 0) return
        if (closed) throw DoorClosed("the connection closed")
        val content = out.usePinned { dispatch_data_create(it.addressOf(0), buffered.convert(), null, null) }
        buffered = 0
        // Not _nw_content_context_default_message: Kotlin takes that constant for a block and throws, which ends the app.
        val context = nw_content_context_create("visor")
        suspendCancellableCoroutine { sent ->
            nw_connection_send(connection, content, context, true) { error ->
                if (error != null) sent.resumeWithException(DoorClosed(words(error))) else sent.resume(Unit)
            }
        }
        moved = com.macedonga.visor.core.protocol.currentTimeMillis()
    }

    override fun timeout(ms: Int) {
        readMs = ms
    }

    override fun close() {
        if (closed) return
        closed = true
        nw_connection_cancel(connection)
    }

    private companion object {
        const val BUFFER = 64 * 1024
    }
}

/** A connection that broke or closed, with what Network.framework said. */
private class DoorClosed(message: String) : Exception(message)

/** The door did not open: its port is another app's, or iOS keeps Visor off the local network, or something else. */
class DoorShut(message: String, val portTaken: Boolean, val networkDenied: Boolean) : IllegalStateException(message)

private fun ByteArray.indexOf(byte: Byte, from: Int): Int {
    for (i in from until size) if (this[i] == byte) return i
    return -1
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

private fun bytesOf(data: platform.CoreFoundation.CFDataRef): ByteArray {
    try {
        val out = ByteArray(platform.CoreFoundation.CFDataGetLength(data).toInt())
        if (out.isNotEmpty()) out.usePinned { memcpy(it.addressOf(0), platform.CoreFoundation.CFDataGetBytePtr(data), out.size.convert()) }
        return out
    } finally {
        CFRelease(data)
    }
}

private const val START_MS = 3_000L

// DNS-SD's kDNSServiceErr_PolicyDenied: Local Network is off for Visor.
private const val POLICY_DENIED = -65570
