package com.macedonga.visor.core.link

import kotlinx.coroutines.CoroutineDispatcher

// What the link's common code asks of the phone it runs on: a folder for the store, a file's bytes, a running
// SHA-256, the identity in the platform's own key store, and the door's listener.

/** The folder a [LinkStore] keeps its files in. */
expect class StoreDir

/** [name] in this folder as text, or null when there is none. */
internal expect fun StoreDir.read(name: String): String?

/** Writes [name] whole or not at all, readable only by this app. */
internal expect fun StoreDir.save(name: String, text: String)

/** This end's identity, made the first time. */
internal expect fun StoreDir.identity(): LinkIdentity

/** One end's key and the certificate that carries it. Nobody signs the certificate: each end pins the other's key. */
expect class LinkIdentity {
    val id: String

    /** What the other end pins: [keyHash] of the certificate's public key. */
    val keyHash: ByteArray
}

/** A file's bytes as the door reads them, in order, once. */
expect abstract class ByteInput : AutoCloseable {
    /** Up to [length] bytes into [buffer] at [offset]: how many, or -1 at the end. */
    open fun read(buffer: ByteArray, offset: Int, length: Int): Int

    override fun close()
}

/** SHA-256 over bytes that come a piece at a time. */
internal expect class Digest() {
    fun update(bytes: ByteArray, offset: Int, length: Int)

    fun digest(): ByteArray
}

/** An address the door listens on, where the platform lets it choose one. */
expect class Host

/** One connection the door took: lines of JSON and, on the files channel, the bytes between them. */
internal interface DoorLine {
    /** Brings TLS up, asking the computer for its certificate. Throws when the handshake fails; the line is closed then. */
    suspend fun open()

    /** [keyHash] of the certificate the computer showed, once [open]. */
    val theirs: ByteArray

    /** When the last bytes came or went: a stuck transfer shows as this standing still. */
    val moved: Long

    val closed: Boolean

    /** The next line, without its newline. Null when the other side closed between lines. */
    suspend fun line(max: Int): String?

    /** A line, sent at once. */
    suspend fun send(line: String)

    /** Raw bytes; [flush] sends what is waiting. */
    suspend fun write(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size)

    suspend fun flush()

    /** How long a read may wait before the connection counts as dead. */
    fun timeout(ms: Int)

    fun close()
}

/** What the platform's listener tells the door. */
internal class DoorHands(
    /** False while the door has all the connections it takes: a new one is closed at once. */
    val room: () -> Boolean,
    val opened: (DoorLine) -> Unit,
    /** The platform closed the listener itself. */
    val shut: (String) -> Unit,
)

internal interface DoorListener {
    val port: Int

    fun close()
}

/** Listens on [port] with TLS 1.3 and [identity]'s certificate, asking the computer for its own. Throws when the port is taken. */
internal expect fun listen(port: Int, host: Host?, identity: LinkIdentity, hands: DoorHands): DoorListener

/** Where the door's sessions run: they wait on reads. */
internal expect fun doorDispatcher(): CoroutineDispatcher

/** The name of [e]'s class, for the log. */
internal fun nameOf(e: Throwable): String = e::class.simpleName ?: "Error"
