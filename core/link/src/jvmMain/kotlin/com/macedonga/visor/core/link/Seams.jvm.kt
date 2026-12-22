package com.macedonga.visor.core.link

import java.io.File
import java.io.InputStream
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions
import java.security.MessageDigest
import java.util.concurrent.Executors
import javax.net.ssl.SSLContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher

actual typealias StoreDir = File

internal actual fun StoreDir.read(name: String): String? = File(this, name).takeIf { it.isFile }?.readText()

// A whole file or the old one: the key must not be lost to a write cut short.
internal actual fun StoreDir.save(name: String, text: String) {
    mkdirs()
    val file = File(this, name)
    val fresh = File(this, "$name.new")
    fresh.writeText(text)
    runCatching { Files.setPosixFilePermissions(fresh.toPath(), PosixFilePermissions.fromString("rw-------")) }
    try {
        Files.move(fresh.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    } catch (e: Exception) {
        Files.move(fresh.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }
}

internal actual fun StoreDir.identity(): LinkIdentity =
    read(IDENTITY)
        ?.let { runCatching { LinkJson.decodeFromString(LinkIdentity.Stored.serializer(), it) }.getOrNull() }
        ?.let(LinkIdentity::of)
        ?: LinkIdentity.create().also { save(IDENTITY, LinkJson.encodeToString(LinkIdentity.Stored.serializer(), it.stored())) }

private const val IDENTITY = "identity.json"

actual typealias ByteInput = InputStream

internal actual class Digest actual constructor() {
    private val digest = MessageDigest.getInstance("SHA-256")

    actual fun update(bytes: ByteArray, offset: Int, length: Int) = digest.update(bytes, offset, length)

    actual fun digest(): ByteArray = digest.digest()
}

actual typealias Host = InetAddress

// Each session on a thread of its own: it waits on its socket.
internal actual fun doorDispatcher(): CoroutineDispatcher =
    Executors.newCachedThreadPool { Thread(it, "visor-door").apply { isDaemon = true } }.asCoroutineDispatcher()

internal actual fun listen(port: Int, host: Host?, identity: LinkIdentity, hands: DoorHands): DoorListener {
    val context = identity.tls { true }
    val socket = ServerSocket()
    try {
        socket.reuseAddress = true
        socket.bind(InetSocketAddress(host, port), BACKLOG)
    } catch (e: IOException) {
        socket.close()
        throw e
    }
    Thread({ accept(socket, context, hands) }, "visor-door").apply { isDaemon = true }.start()
    return object : DoorListener {
        override val port: Int get() = socket.localPort

        override fun close() = socket.close()
    }
}

private fun accept(socket: ServerSocket, context: SSLContext, hands: DoorHands) {
    while (!socket.isClosed) {
        val plain = try {
            socket.accept()
        } catch (e: IOException) {
            if (socket.isClosed) return
            Thread.sleep(ACCEPT_PAUSE_MS)
            continue
        }
        if (!hands.room()) {
            runCatching { plain.close() }
            continue
        }
        hands.opened(SocketLine(plain, context))
    }
}

/** A computer's socket: TLS over it once [open], with the bytes read and written by [Wire]. */
private class SocketLine(private val plain: Socket, private val context: SSLContext) : DoorLine {
    private lateinit var wire: Wire
    override lateinit var theirs: ByteArray

    override suspend fun open() {
        wire = Wire.over(plain, context, server = true)
        theirs = keyHash(wire.socket.session.peerCertificates.first())
    }

    override val moved: Long get() = if (::wire.isInitialized) wire.moved else System.currentTimeMillis()
    override val closed: Boolean get() = plain.isClosed

    override suspend fun line(max: Int): String? = wire.line(max)

    override suspend fun send(line: String) = wire.send(line)

    override suspend fun write(bytes: ByteArray, offset: Int, length: Int) = wire.write(bytes, offset, length)

    override suspend fun flush() = wire.flush()

    override fun timeout(ms: Int) = wire.timeout(ms)

    override fun close() {
        if (::wire.isInitialized) wire.close() else runCatching { plain.close() }
    }
}

private const val BACKLOG = 16
private const val ACCEPT_PAUSE_MS = 500L
