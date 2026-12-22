package com.macedonga.visor.core.link

import com.macedonga.visor.core.protocol.Monitor
import com.macedonga.visor.core.protocol.SharedCounter
import com.macedonga.visor.core.protocol.currentTimeMillis
import com.macedonga.visor.kit.KitException
import com.macedonga.visor.kit.protocol.ErrorCode
import com.macedonga.visor.kit.protocol.Failure
import com.macedonga.visor.kit.server.Caller
import com.macedonga.visor.kit.server.Dispatcher
import com.macedonga.visor.kit.server.JsonRpcSession
import com.macedonga.visor.kit.toFailure
import kotlin.concurrent.Volatile
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.decrementAndFetch
import kotlin.concurrent.atomics.incrementAndFetch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * The phone's door for linked computers. TLS 1.3 with a certificate on both ends; the door lets a computer in by the
 * key it was linked with, or links it when it proves it shows the code the phone just read. JSON-RPC goes to the
 * kit's [dispatcher] as [caller] says; the link's own methods and the files are answered here.
 */
@OptIn(ExperimentalAtomicApi::class)
class LinkServer(
    private val store: LinkStore,
    private val dispatcher: Dispatcher,
    private val caller: (Peer) -> Caller,
    private val library: Library,
    /** Link methods beyond the door's own, by name. A [KitException] becomes the call's failure. */
    private val answers: Map<String, suspend (JsonElement?) -> JsonElement>,
    private val app: String,
    private val name: () -> String,
    private val log: (String) -> Unit = {},
    /** The app gives the pose of the Home's pair ([pose]) while [following] says a computer wants it. */
    private val poses: Boolean = false,
) {
    /** A code the phone read, and until when it waits for that computer. */
    class Offer(val code: LinkCode, val until: Long)

    private val door = doorDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + door)
    private val monitor = Monitor()
    private val open = Connections()
    private val misses = SharedCounter()

    // The last connection that ended before a greeting. Most are a computer knocking to find its phone, so it is
    // said once, when a wait ends with nobody linked.
    @Volatile
    private var failed: String? = null
    private var watch: Job? = null

    @Volatile
    private var server: DoorListener? = null

    private val _offer = MutableStateFlow<Offer?>(null)
    val offer: StateFlow<Offer?> = _offer

    private val _linked = MutableSharedFlow<Peer>(extraBufferCapacity = 4)

    /** A computer that just linked. */
    val linked: SharedFlow<Peer> = _linked

    private val _connected = MutableStateFlow<Set<String>>(emptySet())

    /** The ids of the computers that are connected now. */
    val connected: StateFlow<Set<String>> = _connected

    private val _moving = MutableStateFlow(0)

    /** How many files are on their way out. The phone keeps its Wi-Fi awake while this is above zero. */
    val moving: StateFlow<Int> = _moving

    private val _following = MutableStateFlow(false)

    /** A connected computer shows the Home's pair and wants its pose, frame by frame. */
    val following: StateFlow<Boolean> = _following

    private val _shut = MutableSharedFlow<String>(extraBufferCapacity = 4)

    /** The platform closed the door by itself, as an iPhone does to an app it suspended: why. It may be opened again. */
    val shut: SharedFlow<String> = _shut

    val running: Boolean get() = server != null
    val port: Int get() = server?.port ?: 0

    /** Opens the door. Throws when the port is taken. */
    fun start(port: Int = Link.PORT, host: Host? = null): Unit = monitor.locked {
        if (server != null) return@locked
        val hands = DoorHands(
            room = { open.size < MAX_CONNECTIONS },
            // A connection's work all ends with it.
            opened = { line -> Connection(line).let { connection -> scope.launch(connection.job) { serve(connection) } } },
            shut = ::lost,
        )
        server = listen(port, host, store.identity, hands)
        watch = scope.launch {
            launch { library.changes.collect { changed(Changed.LIBRARY) } }
            while (true) {
                delay(WATCH_MS)
                val now = currentTimeMillis()
                if (_offer.value?.let { it.until <= now } == true) {
                    log("no computer came for the code" + (failed?.let { ". The last connection ended with $it" } ?: ""))
                }
                _offer.update { offer -> offer?.takeIf { it.until > now } }
                open.all().filter { it.sending && now - it.line.moved > STALL_MS }.forEach { it.close() }
            }
        }
    }

    fun stop(): Unit = monitor.locked {
        val listener = server ?: return@locked
        server = null
        watch?.cancel()
        runCatching { listener.close() }
        open.all().forEach { it.close() }
    }

    private fun lost(why: String) {
        val was = monitor.locked { (server != null).also { if (it) stop() } }
        if (!was) return
        log("the door closed: $why")
        _shut.tryEmit(why)
    }

    /** The phone read [code]: its computer may link until the window closes. */
    fun offer(code: LinkCode) {
        misses.set(0)
        failed = null
        _offer.value = Offer(code, currentTimeMillis() + Link.PAIR_WINDOW_MS)
        log("waiting for the computer whose code was read")
    }

    fun withdraw() {
        if (_offer.value != null) log("stopped waiting for the computer")
        _offer.value = null
    }

    /** Closes every connection of the computer [id], after it was unlinked. */
    fun drop(id: String) {
        open.all().filter { it.peer == id }.forEach { it.close() }
    }

    /** Tells every connected computer that [what] changed. */
    fun changed(what: String) {
        val line = """{"jsonrpc":"2.0","method":"${Link.CHANGED}","params":${encode(Changed.serializer(), Changed(what))}}"""
        open.all().forEach { it.send?.invoke(line) }
    }

    /** One frame of the Home's pair, for the computers that follow it. A computer that is behind misses the frame. */
    fun pose(pose: HomePose) {
        if (!_following.value) return
        val line = """{"jsonrpc":"2.0","method":"${Link.HOME_POSE}","params":${encode(HomePose.serializer(), pose)}}"""
        open.all().forEach { if (it.following) it.passing?.invoke(line) }
    }

    private suspend fun serve(connection: Connection) {
        val line = connection.line
        try {
            line.open()
        } catch (e: Exception) {
            failed = "${nameOf(e)}: ${e.message}"
            line.close()
            return
        }
        open += connection
        try {
            val theirs = line.theirs
            val greeting = line.line(Link.MAX_GREETING)?.let { LinkJson.decodeFromString(Greeting.serializer(), it) } ?: return
            val peer = admit(greeting, theirs, line) ?: return
            connection.peer = peer.id
            when (greeting.channel) {
                Link.RPC -> rpc(connection, peer)
                Link.BLOB -> blob(connection)
            }
        } catch (e: Exception) {
            // A broken line, a timeout, a closed socket: this connection is over, the computer dials again.
            if (connection.peer == null) failed = "${nameOf(e)}: ${e.message}"
        } finally {
            open -= connection
            connection.close()
            refresh()
        }
    }

    /** Answers the greeting. The peer when the computer may come in; null after a refusal. */
    private suspend fun admit(greeting: Greeting, theirs: ByteArray, line: DoorLine): Peer? {
        val identity = store.identity
        suspend fun answer(proof: String? = null, refusal: Refusal? = null) = line.send(
            encode(
                Answer.serializer(),
                Answer(Link.VERSION, Link.OLDEST, app, identity.id, name(), served(), proof, refusal),
            ),
        )

        suspend fun refuse(code: String, message: String): Peer? {
            log("turned ${clean(greeting.name)} away: $code")
            answer(refusal = Refusal(code, message))
            return null
        }
        if (greeting.link < Link.OLDEST) return refuse(Refusal.DESKTOP_TOO_OLD, "Visor on the computer is too old for this phone.")
        if (Link.VERSION < greeting.oldest) return refuse(Refusal.PHONE_TOO_OLD, "Visor on the phone is too old for this computer.")

        val proof = greeting.proof
        if (proof == null) {
            val known = store.peer(greeting.id)?.takeIf { it.holds(theirs) }
            if (known == null) {
                // A computer removed on the phone hears it here, once.
                if (store.gone.value.any { it.id == greeting.id && it.holds(theirs) }) store.told(greeting.id)
                return refuse(Refusal.NOT_LINKED, "This computer is not linked with the phone.")
            }
            answer()
            store.seen(known.id, name = clean(greeting.name), app = greeting.app.take(32), os = greeting.os.take(16))
            return store.peer(known.id)
        }

        val offer = _offer.value?.takeIf { it.code.computer == greeting.id && it.until > currentTimeMillis() }
            ?: return refuse(Refusal.NOT_EXPECTED, "The phone is not waiting for this computer.")
        val shown = sameBytes(theirs.copyOf(offer.code.keyHash.size), offer.code.keyHash)
        if (!shown || !Pairing.same(proof, Pairing.computer(offer.code.secret, theirs, identity.keyHash))) {
            if (misses.incrementAndGet() >= MAX_MISSES) withdraw()
            return refuse(Refusal.BAD_PROOF, "This is not the computer the phone read.")
        }
        val now = currentTimeMillis()
        val peer = Peer(greeting.id, clean(greeting.name), theirs.base64(), greeting.os.take(16), greeting.app.take(32), now, now)
        store.put(peer)
        _offer.value = null
        answer(proof = Pairing.phone(offer.code.secret, theirs, identity.keyHash))
        log("linked ${peer.name}")
        _linked.tryEmit(peer)
        return peer
    }

    private suspend fun rpc(connection: Connection, peer: Peer) {
        val line = connection.line
        val queue = Channel<String>(QUEUE)
        val waiting = AtomicInt(0)
        val send: (String) -> Boolean = send@{ text ->
            if (line.closed) return@send false
            waiting.incrementAndFetch()
            if (queue.trySend(text).isSuccess) return@send true
            waiting.decrementAndFetch()
            // The computer stopped reading. Let it go: it dials again and starts from a full picture.
            connection.close()
            false
        }
        val writer = scope.launch(connection.job) {
            try {
                for (text in queue) {
                    waiting.decrementAndFetch()
                    line.send(text)
                }
            } catch (e: CancellationException) {
                // The session ended.
            } catch (e: Exception) {
                connection.close()
            }
        }
        val session = JsonRpcSession(dispatcher, caller(peer), send) { connection.close() }
        connection.send = send
        // A frame is worth nothing late: it goes only when the line is keeping up.
        connection.passing = { text -> if (!line.closed && waiting.load() < BEHIND) send(text) }
        refresh()
        log("${peer.name} connected")
        try {
            // The computer pings: a quiet line is a dead one.
            line.timeout((Link.DEAD_MS + Link.PING_MS).toInt())
            while (true) {
                val text = line.line(Link.MAX_LINE) ?: break
                if (text.isBlank()) continue
                if (!own(connection, peer, text, send)) session.receive(text)
            }
        } finally {
            connection.send = null
            connection.passing = null
            connection.following = false
            session.end()
            queue.cancel()
            writer.cancel()
            log("${peer.name} disconnected")
        }
    }

    /** Answers [line] when it calls one of the link's own methods. False when it is the kit's. */
    private fun own(connection: Connection, peer: Peer, line: String, send: (String) -> Boolean): Boolean {
        val request = try {
            LinkJson.parseToJsonElement(line) as? JsonObject
        } catch (e: SerializationException) {
            null
        } ?: return false
        val method = (request["method"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return false
        val answer: suspend (JsonElement?) -> JsonElement = when (method) {
            Link.PING -> { _ -> EMPTY }
            Link.FORGET -> { _ -> forget(peer) }
            Link.HOME_FOLLOW -> if (poses) { params -> follow(connection, params) } else return false
            Link.LIBRARY_LIST -> ::list
            Link.LIBRARY_FETCH -> ::fetch
            else -> answers[method] ?: return false
        }
        val id = (request["id"] as? JsonPrimitive)?.longOrNull ?: return true
        scope.launch(connection.job) {
            val reply = try {
                resultOf(id, answer(request["params"]).toString())
            } catch (e: CancellationException) {
                throw e
            } catch (e: KitException) {
                errorOf(id, e.toFailure())
            } catch (e: SerializationException) {
                errorOf(id, Failure(ErrorCode.INVALID_PARAMS, "$method: ${e.message}"))
            } catch (e: Exception) {
                errorOf(id, Failure(ErrorCode.FAILED, "$method: ${e.message ?: nameOf(e)}"))
            }
            send(reply)
        }
        return true
    }

    private fun follow(connection: Connection, params: JsonElement?): JsonElement {
        connection.following = params?.let { LinkJson.decodeFromJsonElement(HomeFollow.serializer(), it) }?.on == true
        refresh()
        return EMPTY
    }

    private suspend fun list(params: JsonElement?): JsonElement {
        val query = params?.let { LinkJson.decodeFromJsonElement(LibraryQuery.serializer(), it) } ?: LibraryQuery()
        return LinkJson.encodeToJsonElement(LibraryPage.serializer(), page(library.items(), query))
    }

    private suspend fun fetch(params: JsonElement?): JsonElement {
        val asked = params?.let { LinkJson.decodeFromJsonElement(LibraryFetch.serializer(), it) }?.captures.orEmpty()
        return LinkJson.encodeToJsonElement(LibraryFetching.serializer(), LibraryFetching(library.fetch(asked)))
    }

    // The computer unlinked itself. Its answer goes out before its connections close.
    private fun forget(peer: Peer): JsonElement {
        store.remove(peer.id)
        log("${peer.name} unlinked itself")
        scope.launch {
            delay(FORGET_MS)
            drop(peer.id)
        }
        return EMPTY
    }

    private suspend fun blob(connection: Connection) {
        val line = connection.line
        line.timeout(BLOB_IDLE_MS)
        val buffer = ByteArray(CHUNK)
        while (true) {
            val text = line.line(Link.MAX_GREETING) ?: break
            val request = LinkJson.decodeFromString(BlobRequest.serializer(), text)
            when (request.get) {
                BlobRequest.THUMB -> thumb(connection, request)
                BlobRequest.FILE -> file(connection, request, buffer)
                else -> refuse(line, request, Refusal.FAILED, "Unknown request")
            }
        }
    }

    private suspend fun thumb(connection: Connection, request: BlobRequest) {
        val line = connection.line
        val bytes = try {
            library.thumb(request.key, request.px.coerceIn(MIN_THUMB, MAX_THUMB))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        } ?: return refuse(line, request, Refusal.NOT_FOUND, "No picture")
        line.send(encode(BlobHeader.serializer(), BlobHeader(request.id, bytes.size.toLong(), mime = "image/jpeg")))
        line.write(bytes)
        line.write(sha256(bytes))
        line.flush()
    }

    private suspend fun file(connection: Connection, request: BlobRequest, buffer: ByteArray) {
        val line = connection.line
        val file = try {
            library.open(request.key, request.part)
        } catch (e: Exception) {
            null
        } ?: return refuse(line, request, Refusal.NOT_FOUND, "Not on the phone")
        if (request.from < 0 || request.from > file.size) return refuse(line, request, Refusal.CHANGED, "The file changed")
        line.send(
            encode(BlobHeader.serializer(), BlobHeader(request.id, file.size, request.from, file.name, file.mime, file.modified)),
        )
        // The hash is of the whole file, so the bytes the computer already holds are read again here, and only hashed.
        val digest = Digest()
        connection.sending = true
        _moving.update { it + 1 }
        try {
            file.stream().use { input ->
                var at = 0L
                while (at < file.size) {
                    val n = input.read(buffer, 0, minOf(buffer.size.toLong(), file.size - at).toInt())
                    if (n < 0) throw IllegalStateException("Shorter than listed")
                    digest.update(buffer, 0, n)
                    val skip = (request.from - at).coerceIn(0L, n.toLong()).toInt()
                    if (n > skip) line.write(buffer, skip, n - skip)
                    at += n
                }
            }
            line.write(digest.digest())
            line.flush()
        } finally {
            connection.sending = false
            _moving.update { it - 1 }
        }
    }

    private suspend fun refuse(line: DoorLine, request: BlobRequest, code: String, message: String) =
        line.send(encode(BlobHeader.serializer(), BlobHeader(request.id, refusal = Refusal(code, message))))

    private fun served(): Map<String, Int> = Link.METHODS.filterKeys {
        if (it == Link.HOME_FOLLOW) poses else it !in FROM_APP || it in answers
    } + answers.keys.filter { it !in Link.METHODS }.associateWith { 1 }

    private fun refresh() {
        val now = open.all()
        _connected.value = now.filter { it.send != null }.mapNotNull { it.peer }.toSet()
        _following.value = now.any { it.send != null && it.following }
    }

    private class Connection(val line: DoorLine) {
        val job = SupervisorJob()

        @Volatile
        var peer: String? = null

        /** Set while this is a JSON-RPC connection. */
        @Volatile
        var send: ((String) -> Boolean)? = null

        @Volatile
        var sending = false

        /** Sends a line only when few wait before it. Set while this is a JSON-RPC connection. */
        @Volatile
        var passing: ((String) -> Unit)? = null

        /** The computer asked for the pose of the Home's pair. */
        @Volatile
        var following = false

        fun close() {
            job.cancel()
            line.close()
        }
    }

    /** The connections that are open now, shared between their threads. */
    private class Connections {
        private val monitor = Monitor()
        private val set = LinkedHashSet<Connection>()

        val size: Int get() = monitor.locked { set.size }

        operator fun plusAssign(connection: Connection) {
            monitor.locked { set += connection }
        }

        operator fun minusAssign(connection: Connection) {
            monitor.locked { set -= connection }
        }

        fun all(): List<Connection> = monitor.locked { set.toList() }
    }

    private companion object {
        const val MAX_CONNECTIONS = 24
        const val MAX_MISSES = 5
        const val QUEUE = 2048
        const val BEHIND = 8
        const val CHUNK = 64 * 1024
        const val MIN_THUMB = 64
        const val MAX_THUMB = 2048
        const val WATCH_MS = 5_000L
        const val STALL_MS = 30_000L
        const val BLOB_IDLE_MS = 120_000
        const val FORGET_MS = 300L

        // Answered by the app, when it gave an answer for them.
        val FROM_APP = setOf(Link.SETTINGS_TOPICS, Link.HOME, Link.REPORT)
        val EMPTY = JsonObject(emptyMap())

        // A name comes from the other machine: one line, no control characters, not too long.
        fun clean(name: String): String =
            name.filter { !it.isISOControl() }.trim().take(48).ifEmpty { "Computer" }
    }
}
