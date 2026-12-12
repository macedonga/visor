package com.macedonga.visor.connection

import com.macedonga.visor.core.protocol.Wire
import com.macedonga.visor.core.session.DataXConnection
import com.macedonga.visor.core.session.DataXMessage
import com.macedonga.visor.log.EventLog
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * svc41111, internet_proxy_remote, HTTP relay: the Display sends an HttpRequest (type 8) on a channel of its own, then a
 * streamed request's body in pieces (9) and its end (10). The phone answers on that channel with an HttpResponse
 * {1 status, 2 message, 3 headers} (11), the body in pieces (12), then the end, HttpResponse {4 error} (13): 4096 when the
 * response came whole, 4097 when it failed. A request that fails before its response gets only the end. With
 * [InternetSharing] off, new requests get only that end and running ones are stopped.
 */
@Singleton
class PhoneHttpRelay @Inject constructor(
    private val requests: RequestLog,
    private val log: EventLog,
    private val sharing: InternetSharing,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, e -> log.add("Internet: a request failed: $e") })
    // Requests whose body the Display streams after them, by channel.
    private val streaming = ConcurrentHashMap<Int, Streamed>()
    // Requests being answered, by channel, so the switch can stop them.
    private val running = ConcurrentHashMap<Int, Running>()

    init {
        scope.launch { sharing.enabled.drop(1).collect { on -> if (!on) stop() } }
    }

    fun handle(message: DataXMessage, connection: DataXConnection) {
        val channel = message.info.channelId
        if (!sharing.enabled.value) {
            // Everything pending gets its end; a new request gets one of its own below.
            stop()
            if (message.info.messageType == MT_REQUEST) scope.launch { end(AtomicBoolean(), channel, connection, ok = false) }
            return
        }
        when (message.info.messageType) {
            MT_REQUEST -> {
                val request = runCatching { Request.decode(message.payload) }.getOrElse {
                    scope.launch { end(AtomicBoolean(), channel, connection, ok = false) }
                    return
                }
                // Only a streamed request has a body; any other is served at once, as the Meta app does.
                if (request.streamed) {
                    val streamed = Streamed(request, connection, ByteArrayOutputStream())
                    streaming[channel] = streamed
                    // The switch may have moved between the check above and here.
                    if (!sharing.enabled.value) {
                        streaming.remove(channel, streamed)
                        scope.launch { end(streamed.ended, channel, streamed.mux, ok = false) }
                    }
                } else {
                    start(channel, request, null, connection, AtomicBoolean())
                }
            }
            MT_REQUEST_BODY -> streaming[channel]?.body?.write(message.payload)
            // The end may carry the body's last bytes.
            MT_REQUEST_END -> streaming.remove(channel)?.let {
                it.body.write(message.payload)
                start(channel, it.request, it.body.toByteArray(), it.mux, it.ended)
            }
        }
    }

    fun forget(channel: Int) {
        streaming.remove(channel)
    }

    /** Ends every request and streamed body, each with one failure reply, as when the switch goes off or the link changes. */
    fun clear() = stop()

    private fun start(channel: Int, request: Request, body: ByteArray?, mux: DataXConnection, ended: AtomicBoolean) {
        // Lazy, so a serve that ends at once cannot clear a slot the map has not taken yet.
        lateinit var entry: Running
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                serve(channel, request, body, mux, ended, entry)
            } finally {
                // Only this request's own slot, never one a newer request on the channel has taken.
                running.remove(channel, entry)
            }
        }
        entry = Running(job, mux, ended)
        running[channel] = entry
        // The switch may have moved between the caller's check and here: nothing admitted during teardown survives.
        if (!sharing.enabled.value) {
            running.remove(channel, entry)
            scope.launch { end(ended, channel, mux, ok = false) }
            return
        }
        job.start()
    }

    /** Stops every request and streamed body: with sharing off, none may go on. */
    private fun stop() {
        for ((channel, streamed) in streaming) {
            if (streaming.remove(channel, streamed)) scope.launch { end(streamed.ended, channel, streamed.mux, ok = false) }
        }
        for ((channel, request) in running) {
            if (running.remove(channel, request)) {
                request.job.cancel()
                // A blocked read or upload ends when its socket does.
                request.conn?.disconnect()
                scope.launch { end(request.ended, channel, request.mux, ok = false) }
            }
        }
    }

    private suspend fun serve(
        channel: Int,
        request: Request,
        body: ByteArray?,
        mux: DataXConnection,
        ended: AtomicBoolean,
        entry: Running,
    ) {
        val id = requests.start(request.url, RequestSource.TUNNEL, request.method)
        val reply = DataXConnection.mirror(channel)
        var conn: HttpURLConnection? = null
        try {
            val url = URL(request.url)
            require(url.protocol == "http" || url.protocol == "https") { "not an http link" }
            conn = url.openConnection() as HttpURLConnection
            entry.conn = conn
            // Teardown may have run between admission and the connection: a cancelled or no-longer-shared request
            // must not connect or upload. Its one end may already have gone out; end() sends at most one.
            if (!currentCoroutineContext().isActive || !sharing.enabled.value) {
                conn.disconnect()
                requests.finish(id, "not shared", failed = true)
                end(ended, channel, mux, ok = false)
                return
            }
            conn.apply {
                requestMethod = request.method
                instanceFollowRedirects = !request.disableRedirects
                connectTimeout = CONNECT_MS
                readTimeout = READ_MS
                for ((name, value) in request.headers) setRequestProperty(name, value)
                if (body != null) {
                    doOutput = true
                    outputStream.use { it.write(body) }
                }
            }
            val code = conn.responseCode
            mux.send(reply, response(code, conn.responseMessage.orEmpty(), conn), messageType = MT_RESPONSE)
            var sent = 0L
            (if (code >= 400) conn.errorStream else conn.inputStream)?.use { input ->
                val buffer = ByteArray(CHUNK)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    mux.send(reply, buffer.copyOf(n), messageType = MT_BODY)
                    sent += n
                }
            }
            end(ended, channel, mux, ok = true)
            requests.finish(id, "HTTP $code", failed = code >= 400, bytes = sent)
        } catch (e: Exception) {
            requests.finish(id, "failed: ${e.message}", failed = true)
            conn?.disconnect()
            // A cancelled request is ended by stop(); an active one ends itself.
            if (currentCoroutineContext().isActive) end(ended, channel, mux, ok = false)
        } finally {
            entry.conn = null
        }
    }

    /** The end of a request, the response's or a failure's: the first caller sends it, and only that one. */
    private suspend fun end(ended: AtomicBoolean, channel: Int, mux: DataXConnection, ok: Boolean) {
        if (!ended.compareAndSet(false, true)) return
        // The send is part of the claim: a cancellation between them would leave the Display waiting forever.
        withContext(NonCancellable) {
            runCatching {
                mux.send(DataXConnection.mirror(channel), Wire.fieldVarint(4, if (ok) END_OK else END_FAILED), messageType = MT_END)
            }
        }
    }

    private fun response(code: Int, message: String, conn: HttpURLConnection): ByteArray {
        var out = Wire.fieldVarint(1, code.toLong()) + Wire.fieldString(2, message)
        for ((name, values) in conn.headerFields) {
            if (name == null) continue
            for (value in values) out += Wire.fieldBytes(3, Wire.fieldString(1, name) + Wire.fieldString(2, value))
        }
        return out
    }

    private class Request(
        val url: String,
        val method: String,
        val headers: List<Pair<String, String>>,
        val streamed: Boolean,
        val disableRedirects: Boolean,
    ) {
        companion object {
            // The request's uuid (field 1) is not needed: each request has its own channel.
            fun decode(payload: ByteArray): Request {
                val f = Wire.parse(payload)
                return Request(
                    url = f.bytes(2).decodeToString(),
                    method = f.bytes(7).decodeToString().ifEmpty { "GET" },
                    headers = f.repeatedBytes(5).map { h -> Wire.parse(h).let { it.bytes(1).decodeToString() to it.bytes(2).decodeToString() } },
                    streamed = f.varint(6) != 0L,
                    disableRedirects = f.varint(8) != 0L,
                )
            }
        }
    }

    private class Streamed(
        val request: Request,
        val mux: DataXConnection,
        val body: ByteArrayOutputStream,
        val ended: AtomicBoolean = AtomicBoolean(),
    )

    private class Running(val job: Job, val mux: DataXConnection, val ended: AtomicBoolean) {
        @Volatile
        var conn: HttpURLConnection? = null
    }

    companion object {
        private const val MT_REQUEST = 8
        private const val MT_REQUEST_BODY = 9
        private const val MT_REQUEST_END = 10
        private const val MT_RESPONSE = 11
        private const val MT_BODY = 12
        private const val MT_END = 13
        // HttpResponse.error in the end: the response came whole, or the request failed.
        private const val END_OK = 4096L
        private const val END_FAILED = 4097L
        // The chunk size the data fetcher uses by default, which the Display already reads.
        private const val CHUNK = 1024
        private const val CONNECT_MS = 10_000
        private const val READ_MS = 30_000
    }
}
