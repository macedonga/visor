package com.macedonga.visor.core.assistant.muse

import com.macedonga.visor.core.assistant.JSONObject
import com.macedonga.visor.core.assistant.WebSocket
import com.macedonga.visor.core.assistant.WebSocketListener
import com.macedonga.visor.core.assistant.le32
import com.macedonga.visor.core.assistant.le32At
import com.macedonga.visor.core.assistant.openWebSocket
import com.macedonga.visor.core.protocol.Monitor
import com.macedonga.visor.core.transport.IOException
import kotlin.concurrent.Volatile
import kotlin.uuid.Uuid
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

/** What a gadget offers Muse to run on it, by name as link.register lists it, and how. */
internal class MuseCommands(val specs: JSONObject, val run: suspend (name: String, input: JSONObject) -> JSONObject)

/** Muse's edge refused the connection with this HTTP status. */
internal class MuseRefused(val status: Int) : IOException("Muse refused the connection: HTTP $status", null)

/**
 * One connection to a person's Muse, registered there as the gadget [node]. Requests share it, each on its own stream;
 * [onCommand] runs what Muse invokes on this gadget and [onRemoved] hears that the person removed it in the Muse app.
 */
internal class MuseSession(
    private val scope: CoroutineScope, private val node: String, val commands: String,
    private val onCommand: suspend (String, JSONObject) -> JSONObject, private val onRemoved: () -> Unit,
) {
    internal abstract class Stream {
        abstract fun hear(frame: MuseFrame)
        abstract fun fail(error: Throwable)
    }

    private val lock = Monitor()
    private val streams = HashMap<Long, Stream>()
    private val ready = CompletableDeferred<Unit>()
    private val registered = CompletableDeferred<Unit>()
    private var handshake: NoiseHandshake? = NoiseHandshake()
    private var transport: MuseTransport? = null
    private var socket: WebSocket? = null
    private var control = 0L

    @Volatile
    var alive = true
        private set

    /** Connects to the machine [vm] and registers. Throws [MuseRefused] with the status when the edge says no. */
    suspend fun open(host: String, vm: String, token: String) {
        try {
            withTimeout(OPEN_MS) {
                val url = "wss://$host/v1/noise?vm_id=${component(vm)}"
                val opened = openWebSocket(url, mapOf("Authorization" to "Bearer $token"), Listener())
                lock.locked { socket = opened }
                ready.await()
                register()
                registered.await()
            }
        } catch (_: TimeoutCancellationException) {
            throw IOException("Muse did not answer", null).also(::end)
        } catch (e: Throwable) {
            close()
            throw e
        }
    }

    private fun register() {
        val params = JSONObject().put("node_id", node).put("display_name", "Visor")
            // One of the platforms the SDK registers with; Muse knows no phone here.
            .put("platform", "linux").put("version", VERSION).put("device_family", "gadget").put("model_id", "visor-glasses")
            .put("metadata", JSONObject().put("model_name", "Visor, for Meta glasses")).put("is_wakeup_supported", false)
            .put("commands_v2", JSONObject(commands))
        control = start("POST", "/api/gadget/control", emptyMap(), NOTHING, ends = false, gadget = true, Control())
        tell(JSONObject().put("type", "req").put("id", REGISTER).put("method", "link.register").put("params", params))
    }

    private fun tell(message: JSONObject) {
        val json = message.toString().encodeToByteArray()
        lock.locked { put(link().more(control, le32(json.size) + json, ends = false, gadget = true)) }
    }

    private fun link(): MuseTransport = transport?.takeIf { alive } ?: throw IOException("the connection to Muse closed", null)

    // Frames go out in the order they were sealed in, or Muse cannot open them.
    private fun put(frames: List<ByteArray>) {
        for (frame in frames) if (socket?.send(frame) != true) {
            alive = false
            throw IOException("the connection to Muse closed", null)
        }
    }

    private fun start(verb: String, path: String, headers: Map<String, String>, body: ByteArray, ends: Boolean, gadget: Boolean, stream: Stream): Long = lock.locked {
        val whole = body.size <= INLINE
        val (id, frames) = link().request(verb, path, headers, if (whole) body else NOTHING, ends && whole, gadget)
        streams[id] = stream
        put(frames)
        if (!whole) for (at in body.indices step PIECE) {
            val to = minOf(body.size, at + PIECE)
            put(link().more(id, body.copyOfRange(at, to), ends && to == body.size, gadget))
        }
        id
    }

    private fun drop(id: Long) = lock.locked {
        if (streams.remove(id) != null && alive) runCatching { put(link().cancel(id)) }
        Unit
    }

    private fun headers(accept: String) =
        mapOf("Content-Type" to "application/json", "Accept" to accept, "x-request-id" to Uuid.random().toString(), "x-app-id" to "musegadget")

    /** One request with a JSON answer: the HTTP status, and the object when it is one. */
    suspend fun call(verb: String, path: String, body: JSONObject?, gadget: Boolean = false): Pair<Int, JSONObject?> {
        val answer = Answer()
        val id = start(verb, path, headers("application/json"), body?.toString()?.encodeToByteArray() ?: NOTHING, ends = true, gadget, answer)
        try {
            val (status, bytes) = answer.whole.await()
            return status to runCatching { JSONObject(bytes.decodeToString()) }.getOrNull()
        } finally {
            drop(id)
        }
    }

    /** The events of the chat [chat] from now on, until [Events.close]; null when Muse has no such chat yet. */
    suspend fun follow(chat: String): Events? {
        val events = Events()
        events.id = start("POST", "/chat/subscribe", headers("application/x-ndjson"), JSONObject().put("session_id", chat).toString().encodeToByteArray(), ends = true, gadget = false, events)
        try {
            val status = events.status.await()
            if (status in 200..299) return events
            events.close()
            if (status == 404) return null
            throw IOException("Muse did not open the chat: HTTP $status", null)
        } catch (e: Throwable) {
            events.close()
            throw e
        }
    }

    private inner class Answer : Stream() {
        val whole = CompletableDeferred<Pair<Int, ByteArray>>()
        private var status = 0
        private val parts = ArrayList<ByteArray>()
        private var size = 0

        override fun hear(frame: MuseFrame) {
            if (frame.reset != null) return fail(IOException("Muse dropped the request: ${frame.reset}", null))
            if (frame.status != 0) status = frame.status
            size += frame.data.size
            if (size > MAX_ANSWER) return fail(IOException("Muse's answer is too long", null))
            parts += frame.data
            if (frame.ends) whole.complete(status to join(parts, size))
        }

        override fun fail(error: Throwable) {
            whole.completeExceptionally(error)
        }
    }

    /** A chat's events as they come, one JSON object a line. */
    inner class Events internal constructor() : Stream() {
        internal val status = CompletableDeferred<Int>()
        internal var id = 0L
        private val lines = Channel<JSONObject>(Channel.UNLIMITED)
        private var rest = NOTHING
        val all: ReceiveChannel<JSONObject> get() = lines

        override fun hear(frame: MuseFrame) {
            if (frame.reset != null) return fail(IOException("Muse closed the chat: ${frame.reset}", null))
            if (frame.status != 0) status.complete(frame.status)
            rest += frame.data
            var from = 0
            for (i in rest.indices) if (rest[i] == '\n'.code.toByte()) {
                line(rest.copyOfRange(from, i))
                from = i + 1
            }
            rest = rest.copyOfRange(from, rest.size)
            if (rest.size > MAX_ANSWER) return fail(IOException("an event of Muse's is too long", null))
            if (frame.ends) {
                line(rest)
                lines.close()
            }
        }

        private fun line(bytes: ByteArray) {
            val event = runCatching { JSONObject(bytes.decodeToString()) }.getOrNull() ?: return
            if (event.opt("type") == "event") lines.trySend(event)
        }

        override fun fail(error: Throwable) {
            status.completeExceptionally(error)
            lines.close(error)
        }

        fun close() {
            drop(id)
            lines.close()
        }
    }

    /** The stream Muse registers the gadget on and invokes its commands over: JSON messages, each after its length. */
    private inner class Control : Stream() {
        private var rest = NOTHING

        override fun hear(frame: MuseFrame) {
            if (frame.status != 0 && frame.status !in 200..299) return end(MuseRefused(frame.status))
            rest += frame.data
            while (rest.size >= 4) {
                val size = rest.le32At(0)
                if (size !in 0..MAX_ANSWER) return end(IOException("a message of Muse's is too long", null))
                if (rest.size < 4 + size) break
                val message = runCatching { JSONObject(rest.copyOfRange(4, 4 + size).decodeToString()) }.getOrNull()
                rest = rest.copyOfRange(4 + size, rest.size)
                if (message != null) hear(message)
            }
            if (frame.ends) end(IOException("Muse closed the connection", null))
        }

        private fun hear(m: JSONObject) {
            when {
                m.opt("id") == REGISTER && m.words("method") == null ->
                    if (m.opt("ok") == false || m.words("error") != null || m.optJSONObject("error") != null) end(IOException("Muse did not register Visor", null))
                    else registered.complete(Unit)
                m.words("event").let { it == "link.unpaired" || it == "node.unpaired" } -> {
                    onRemoved()
                    end(IOException("Visor was removed in the Muse app", null))
                }
                m.words("method") == "link.invoke" -> invoke(m)
            }
        }

        private fun invoke(m: JSONObject) {
            val id = m.words("id") ?: return
            scope.launch {
                val result = try {
                    onCommand(m.words("command").orEmpty(), m.optJSONObject("params") ?: JSONObject())
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    failed("command failed")
                }
                val answer = result.put("method", "link.result").put("id", id)
                val fits = answer.toString().length < MAX_RESULT
                runCatching { tell(if (fits) answer else failed("the result is too large").put("method", "link.result").put("id", id)) }
            }
        }

        override fun fail(error: Throwable) = Unit
    }

    fun close() = end(IOException("the connection to Muse closed", null))

    private fun end(error: Throwable) {
        val open = lock.locked {
            alive = false
            streams.values.toList().also { streams.clear() }
        }
        ready.completeExceptionally(error)
        registered.completeExceptionally(error)
        open.forEach { it.fail(error) }
        socket?.close(1000, null)
    }

    private inner class Listener : WebSocketListener {
        override fun onOpen(webSocket: WebSocket) {
            lock.locked { socket = webSocket }
            handshake?.let { webSocket.send(it.first()) }
        }

        override fun onMessage(webSocket: WebSocket, text: String) = Unit

        override fun onMessage(webSocket: WebSocket, bytes: ByteArray) {
            try {
                handshake?.let { shake ->
                    handshake = null
                    val (third, send, receive) = shake.finish(bytes)
                    lock.locked { transport = MuseTransport(send, receive) }
                    webSocket.send(third)
                    ready.complete(Unit)
                    return
                }
                val frame = transport?.open(bytes) ?: return
                val stream = lock.locked { if (frame.ends) streams.remove(frame.stream) else streams[frame.stream] }
                stream?.hear(frame)
            } catch (e: Exception) {
                end(IOException(e.message ?: "Muse sent something unreadable", null))
            }
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) = close()
        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = close()
        override fun onFailure(webSocket: WebSocket, error: Throwable, status: Int?) =
            end(if (status != null && status >= 400) MuseRefused(status) else IOException(error.message ?: "no connection to Muse", null))
    }

    companion object {
        // This side of the protocol, not the app.
        private const val VERSION = "1.0.0"
        private const val REGISTER = "visor-register"
        private const val OPEN_MS = 20_000L
        private const val INLINE = 64 * 1024
        private const val PIECE = 16 * 1024
        private const val MAX_ANSWER = 4 * 1024 * 1024
        private const val MAX_RESULT = 250 * 1024

        fun failed(why: String): JSONObject = JSONObject().put("ok", false).put("error", why)

        private fun join(parts: List<ByteArray>, size: Int): ByteArray {
            val out = ByteArray(size)
            var at = 0
            for (p in parts) {
                p.copyInto(out, at)
                at += p.size
            }
            return out
        }

        /** As JavaScript's encodeURIComponent, for ASCII. */
        private fun component(text: String): String = buildString {
            for (b in text.encodeToByteArray()) {
                val c = (b.toInt() and 0xFF).toChar()
                if (c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c in "-_.!~*'()") append(c)
                else append('%').append((b.toInt() and 0xFF).toString(16).uppercase().padStart(2, '0'))
            }
        }
    }
}
