package com.macedonga.visor.core.assistant.agents

import com.macedonga.visor.core.assistant.JSONArray
import com.macedonga.visor.core.assistant.JSONObject
import com.macedonga.visor.core.assistant.WebSocket
import com.macedonga.visor.core.assistant.WebSocketListener
import com.macedonga.visor.core.assistant.agents.AgentError.Why
import com.macedonga.visor.core.assistant.objects
import com.macedonga.visor.core.assistant.openWebSocket
import com.macedonga.visor.core.assistant.synchronized
import com.macedonga.visor.core.protocol.Ed25519
import com.macedonga.visor.core.protocol.sha256
import kotlin.concurrent.Volatile
import kotlin.io.encoding.Base64
import kotlin.uuid.Uuid
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

// OpenClaw's gateway: JSON frames over one WebSocket, by its published protocol 4. A client proves itself with an
// Ed25519 key over the gateway's nonce, and the owner's setup code pairs that key once.

/** An OpenClaw setup code: where the gateway is, and the token that pairs one device. */
internal class SetupCode(val urls: List<String>, val token: String, val expiresAt: Long) {
    companion object {
        /** Reads what `openclaw qr` shows, as text or from its QR code; null when [text] is something else. */
        fun read(text: String): SetupCode? = runCatching {
            val bare = CODE.findAll(text.filterNot { it.isWhitespace() }.substringAfter("://")).last().value
            val json = JSONObject(unpad(bare).decodeToString())
            val urls = (json.optJSONArray("urls")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty() + json.optString("url"))
                .filter { it.startsWith("ws://") || it.startsWith("wss://") }.distinct()
            SetupCode(urls, json.getString("bootstrapToken"), json.optLong("expiresAtMs")).takeIf { urls.isNotEmpty() && it.token.isNotEmpty() }
        }.getOrNull()

        private val CODE = Regex("[A-Za-z0-9_+/=-]{40,}")
    }
}

private val URL_BASE64 = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT_OPTIONAL)

private fun unpad(text: String): ByteArray = URL_BASE64.decode(text.trimEnd('=').replace('+', '-').replace('/', '_'))

private fun ByteArray.url64(): String = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT).encode(this)

/** The gateway refused a call, with its own code. */
internal class ClawRefused(val code: String, val detail: String, message: String, val requestId: String, val retryMs: Long) : IllegalStateException(message)

/** How this phone introduces itself to a gateway. */
internal class ClawIdentity(val seed: ByteArray, private val version: String, private val os: String) {
    private val publicKey = Ed25519.publicKey(seed)
    private val id = sha256(publicKey).toHexString()

    fun connect(challenge: JSONObject, token: String, bootstrap: Boolean): JSONObject {
        val nonce = challenge.getString("nonce")
        val at = challenge.getLong("ts")
        val signed = listOf("v3", id, CLIENT, MODE, ROLE, SCOPES.joinToString(","), at.toString(), token, nonce, os, FAMILY).joinToString("|")
        return JSONObject()
            .put("minProtocol", 4).put("maxProtocol", 4)
            .put(
                "client",
                JSONObject().put("id", CLIENT).put("displayName", "Visor").put("version", version).put("platform", os).put("deviceFamily", FAMILY).put("mode", MODE),
            )
            .put("role", ROLE).put("scopes", JSONArray(SCOPES))
            // Without it the gateway takes the run for one nobody watches, and denies what needs approval.
            .put("caps", JSONArray(listOf("approvals")))
            .put("auth", JSONObject().put(if (bootstrap) "bootstrapToken" else "token", token))
            .put("locale", "en-US").put("userAgent", "Visor/$version")
            .put(
                "device",
                JSONObject().put("id", id).put("publicKey", publicKey.url64()).put("signature", Ed25519.sign(seed, signed.encodeToByteArray()).url64())
                    .put("signedAt", at).put("nonce", nonce),
            )
    }

    private companion object {
        const val CLIENT = "gateway-client"
        const val MODE = "ui"
        const val ROLE = "operator"
        const val FAMILY = "phone"

        // Never operator.admin: Visor changes nothing about the gateway.
        val SCOPES = listOf("operator.approvals", "operator.read", "operator.write")
    }
}

/** One open socket to a gateway. [event] gets what the gateway sends, [gone] its end. */
internal class ClawSocket(
    private val url: String, private val identity: ClawIdentity, private val token: String, private val bootstrap: Boolean,
    private val event: (String, JSONObject) -> Unit = { _, _ -> }, private val gone: () -> Unit = {},
) : WebSocketListener {
    private val hello = CompletableDeferred<JSONObject>()
    private val calls = HashMap<String, CompletableDeferred<Any?>>()
    private var next = 0
    private var socket: WebSocket? = null

    @Volatile
    var alive = false
        private set

    /** Connects and proves who this is; the gateway's greeting. */
    suspend fun open(): JSONObject {
        val opened = try {
            openWebSocket(url, emptyMap(), this)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw AgentError(Why.UNREACHABLE, "", e.message ?: "no connection")
        }
        socket = opened
        try {
            return withTimeoutOrNull(OPEN_MS) { hello.await() } ?: throw AgentError(Why.UNREACHABLE, "", "the gateway did not greet")
        } catch (e: Throwable) {
            close()
            throw e
        }
    }

    suspend fun call(method: String, params: JSONObject, waitMs: Long = CALL_MS): Any? {
        val answer = CompletableDeferred<Any?>()
        val id = synchronized(calls) { "v${next++}".also { calls[it] = answer } }
        try {
            val frame = JSONObject().put("type", "req").put("id", id).put("method", method).put("params", params)
            if (!alive && method != CONNECT || socket?.send(frame.toString()) != true) throw AgentError(Why.UNREACHABLE, "", "the connection is gone")
            return withTimeoutOrNull(waitMs) { Got(answer.await()) }?.let { it.value } ?: if (answer.isCompleted) null else throw AgentError(Why.UNREACHABLE, "", "no reply to $method")
        } finally {
            synchronized(calls) { calls.remove(id) }
        }
    }

    private class Got(val value: Any?)

    fun close() {
        alive = false
        socket?.close(1000, null)
        end("closed")
    }

    private fun end(why: String) {
        val was = alive
        alive = false
        val error = AgentError(Why.UNREACHABLE, "", why)
        hello.completeExceptionally(error)
        synchronized(calls) { calls.values.toList() }.forEach { it.completeExceptionally(error) }
        if (was) gone()
    }

    override fun onOpen(webSocket: WebSocket) {
        socket = webSocket
    }

    override fun onMessage(webSocket: WebSocket, text: String) {
        val frame = runCatching { JSONObject(text) }.getOrNull() ?: return
        when (frame.optString("type")) {
            "event" -> {
                val name = frame.optString("event")
                val payload = frame.optJSONObject("payload") ?: JSONObject()
                if (name == "connect.challenge") {
                    socket = webSocket
                    val params = runCatching { identity.connect(payload, token, bootstrap) }.getOrElse { return end("a greeting Visor does not know") }
                    webSocket.send(JSONObject().put("type", "req").put("id", CONNECT).put("method", CONNECT).put("params", params).toString())
                } else event(name, payload)
            }
            "res" -> {
                val id = frame.optString("id")
                val waiting = synchronized(calls) { calls[id] }
                if (frame.optBoolean("ok")) {
                    if (id == CONNECT) {
                        alive = true
                        hello.complete(frame.optJSONObject("payload") ?: JSONObject())
                    } else waiting?.complete(frame.opt("payload"))
                } else {
                    val error = frame.optJSONObject("error") ?: JSONObject()
                    val details = error.optJSONObject("details") ?: JSONObject()
                    val refused = ClawRefused(
                        error.optString("code"), details.optString("code"), error.optString("message").take(300),
                        details.optString("requestId"), error.optLong("retryAfterMs", details.optLong("retryAfterMs")),
                    )
                    if (id == CONNECT) hello.completeExceptionally(refused) else waiting?.completeExceptionally(refused)
                }
            }
        }
    }

    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
        webSocket.close(1000, null)
        end("the gateway closed: $code $reason")
    }

    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = end("the gateway closed: $code $reason")

    override fun onFailure(webSocket: WebSocket, error: Throwable, status: Int?) = end(error.message ?: "no connection")

    private companion object {
        const val CONNECT = "connect"
        const val OPEN_MS = 20_000L
        const val CALL_MS = 20_000L
    }
}

/** What went wrong while connecting, for [agent]. */
internal fun clawError(error: Exception, agent: String): AgentError = when {
    error is AgentError -> AgentError(error.why, agent, error.message.orEmpty())
    error !is ClawRefused -> AgentError(Why.UNREACHABLE, agent, error.message ?: "no connection")
    error.detail == "AUTH_BOOTSTRAP_TOKEN_INVALID" -> AgentError(Why.EXPIRED, agent, error.message.orEmpty())
    error.detail.startsWith("AUTH") || error.detail.startsWith("DEVICE") || error.detail.startsWith("PAIRING") || error.code == "NOT_PAIRED" ->
        AgentError(Why.REFUSED, agent, error.message.orEmpty())
    error.code == "UNAVAILABLE" -> AgentError(Why.UNREACHABLE, agent, error.message.orEmpty())
    else -> AgentError(Why.FAILED, agent, error.message.orEmpty())
}

/**
 * The wearer's OpenClaw. A question goes into its main conversation, the one its other apps share. The connection opens
 * for a question and closes a while after, unless the wearer has its messages read aloud.
 */
internal class ClawLink(private val agent: Agent, version: String, os: String, private val scope: CoroutineScope, private val events: AgentEvents) : AgentLink {
    private val identity = ClawIdentity(Base64.decode(agent.seed), version, os)
    private val opening = Mutex()

    @Volatile
    private var socket: ClawSocket? = null

    private class Run(val session: String, val held: () -> Unit) {
        val done = CompletableDeferred<String>()
    }

    private val runs = HashMap<String, Run>()
    private var closing: Job? = null
    private var listening: Job? = null

    // What was last written in the conversation came from a person, so what follows is an answer to them.
    @Volatile
    private var prompted = false

    private suspend fun connected(): ClawSocket = opening.withLock {
        socket?.takeIf { it.alive }?.let { return it }
        events.phase(AgentStatus.Phase.CONNECTING)
        try {
            secured(agent.url, agent.name)
            lateinit var fresh: ClawSocket
            fresh = ClawSocket(agent.url, identity, agent.secret, false, ::hear) { if (socket === fresh) events.phase(AgentStatus.Phase.IDLE) }
            fresh.open()
            socket = fresh
            fresh.call("sessions.messages.subscribe", JSONObject().put("key", MAIN))
            events.phase(AgentStatus.Phase.READY)
            events.open(pending(fresh, "exec") + pending(fresh, "plugin"))
            fresh
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw clawError(e, agent.name).also {
                events.phase(if (it.why == Why.REFUSED) AgentStatus.Phase.REFUSED else AgentStatus.Phase.UNREACHABLE)
            }
        }
    }

    private suspend fun pending(from: ClawSocket, kind: String): List<Approval> = try {
        (from.call("$kind.approval.list", JSONObject()) as? JSONArray)?.objects().orEmpty().mapNotNull { approval(kind, it) }
    } catch (_: ClawRefused) {
        emptyList()
    }

    override suspend fun check() {
        connected()
        rest()
    }

    override fun listen(on: Boolean) {
        listening?.cancel()
        listening = if (!on) null else scope.launch {
            var wait = FIRST_RETRY_MS
            while (true) {
                val up = try {
                    connected()
                    true
                } catch (e: AgentError) {
                    // It will not know this phone better in a minute.
                    if (e.why == Why.REFUSED) return@launch
                    false
                }
                if (up) {
                    wait = FIRST_RETRY_MS
                    while (socket?.alive == true) delay(LOOK_MS)
                }
                delay(wait)
                wait = (wait * 2).coerceAtMost(LAST_RETRY_MS)
            }
        }
        if (!on) rest()
    }

    override suspend fun ask(task: AgentTask): String {
        val id = Uuid.random().toString()
        val session = if (task.aside) ASIDE else MAIN
        val run = Run(session, task.held)
        synchronized(runs) { runs[id] = run }
        val params = JSONObject().put("sessionKey", session).put("message", "${task.how}\n\n${task.text}").put("idempotencyKey", id)
        task.image?.let {
            params.put("attachments", JSONArray().put(JSONObject().put("type", "image").put("mimeType", "image/jpeg").put("fileName", "glasses.jpg").put("content", Base64.encode(it))))
        }
        var sent = false
        try {
            while (true) {
                try {
                    val now = connected()
                    // The same id never runs twice: sent again after a lost connection it tells how the run stands.
                    val reply = now.call("chat.send", params, SEND_MS) as? JSONObject
                    sent = true
                    if (reply?.optString("status") == "ok") return finished(now, session, id)
                    while (true) {
                        withTimeoutOrNull(LOOK_MS) { run.done.await() }?.let { return it }
                        if (!now.alive) break
                    }
                } catch (e: ClawRefused) {
                    if (e.retryMs <= 0) throw AgentError(Why.FAILED, agent.name, e.message.orEmpty())
                    delay(e.retryMs.coerceAtMost(LAST_RETRY_MS))
                } catch (e: AgentError) {
                    if (!sent || e.why != Why.UNREACHABLE) throw e
                    delay(FIRST_RETRY_MS)
                }
            }
        } catch (e: CancellationException) {
            withContext(NonCancellable) {
                runCatching { socket?.takeIf { sent && it.alive }?.call("chat.abort", JSONObject().put("sessionKey", session).put("runId", id), ABORT_MS) }
            }
            throw e
        } finally {
            synchronized(runs) { runs.remove(id) }
            rest()
        }
    }

    /** The answer of a run that ended while the connection was down. */
    private suspend fun finished(now: ClawSocket, session: String, id: String): String {
        val history = now.call("chat.history", JSONObject().put("sessionKey", session).put("limit", HISTORY)) as? JSONObject
        val rows = history?.optJSONArray("messages")?.objects().orEmpty()
        val asked = rows.indexOfLast { it.optString("idempotencyKey") == "$id:user" }
        val after = if (asked < 0) emptyList() else rows.drop(asked + 1).takeWhile { it.optString("role") != "user" }
        return after.filter { it.optString("role") == "assistant" }.map(::wordsOf).lastOrNull { it.isNotBlank() }
            ?: throw AgentError(Why.FAILED, agent.name, "the answer is not in the conversation")
    }

    override suspend fun resolve(approval: Approval, allow: Boolean) {
        connected().call("${approval.kind}.approval.resolve", JSONObject().put("id", approval.id).put("decision", if (allow) "allow-once" else "deny"))
        rest()
    }

    private fun hear(name: String, payload: JSONObject) {
        when (name) {
            "chat" -> chat(payload)
            "session.message" -> {
                val message = payload.optJSONObject("message") ?: return
                if (message.optString("role") == "user") prompted = message.optJSONObject("provenance")?.optString("kind") == "external_user"
            }
            "exec.approval.requested" -> approval("exec", payload)?.let(::held)
            "plugin.approval.requested" -> approval("plugin", payload)?.let(::held)
            "exec.approval.resolved", "plugin.approval.resolved" -> events.settled(payload.optString("id"))
        }
    }

    private fun held(approval: Approval) {
        events.asks(approval)
        synchronized(runs) { runs[approval.run] }?.held?.invoke()
    }

    private fun chat(payload: JSONObject) {
        val id = payload.optString("runId")
        val run = synchronized(runs) { runs[id] }
        when (payload.optString("state")) {
            "final" -> {
                val text = payload.optJSONObject("message")?.let(::wordsOf).orEmpty()
                if (run != null) {
                    if (text.isBlank()) run.done.completeExceptionally(AgentError(Why.FAILED, agent.name, "it answered without words")) else run.done.complete(text)
                } else if (!prompted && text.isNotBlank() && QUIET_REPLIES.none { it in text } && payload.optString("sessionKey").endsWith(":$MAIN")) {
                    events.says(id, text)
                }
            }
            "error" -> run?.done?.completeExceptionally(AgentError(Why.FAILED, agent.name, payload.optString("errorMessage").ifEmpty { "it failed" }.take(300)))
            "aborted" -> run?.done?.completeExceptionally(AgentError(Why.FAILED, agent.name, "it was stopped"))
        }
    }

    private fun approval(kind: String, o: JSONObject): Approval? {
        val request = o.optJSONObject("request") ?: return null
        // Approvals of the owner's other conversations are asked there.
        val session = request.optString("sessionKey")
        if (session.isNotEmpty() && !session.endsWith(":$MAIN")) return null
        val what = request.optString("command").ifEmpty { listOf(request.optString("title"), request.optString("description")).filter { it.isNotEmpty() && it != "null" }.joinToString("\n") }
        if (what.isEmpty()) return null
        return Approval(
            o.optString("id"), agent.id, agent.name, what,
            detail = request.optString("cwd").takeIf { it != "null" }.orEmpty(), expiresAt = o.optLong("expiresAtMs"), kind = kind,
            run = request.optString("runId").takeIf { it != "null" }.orEmpty(),
        )
    }

    private fun rest() {
        closing?.cancel()
        closing = scope.launch {
            delay(REST_MS)
            if (listening == null && synchronized(runs) { runs.isEmpty() }) {
                socket?.close()
                socket = null
            }
        }
    }

    override fun close() {
        listening?.cancel()
        closing?.cancel()
        socket?.close()
        socket = null
    }

    private companion object {
        const val MAIN = "main"

        // Visor's own small texts, away from the wearer's conversation.
        const val ASIDE = "visor-notes"
        const val SEND_MS = 60_000L
        const val ABORT_MS = 3_000L
        const val LOOK_MS = 2_000L
        const val FIRST_RETRY_MS = 3_000L
        const val LAST_RETRY_MS = 5 * 60_000L

        // As long as a follow-up question is likely, or an approval is being thought over.
        const val REST_MS = 3 * 60_000L
        const val HISTORY = 20

        // What it writes when there is nothing to say.
        val QUIET_REPLIES = listOf("HEARTBEAT_OK", "NO_REPLY")
    }
}

/** The words of a message, whose content is a text or a list of parts. */
internal fun wordsOf(message: JSONObject): String =
    message.optJSONArray("content")?.objects()?.filter { it.optString("type") == "text" }?.joinToString("\n") { it.optString("text") }?.trim()
        ?: message.optString("content").trim()
