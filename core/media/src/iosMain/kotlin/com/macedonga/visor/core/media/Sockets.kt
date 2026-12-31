@file:OptIn(ExperimentalForeignApi::class)

package com.macedonga.visor.core.media

import com.macedonga.visor.core.connection.SocketFactory
import kotlin.concurrent.AtomicInt
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointerVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.pointed
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.toKString
import kotlinx.cinterop.value
import platform.darwin.freeifaddrs
import platform.darwin.getifaddrs
import platform.darwin.ifaddrs
import platform.darwin.inet_pton
import platform.posix.AF_INET
import platform.posix.EINPROGRESS
import platform.posix.F_GETFL
import platform.posix.F_SETFL
import platform.posix.IPPROTO_TCP
import platform.posix.O_NONBLOCK
import platform.posix.POLLOUT
import platform.posix.SOCK_DGRAM
import platform.posix.SOCK_STREAM
import platform.posix.SOL_SOCKET
import platform.posix.SO_ERROR
import platform.posix.SO_NOSIGPIPE
import platform.posix.TCP_NODELAY
import platform.posix.close
import platform.posix.connect
import platform.posix.errno
import platform.posix.fcntl
import platform.posix.getsockopt
import platform.posix.memset
import platform.posix.poll
import platform.posix.pollfd
import platform.posix.sendto
import platform.posix.setsockopt
import platform.posix.sockaddr_in
import platform.posix.socket
import platform.posix.socklen_tVar
import platform.posix.strerror

/** No TCP connection came, and why. */
class NoConnection(message: String) : Exception(message)

/** A TCP connection to the glasses that is open already: the session's transport takes it as it is. */
class OpenSocket(descriptor: Int) : SocketFactory() {
    private val held = AtomicInt(descriptor)

    /** The descriptor, once; -1 after. */
    fun take(): Int = held.getAndSet(-1)

    fun close() {
        val descriptor = take()
        if (descriptor >= 0) close(descriptor)
    }
}

/**
 * A TCP socket connected to [host], an IPv4 address, on [port], blocking and with no delay on small writes. Throws
 * [NoConnection] when nothing answers within [timeoutMs]: this phone and that address are not on one network.
 */
fun tcpConnect(host: String, port: Int, timeoutMs: Int): Int = memScoped {
    val descriptor = socket(AF_INET, SOCK_STREAM, 0)
    if (descriptor < 0) throw NoConnection("no socket (${strerror(errno)?.toKString()})")
    fun fail(why: String): Nothing {
        close(descriptor)
        throw NoConnection(why)
    }
    val address = alloc<sockaddr_in>()
    memset(address.ptr, 0, sizeOf<sockaddr_in>().convert())
    address.sin_len = sizeOf<sockaddr_in>().convert()
    address.sin_family = AF_INET.convert()
    // Network byte order.
    address.sin_port = (((port and 0xFF) shl 8) or ((port shr 8) and 0xFF)).toUShort()
    if (inet_pton(AF_INET, host, address.sin_addr.ptr) != 1) fail("$host is not an IPv4 address")

    val flags = fcntl(descriptor, F_GETFL, 0)
    fcntl(descriptor, F_SETFL, flags or O_NONBLOCK)
    if (connect(descriptor, address.ptr.reinterpret(), sizeOf<sockaddr_in>().convert()) != 0) {
        if (errno != EINPROGRESS) fail("nothing answered on $host:$port (${strerror(errno)?.toKString()})")
        val waiting = alloc<pollfd>()
        waiting.fd = descriptor
        waiting.events = POLLOUT.convert()
        if (poll(waiting.ptr, 1u, timeoutMs) <= 0) fail("nothing answered on $host:$port")
        val error = alloc<IntVar>()
        val size = alloc<socklen_tVar>()
        size.value = sizeOf<IntVar>().convert()
        getsockopt(descriptor, SOL_SOCKET, SO_ERROR, error.ptr, size.ptr)
        if (error.value != 0) fail("nothing answered on $host:$port (${strerror(error.value)?.toKString()})")
    }
    fcntl(descriptor, F_SETFL, flags)
    val on = alloc<IntVar>()
    on.value = 1
    setsockopt(descriptor, IPPROTO_TCP, TCP_NODELAY, on.ptr, sizeOf<IntVar>().convert())
    // A write to a link the glasses closed is an error here, not a signal that ends the app.
    setsockopt(descriptor, SOL_SOCKET, SO_NOSIGPIPE, on.ptr, sizeOf<IntVar>().convert())
    descriptor
}

/**
 * One byte to [host] on the discard port, over UDP: a first message to an address on this phone's network, which is
 * when iOS asks the person whether Visor may use the local network. Nothing answers, and nothing needs to.
 */
fun touchLocalNetwork(host: String) {
    memScoped {
        val descriptor = socket(AF_INET, SOCK_DGRAM, 0)
        if (descriptor < 0) return
        try {
            val address = alloc<sockaddr_in>()
            memset(address.ptr, 0, sizeOf<sockaddr_in>().convert())
            address.sin_len = sizeOf<sockaddr_in>().convert()
            address.sin_family = AF_INET.convert()
            // Port 9 in network byte order.
            address.sin_port = (9 shl 8).toUShort()
            if (inet_pton(AF_INET, host, address.sin_addr.ptr) != 1) return
            val one = alloc<ByteVar>()
            sendto(descriptor, one.ptr, 1u, 0, address.ptr.reinterpret(), sizeOf<sockaddr_in>().convert())
        } finally {
            close(descriptor)
        }
    }
}

/** This phone's IPv4 address on Wi-Fi (en0), or null when Wi-Fi has none. */
fun wifiAddress(): String? = addressOn("en0")

/** This phone's IPv4 address for the devices around it: on Wi-Fi, or on the hotspot it shares (bridge100). */
fun lanAddress(): String? = wifiAddress() ?: addressOn("bridge100")

private fun addressOn(name: String): String? = memScoped {
    val list = alloc<CPointerVar<ifaddrs>>()
    if (getifaddrs(list.ptr) != 0) return null
    try {
        var at = list.value
        while (at != null) {
            val entry = at.pointed
            val address = entry.ifa_addr
            if (address != null && address.pointed.sa_family.toInt() == AF_INET && entry.ifa_name?.toKString() == name) {
                // Network byte order: the first number is the low byte.
                val a = address.reinterpret<sockaddr_in>().pointed.sin_addr.s_addr
                return "${a and 0xFFu}.${(a shr 8) and 0xFFu}.${(a shr 16) and 0xFFu}.${a shr 24}"
            }
            at = entry.ifa_next
        }
        null
    } finally {
        freeifaddrs(list.value)
    }
}
