@file:OptIn(ExperimentalForeignApi::class)

package com.macedonga.visor.shared

import com.macedonga.visor.core.transport.WireLog
import com.macedonga.visor.core.media.NoConnection
import com.macedonga.visor.core.media.OpenSocket
import com.macedonga.visor.core.media.tcpConnect
import com.macedonga.visor.core.transport.ConnectFailure
import com.macedonga.visor.core.transport.Sdu
import com.macedonga.visor.core.transport.SduFraming
import com.macedonga.visor.core.transport.Transport
import com.macedonga.visor.core.transport.TransportClosedException
import com.macedonga.visor.core.transport.TransportConnectException
import kotlin.concurrent.AtomicInt
import kotlin.concurrent.Volatile
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import platform.posix.SHUT_RDWR
import platform.posix.recv
import platform.posix.shutdown
import platform.posix.close as closeSocket
import platform.posix.send as sendBytes

/**
 * The glasses' own socket on Wi-Fi, on an iPhone. It carries raw SDUs, framed exactly as over Bluetooth. [opened] is
 * the connection the import already has to them, taken as it is; without one, or on a second try, it connects.
 * [meter] hears of each frame received.
 */
class TcpTransport(private val host: String, private val port: Int, private val opened: OpenSocket? = null, private val meter: WireLog? = null) : Transport {

    @Volatile private var descriptor = -1
    @Volatile private var framing = SduFraming.SETUP

    // What came from the socket and is not a whole frame yet: the bytes from [from] to [to].
    private val buffer = ByteArray(BUFFER)
    private var from = 0
    private var to = 0

    /** Counts closes, so a connect that was in flight when one happened does not undo it. */
    private val closes = AtomicInt(0)

    override suspend fun connect() = withContext(Dispatchers.IO) {
        val before = closes.value
        framing = SduFraming.SETUP
        from = 0
        to = 0
        val taken = opened?.take() ?: -1
        val opening = if (taken >= 0) taken else try {
            tcpConnect(host, port, CONNECT_TIMEOUT_MILLIS)
        } catch (none: NoConnection) {
            throw TransportConnectException(ConnectFailure.NO_ANSWER, none.message ?: "nothing answered on $host:$port", none)
        }
        if (closes.value != before) {
            closeSocket(opening)
            throw TransportClosedException("the link was closed while it was opening")
        }
        descriptor = opening
    }

    override suspend fun send(frame: ByteArray) = withContext(Dispatchers.IO) {
        val socket = open()
        var sent = 0
        frame.usePinned { bytes ->
            while (sent < frame.size) {
                val wrote = sendBytes(socket, bytes.addressOf(sent), (frame.size - sent).convert(), 0)
                if (wrote <= 0) throw TransportClosedException("the link went away while sending")
                sent += wrote.toInt()
            }
        }
    }

    override suspend fun receive(): ByteArray = withContext(Dispatchers.IO) { readFrame(open()) }

    /** Exactly one frame, measured as [Sdu.length] measures it. */
    private fun readFrame(socket: Int): ByteArray {
        while (true) {
            val have = to - from
            if (have >= Sdu.MIN_HEAD) {
                val total = Sdu.length(buffer.copyOfRange(from, from + minOf(have, Sdu.AIRSHIELD_HEADER)), framing)
                if (total != null && have >= total) {
                    val frame = buffer.copyOfRange(from, from + total)
                    from += total
                    meter?.trace(false, frame)
                    return frame
                }
            }
            // The longest frame is half the buffer, so after this there is room to read.
            if (to == buffer.size || from == to) {
                buffer.copyInto(buffer, 0, from, to)
                to -= from
                from = 0
            }
            val read = buffer.usePinned { recv(socket, it.addressOf(to), (buffer.size - to).convert(), 0) }
            if (read <= 0) throw TransportClosedException("the link went away while reading")
            to += read.toInt()
        }
    }

    override fun handshakeDone(framing: SduFraming) {
        this.framing = framing
    }

    override fun close() {
        closes.incrementAndGet()
        val socket = descriptor
        descriptor = -1
        if (socket >= 0) {
            // Ends a read that is waiting on it.
            shutdown(socket, SHUT_RDWR)
            closeSocket(socket)
        }
        opened?.close()
    }

    private fun open(): Int = descriptor.takeIf { it >= 0 } ?: throw TransportClosedException("not connected")

    private companion object {
        const val CONNECT_TIMEOUT_MILLIS = 10_000
        const val BUFFER = 1 shl 17
    }
}
