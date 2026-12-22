package com.macedonga.visor.core.link

import com.macedonga.visor.kit.KitException
import com.macedonga.visor.kit.protocol.EndedNotice
import com.macedonga.visor.kit.protocol.ErrorCode
import com.macedonga.visor.kit.protocol.EventNotice
import com.macedonga.visor.kit.protocol.Failure
import com.macedonga.visor.kit.protocol.Feed
import com.macedonga.visor.kit.protocol.JsonRpc
import com.macedonga.visor.kit.protocol.KitJson
import com.macedonga.visor.kit.protocol.Method
import com.macedonga.visor.kit.protocol.RpcRequest
import com.macedonga.visor.kit.protocol.RpcResponse
import com.macedonga.visor.kit.protocol.SubscribeRequest
import com.macedonga.visor.kit.protocol.Topic
import com.macedonga.visor.kit.protocol.UnsubscribeRequest
import com.macedonga.visor.kit.toException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** The link went away under a call or a stream. */
class LinkLost(cause: Throwable? = null) : IOException("The link to the phone was lost", cause)

/** A file did not match the phone's hash, or changed on the phone half way. What was fetched is thrown away. */
class BlobDamaged(message: String) : IOException(message)

/** Dials the phone's door as this computer. */
class Dialer(private val identity: LinkIdentity, private val app: String, private val name: String, private val os: String) {

    /** A JSON-RPC session with the linked [phone] at [address]. Anything else that answers there fails the handshake. */
    suspend fun rpc(address: InetSocketAddress, phone: Peer): LinkSession = withContext(Dispatchers.IO) {
        val (wire, answer) = open(address, Link.RPC, phone, null)
        LinkSession(wire, answer, address)
    }

    suspend fun blob(address: InetSocketAddress, phone: Peer): BlobChannel = withContext(Dispatchers.IO) {
        BlobChannel(open(address, Link.BLOB, phone, null).first)
    }

    /**
     * Asks whoever answers at [address] to link, with the code on this computer's screen. The phone that read the
     * code comes back as a [Peer]; a phone that did not throws [LinkRefused], and one that cannot prove it read the
     * code throws [NotThePhone].
     */
    suspend fun pair(address: InetSocketAddress, code: LinkCode): Peer = withContext(Dispatchers.IO) {
        val (wire, answer, key) = open(address, Link.RPC, null, code)
        wire.close()
        val now = System.currentTimeMillis()
        Peer(answer.id, answer.name, key.base64(), app = answer.app, added = now, seen = now, addresses = listOf(address.text()))
    }

    private fun open(address: InetSocketAddress, channel: String, phone: Peer?, code: LinkCode?): Triple<Wire, Answer, ByteArray> {
        val plain = Socket()
        try {
            plain.connect(address, Link.CONNECT_MS)
        } catch (e: IOException) {
            runCatching { plain.close() }
            throw e
        }
        val wire = Wire.over(plain, identity.tls { key -> phone == null || phone.holds(key) }, server = false)
        try {
            val theirs = keyHash(wire.socket.session.peerCertificates.first())
            val proof = code?.let { Pairing.computer(it.secret, identity.keyHash, theirs) }
            wire.send(encode(Greeting.serializer(), Greeting(Link.VERSION, Link.OLDEST, app, channel, identity.id, name, os, proof)))
            val answer = wire.line(Link.MAX_GREETING)?.let { LinkJson.decodeFromString(Answer.serializer(), it) }
                ?: throw EOFException("The phone closed the link")
            answer.refusal?.let { throw LinkRefused(it) }
            if (answer.link < Link.OLDEST) throw LinkRefused(Refusal(Refusal.PHONE_TOO_OLD, "Visor on the phone is too old for this computer."))
            if (Link.VERSION < answer.oldest) throw LinkRefused(Refusal(Refusal.DESKTOP_TOO_OLD, "Visor on the computer is too old for this phone."))
            if (code != null) {
                val theirProof = answer.proof ?: throw NotThePhone()
                if (!Pairing.same(theirProof, Pairing.phone(code.secret, identity.keyHash, theirs))) throw NotThePhone()
            }
            return Triple(wire, answer, theirs)
        } catch (e: Exception) {
            wire.close()
            throw e
        }
    }
}

/** `address:port`, as [Peer.addresses] keeps it. */
fun InetSocketAddress.text(): String = "${address?.hostAddress ?: hostString}:$port"

fun String.toSocketAddress(): InetSocketAddress? {
    val at = lastIndexOf(':')
    val port = substring(at + 1).toIntOrNull() ?: return null
    return if (at <= 0) null else runCatching { InetSocketAddress(substring(0, at), port) }.getOrNull()
}

/**
 * One JSON-RPC connection to the phone: the kit's methods and topics, and the link's own. It pings on its own; a
 * phone that says nothing for [Link.DEAD_MS] is gone, and [closed] completes.
 */
class LinkSession internal constructor(private val wire: Wire, val answer: Answer, val address: InetSocketAddress) {
    private val ids = AtomicLong()
    private val calls = ConcurrentHashMap<Long, CompletableDeferred<JsonElement>>()
    private val streams = ConcurrentHashMap<Long, Channel<JsonElement>>()
    private val ended = CompletableDeferred<Unit>()
    private val pings: ScheduledFuture<*>

    private val _changes = MutableSharedFlow<String>(extraBufferCapacity = 16)

    /** What the phone says changed: a [Changed.what]. */
    val changes: SharedFlow<String> = _changes

    private val _poses = MutableSharedFlow<HomePose>(extraBufferCapacity = 32, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** The pair on the phone's Home, frame by frame, once [Link.HOME_FOLLOW] asked for it. */
    val poses: SharedFlow<HomePose> = _poses

    /** Completes when the link is gone, whoever ended it. */
    val closed: Job get() = ended

    /** Why the link went, once it has. Null when the phone closed it. */
    @Volatile
    var why: String? = null
        private set

    init {
        Thread(::read, "visor-link-in").apply { isDaemon = true }.start()
        pings = TIMER.scheduleWithFixedDelay({ runCatching { write(Link.PING, null, ids.incrementAndGet()) } }, Link.PING_MS, Link.PING_MS, TimeUnit.MILLISECONDS)
    }

    /** Whether the phone serves the link method [name]. */
    fun serves(name: String): Boolean = name in answer.methods

    suspend fun call(method: String, params: JsonElement? = null, timeoutMs: Long = CALL_MS): JsonElement {
        val id = ids.incrementAndGet()
        val result = CompletableDeferred<JsonElement>()
        calls[id] = result
        try {
            withContext(Dispatchers.IO) { write(method, params, id) }
            return withTimeoutOrNull(timeoutMs) { result.await() } ?: run {
                // The phone stops working on it, too.
                IO.execute { runCatching { write(JsonRpc.CANCEL, JsonObject(mapOf("id" to JsonPrimitive(id))), ids.incrementAndGet()) } }
                throw KitException(ErrorCode.TIMEOUT, "$method: no answer in ${timeoutMs / 1000} s")
            }
        } finally {
            calls.remove(id)
        }
    }

    suspend fun <P, R> call(method: Method<P, R>, params: P, timeoutMs: Long = CALL_MS): R =
        KitJson.decodeFromJsonElement(method.result, call(method.name, KitJson.encodeToJsonElement(method.params, params), timeoutMs))

    suspend fun <R> call(method: Method<Unit, R>, timeoutMs: Long = CALL_MS): R = call(method, Unit, timeoutMs)

    /** A topic's events, from the moment of collection. It fails with [LinkLost] when the link goes. */
    fun <P, E> events(topic: Topic<P, E>, params: P): Flow<E> =
        stream(topic.name, KitJson.encodeToJsonElement(topic.params, params)).map { KitJson.decodeFromJsonElement(topic.event, it) }

    /**
     * A feed's records, from the moment of collection: each a header and its bytes. It ends as the phone ends it, with
     * the feed's own failure, and fails with [LinkLost] when the link goes.
     */
    fun <P, H> records(feed: Feed<P, H>, params: P): Flow<Pair<H, ByteArray>> =
        stream(feed.name, KitJson.encodeToJsonElement(feed.params, params)).map { record ->
            record as JsonObject
            val bytes = Base64.getDecoder().decode((record.getValue("payload") as JsonPrimitive).content)
            KitJson.decodeFromJsonElement(feed.header, record.getValue("header")) to bytes
        }

    /** The events of the topic or feed [name], as the phone sends them. */
    fun stream(name: String, params: JsonElement?): Flow<JsonElement> = flow {
        val id = ids.incrementAndGet()
        val events = Channel<JsonElement>(Channel.UNLIMITED)
        val subscribed = CompletableDeferred<JsonElement>()
        // Before the request goes: the first event may be right behind the answer.
        streams[id] = events
        calls[id] = subscribed
        try {
            val request = SubscribeRequest(name, params)
            withContext(Dispatchers.IO) { write(JsonRpc.SUBSCRIBE, KitJson.encodeToJsonElement(SubscribeRequest.serializer(), request), id) }
            withTimeoutOrNull(CALL_MS) { subscribed.await() }
                ?: throw KitException(ErrorCode.TIMEOUT, "$name: no answer")
            calls.remove(id)
            for (event in events) emit(event)
        } finally {
            calls.remove(id)
            if (streams.remove(id) != null && !wire.closed) {
                val end = KitJson.encodeToJsonElement(UnsubscribeRequest.serializer(), UnsubscribeRequest(id))
                IO.execute { runCatching { write(JsonRpc.UNSUBSCRIBE, end, ids.incrementAndGet()) } }
            }
        }
    }

    fun <E> events(topic: Topic<Unit, E>): Flow<E> = events(topic, Unit)

    fun close() {
        wire.close()
    }

    private fun write(method: String, params: JsonElement?, id: Long) {
        try {
            wire.send(KitJson.encodeToString(RpcRequest.serializer(), RpcRequest(id = id, method = method, params = params)))
        } catch (e: IOException) {
            wire.close()
            throw LinkLost(e)
        }
    }

    private fun read() {
        var cause: Throwable? = null
        try {
            wire.timeout(Link.DEAD_MS.toInt())
            while (true) dispatch(wire.line(Link.MAX_LINE) ?: break)
        } catch (e: Exception) {
            cause = e
        } finally {
            wire.close()
            pings.cancel(false)
            why = cause?.let { "${it.javaClass.simpleName}: ${it.message}" }
            val lost = LinkLost(cause)
            calls.values.forEach { it.completeExceptionally(lost) }
            streams.values.forEach { it.close(lost) }
            ended.complete(Unit)
        }
    }

    private fun dispatch(line: String) {
        try {
            val message = KitJson.parseToJsonElement(line) as? JsonObject ?: return
            if ("method" !in message) {
                val response = KitJson.decodeFromJsonElement(RpcResponse.serializer(), message)
                val call = response.id?.let(calls::get) ?: return
                val error = response.error
                if (error == null) {
                    call.complete(response.result ?: JsonNull)
                } else {
                    call.completeExceptionally((error.data ?: Failure(ErrorCode.FAILED, error.message)).toException())
                }
                return
            }
            val params = message["params"] ?: return
            when ((message["method"] as? JsonPrimitive)?.content) {
                JsonRpc.EVENT -> KitJson.decodeFromJsonElement(EventNotice.serializer(), params).let { streams[it.subscription]?.trySend(it.event) }
                JsonRpc.ENDED -> KitJson.decodeFromJsonElement(EndedNotice.serializer(), params).let {
                    streams.remove(it.subscription)?.close(it.failure?.toException())
                }
                Link.CHANGED -> _changes.tryEmit(LinkJson.decodeFromJsonElement(Changed.serializer(), params).what)
                Link.HOME_POSE -> _poses.tryEmit(LinkJson.decodeFromJsonElement(HomePose.serializer(), params))
            }
        } catch (e: IllegalArgumentException) {
            // A message this build cannot read, from a newer phone: skipped, the link stays.
        }
    }

    private companion object {
        const val CALL_MS = 10_000L
        val IO = Dispatchers.IO.asExecutor()
        val TIMER = Executors.newSingleThreadScheduledExecutor { Thread(it, "visor-link-ping").apply { isDaemon = true } }
    }
}

/** A fetched file, in place and checked. */
class Fetched(val file: File, val size: Long, val sha256: String)

/** One connection for files, one request at a time. Cancelling a fetch closes it: open another. */
class BlobChannel internal constructor(private val wire: Wire) {
    private val mutex = Mutex()
    private val ids = AtomicLong()

    val closed: Boolean get() = wire.closed

    init {
        wire.timeout(QUIET_MS)
    }

    /** A JPEG thumbnail of [key], or null when the phone has none. */
    suspend fun thumb(key: String, px: Int = 320): ByteArray? = mutex.withLock {
        blocking {
            val header = ask(BlobRequest(ids.incrementAndGet(), BlobRequest.THUMB, key, px = px))
            if (header.refusal != null) return@blocking null
            if (header.size > MAX_THUMB) throw IOException("A thumbnail of ${header.size} bytes")
            val bytes = ByteArray(header.size.toInt())
            wire.read(bytes)
            val hash = ByteArray(HASH)
            wire.read(hash)
            if (!MessageDigest.isEqual(hash, sha256(bytes))) throw BlobDamaged("The thumbnail arrived damaged")
            bytes
        }
    }

    /**
     * Fetches [part] of [key] into [target]. The bytes go to `<target>.part` first, and a fetch that was cut off goes
     * on from what that file holds. The whole file is checked against the phone's SHA-256 before it takes its name.
     */
    suspend fun file(key: String, part: String, target: File, progress: (received: Long, size: Long) -> Unit = { _, _ -> }): Fetched =
        mutex.withLock {
            blocking {
                val partial = File(target.path + PART)
                target.absoluteFile.parentFile?.mkdirs()
                val digest = MessageDigest.getInstance("SHA-256")
                val buffer = ByteArray(CHUNK)
                val have = if (partial.isFile) partial.length() else 0L
                if (have > 0) partial.inputStream().use { input ->
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        digest.update(buffer, 0, n)
                    }
                }
                val header = ask(BlobRequest(ids.incrementAndGet(), BlobRequest.FILE, key, part, from = have))
                header.refusal?.let { refusal ->
                    if (refusal.code == Refusal.CHANGED) {
                        partial.delete()
                        throw BlobDamaged("The file changed on the phone")
                    }
                    throw LinkRefused(refusal)
                }
                if (header.from != have || header.size < have) throw IOException("The phone answered another request")
                var got = have
                FileOutputStream(partial, true).use { out ->
                    while (got < header.size) {
                        val n = minOf(buffer.size.toLong(), header.size - got).toInt()
                        wire.read(buffer, n)
                        out.write(buffer, 0, n)
                        digest.update(buffer, 0, n)
                        got += n
                        progress(got, header.size)
                    }
                    out.fd.sync()
                }
                val theirs = ByteArray(HASH)
                wire.read(theirs)
                val ours = digest.digest()
                if (!MessageDigest.isEqual(theirs, ours)) {
                    partial.delete()
                    throw BlobDamaged("The file arrived damaged")
                }
                try {
                    Files.move(partial.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
                } catch (e: IOException) {
                    Files.move(partial.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
                }
                Fetched(target, header.size, ours.hex())
            }
        }

    fun close() {
        wire.close()
    }

    private fun ask(request: BlobRequest): BlobHeader {
        wire.send(encode(BlobRequest.serializer(), request))
        val header = wire.line(Link.MAX_GREETING)?.let { LinkJson.decodeFromString(BlobHeader.serializer(), it) }
            ?: throw EOFException("The phone closed the link")
        if (header.id != request.id) throw IOException("The phone answered another request")
        return header
    }

    // Blocking reads do not hear a cancel. Closing the socket ends them.
    private suspend fun <T> blocking(block: () -> T): T = suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { wire.close() }
        IO.execute {
            try {
                continuation.resume(block())
            } catch (e: Throwable) {
                // After a refusal or a failed check the stream is still in step; after anything else it is not.
                if (e is IOException && e !is LinkRefused && e !is BlobDamaged) wire.close()
                continuation.resumeWithException(e)
            }
        }
    }

    companion object {
        /** What a fetch in progress is called, after the target's own name. */
        const val PART = ".part"
        private const val CHUNK = 64 * 1024
        private const val HASH = 32
        private const val MAX_THUMB = 8 * 1024 * 1024
        private const val QUIET_MS = 30_000
        private val IO = Dispatchers.IO.asExecutor()
    }
}
