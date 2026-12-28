package com.macedonga.visor.core.assistant.agents

import com.macedonga.visor.core.assistant.HttpAnswer
import com.macedonga.visor.core.assistant.JSONArray
import com.macedonga.visor.core.assistant.JSONObject
import com.macedonga.visor.core.assistant.agents.AgentError.Why
import com.macedonga.visor.core.assistant.http
import com.macedonga.visor.core.assistant.objects
import com.macedonga.visor.core.assistant.urlEncode
import com.macedonga.visor.core.transport.IOException
import kotlin.io.encoding.Base64
import kotlin.uuid.Uuid
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** An agent spoken to in JSON over HTTP. */
internal abstract class HttpAgent(protected val agent: Agent, protected val events: AgentEvents) : AgentLink {
    protected abstract val headers: Map<String, String>

    /** One request to [url], a POST when there is a [body]. */
    protected suspend fun send(url: String, body: JSONObject? = null, readMs: Int = 30_000, more: Map<String, String> = emptyMap()): JSONObject {
        secured(url, agent.name)
        val answer: HttpAnswer = try {
            // An address that sends elsewhere would get the key there.
            http(url, headers + more + if (body != null) mapOf("Content-Type" to "application/json") else emptyMap(), body?.toString()?.encodeToByteArray(), 10_000, readMs, followRedirects = false)
        } catch (e: IOException) {
            events.phase(AgentStatus.Phase.UNREACHABLE)
            throw AgentError(Why.UNREACHABLE, agent.name, e.message ?: "no connection")
        }
        val json = runCatching { JSONObject(answer.text) }.getOrNull()
        if (answer.code == 401 || answer.code == 403) {
            events.phase(AgentStatus.Phase.REFUSED)
            throw AgentError(Why.REFUSED, agent.name, "HTTP ${answer.code}")
        }
        if (json == null || answer.code == 404 && json.optJSONObject("error") == null) throw AgentError(Why.NOT_AN_AGENT, agent.name, "HTTP ${answer.code}")
        if (answer.code !in 200..299) {
            val words = json.optJSONObject("error")?.optString("message") ?: json.optString("error")
            throw AgentError(Why.FAILED, agent.name, "HTTP ${answer.code}: ${words.take(200)}")
        }
        events.phase(AgentStatus.Phase.READY)
        return json
    }

    /** Asks [look] until it has the answer. A connection that comes back within [LOST_MS] costs nothing. */
    protected suspend fun poll(firstMs: Long, lastMs: Long, look: suspend () -> String?): String {
        var wait = firstMs
        var lost = 0L
        while (true) {
            delay(wait)
            try {
                look()?.let { return it }
                lost = 0
            } catch (e: AgentError) {
                if (e.why != Why.UNREACHABLE || lost > LOST_MS) throw e
                lost += wait
            }
            wait = (wait * 5 / 4).coerceAtMost(lastMs)
        }
    }

    protected suspend fun onCancel(stop: suspend () -> Unit) = withContext(NonCancellable) {
        withTimeoutOrNull(3_000) { runCatching { stop() } }
    }

    private companion object {
        const val LOST_MS = 5 * 60_000L
    }
}

/** An address as typed, with its scheme and without a slash at the end. */
internal fun addressOf(typed: String): String {
    val t = typed.trim().trimEnd('/')
    return if ("://" in t || t.isEmpty()) t else if (isNear("http://$t")) "http://$t" else "https://$t"
}

private fun jpegPart(image: ByteArray) =
    JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", "data:image/jpeg;base64," + Base64.encode(image)))

/** A Hermes agent's API server: each task is a run, looked at until it ends, so a lost connection loses nothing. */
internal class HermesLink(agent: Agent, events: AgentEvents) : HttpAgent(agent, events) {
    override val headers = mapOf("Authorization" to "Bearer ${agent.secret}")
    private val api = agent.url.removeSuffix("/v1")

    override suspend fun check() {
        if (send("$api/v1/capabilities").optString("object") != "hermes.api_server.capabilities") throw AgentError(Why.NOT_AN_AGENT, agent.name, "no Hermes")
    }

    override suspend fun ask(task: AgentTask): String {
        val input: Any = if (task.image == null) task.text else JSONArray().put(
            JSONObject().put("role", "user").put("content", JSONArray().put(JSONObject().put("type", "text").put("text", task.text)).put(jpegPart(task.image))),
        )
        val body = JSONObject().put("input", input).put("instructions", task.how).put("session_id", if (task.aside) "visor-notes" else "visor")
        val run = send("$api/v1/runs", body, more = mapOf("Idempotency-Key" to Uuid.random().toString())).optString("run_id")
        if (run.isEmpty()) throw AgentError(Why.NOT_AN_AGENT, agent.name, "no run")
        var open = emptySet<String>()
        try {
            return poll(500, 3_000) {
                val now = send("$api/v1/runs/${urlEncode(run)}")
                val asks = now.optJSONArray("pending_controls")?.objects().orEmpty().filter { it.optString("kind") == "approval" }.map { control ->
                    val shown = control.optJSONObject("payload") ?: control
                    Approval(
                        control.optString("prompt_id"), agent.id, agent.name,
                        what = listOf("command", "description", "prompt", "message").firstNotNullOfOrNull { k -> shown.optString(k).takeIf { it.isNotBlank() } } ?: shown.toString(),
                        run = run, generation = control.optLong("execution_generation", now.optLong("execution_generation")),
                    )
                }
                for (approval in asks) if (approval.id !in open) {
                    events.asks(approval)
                    task.held()
                }
                (open - asks.map { it.id }.toSet()).forEach(events::settled)
                open = asks.map { it.id }.toSet()
                when (val status = now.optString("status")) {
                    "completed" -> now.optString("output").trim().ifEmpty { throw AgentError(Why.FAILED, agent.name, "it answered without words") }
                    "failed", "cancelled", "interrupted", "unknown" ->
                        // A turn that ran out of steps still says what it found.
                        now.optString("output").trim().ifEmpty { throw AgentError(Why.FAILED, agent.name, now.optString("error").ifEmpty { "the run is $status" }.take(200)) }
                    else -> null
                }
            }
        } catch (e: CancellationException) {
            onCancel { send("$api/v1/runs/${urlEncode(run)}/stop", JSONObject()) }
            throw e
        } finally {
            open.forEach(events::settled)
        }
    }

    override suspend fun resolve(approval: Approval, allow: Boolean) {
        send(
            "$api/v1/runs/${urlEncode(approval.run)}/approval",
            JSONObject().put("request_id", approval.id).put("execution_generation", approval.generation).put("choice", if (allow) "once" else "deny"),
        )
    }
}

/** Any agent behind a Chat Completions server. It keeps no conversation, so each task carries what was said. */
internal class ChatLink(agent: Agent, events: AgentEvents) : HttpAgent(agent, events) {
    override val headers = if (agent.secret.isEmpty()) emptyMap() else mapOf("Authorization" to "Bearer ${agent.secret}")
    private val api = agent.url.removeSuffix("/chat/completions").let { if (it.substringAfter("://").contains('/')) it else "$it/v1" }

    /** The first model it offers, for a server that was given none. */
    suspend fun model(): String = send("$api/models").optJSONArray("data")?.objects()?.firstOrNull()?.optString("id").orEmpty()
        .ifEmpty { throw AgentError(Why.NOT_AN_AGENT, agent.name, "it offers no model") }

    override suspend fun check() {
        model()
    }

    override suspend fun ask(task: AgentTask): String {
        val messages = JSONArray().put(JSONObject().put("role", "system").put("content", task.how))
        for ((asked, said) in task.past) {
            messages.put(JSONObject().put("role", "user").put("content", asked)).put(JSONObject().put("role", "assistant").put("content", said))
        }
        val content: Any = if (task.image == null) task.text else JSONArray().put(JSONObject().put("type", "text").put("text", task.text)).put(jpegPart(task.image))
        messages.put(JSONObject().put("role", "user").put("content", content))
        val body = JSONObject().put("model", agent.model.ifEmpty { model() }).put("messages", messages).put("stream", false)
        val answer = send("$api/chat/completions", body, readMs = LONGEST_TASK_MS.toInt())
        return answer.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")?.let(::wordsOf).orEmpty()
            .ifEmpty { throw AgentError(Why.FAILED, agent.name, "it answered without words") }
    }
}

/** Manus: a task in the wearer's account, gone on with for the questions that follow. */
internal class ManusLink(agent: Agent, events: AgentEvents, private val keep: (String) -> Unit) : HttpAgent(agent, events) {
    override val headers = mapOf("x-manus-api-key" to agent.secret)

    private var task = agent.session.substringBefore('|')
    private var usedAt = agent.session.substringAfter('|', "").toLongOrNull() ?: 0L

    override suspend fun check() {
        ok(send("$API/user.me"))
    }

    private fun ok(answer: JSONObject): JSONObject {
        if (answer.optBoolean("ok", true)) return answer
        val code = answer.optJSONObject("error")?.optString("code").orEmpty()
        throw AgentError(if (code == "unauthenticated") Why.REFUSED else Why.FAILED, agent.name, code)
    }

    override suspend fun ask(task: AgentTask): String {
        val content = JSONArray().put(JSONObject().put("type", "text").put("text", "${task.how}\n\n${task.text}"))
        task.image?.let {
            content.put(JSONObject().put("type", "file").put("filename", "glasses.jpg").put("mime_type", "image/jpeg").put("file_data", "data:image/jpeg;base64," + Base64.encode(it)))
        }
        val message = JSONObject().put("content", content)
        val now = com.macedonga.visor.core.protocol.currentTimeMillis()
        val known = this.task.takeIf { it.isNotEmpty() && now - usedAt < SAME_TASK_MS }
        // What the task already held is no answer to this.
        val before = known?.let { id -> latest(id).mapTo(HashSet()) { it.optString("id") } }.orEmpty()
        val id = if (known != null) known.also { ok(send("$API/task.sendMessage", JSONObject().put("task_id", it).put("message", message))) }
        else ok(send("$API/task.create", JSONObject().put("message", message))).getString("task_id")
        this.task = id
        usedAt = now
        keep("$id|$now")
        try {
            return poll(2_000, 10_000) {
                val fresh = latest(id).filter { it.optString("id") !in before }
                val words = fresh.firstOrNull { it.optString("type") == "assistant_message" }?.optJSONObject("assistant_message")?.optString("content")?.trim().orEmpty()
                val state = fresh.firstOrNull { it.optString("type") == "status_update" }?.optJSONObject("status_update")
                when (state?.optString("agent_status")) {
                    "stopped" -> words.ifEmpty { throw AgentError(Why.FAILED, agent.name, "it answered without words") }
                    "error" -> throw AgentError(
                        Why.FAILED, agent.name,
                        fresh.firstOrNull { it.optString("type") == "error_message" }?.optJSONObject("error_message")?.optString("content")?.take(200) ?: "the task failed",
                    )
                    // It asks something, which the next question answers, or wants a leave only its own app gives.
                    "waiting" -> {
                        val detail = state.optJSONObject("status_detail")
                        if (detail?.optString("waiting_for_event_type") in ASKS) words.ifEmpty { detail?.optString("waiting_description").orEmpty() }
                        else listOf(words, detail?.optString("waiting_description").orEmpty()).filter { it.isNotEmpty() }.joinToString("\n") + "\n(manus.im)"
                    }
                    else -> null
                }
            }
        } catch (e: CancellationException) {
            onCancel { send("$API/task.stop", JSONObject().put("task_id", id)) }
            throw e
        }
    }

    /** The task's events, the newest first. */
    private suspend fun latest(id: String): List<JSONObject> =
        ok(send("$API/task.listMessages?task_id=${urlEncode(id)}&order=desc&limit=30")).optJSONArray("messages")?.objects().orEmpty()

    private companion object {
        const val API = "https://api.manus.ai/v2"
        const val SAME_TASK_MS = 60 * 60_000L
        val ASKS = setOf("messageAskUser", "cascadeAskUser")
    }
}
