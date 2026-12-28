package com.macedonga.visor.core.assistant.agents

import com.macedonga.visor.core.assistant.JSONArray
import com.macedonga.visor.core.assistant.JSONObject
import com.macedonga.visor.core.assistant.Prefs
import com.macedonga.visor.core.assistant.mcp.toHttpUrlOrNull
import com.macedonga.visor.core.assistant.synchronized
import kotlin.uuid.Uuid
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** An agent Visor can hand a task to. [CHAT] is any server that speaks Chat Completions. */
enum class AgentKind(val title: String) {
    DOT("ChatGPT dot"),
    OPENCLAW("OpenClaw"),
    HERMES("Hermes"),
    MANUS("Manus"),
    CHAT("");

    /** It can write to the wearer without being asked. */
    val pushes: Boolean get() = this == OPENCLAW

    /** Cheap enough to write a sentence for Visor itself, in a chat apart from the wearer's. */
    val writes: Boolean get() = this == OPENCLAW || this == HERMES || this == CHAT
}

/** An agent of the wearer's own. */
data class Agent(
    val id: String = Uuid.random().toString(),
    val kind: AgentKind,
    val name: String,
    val enabled: Boolean = true,
    val url: String = "",
    // The key; for OpenClaw the token it gave this phone.
    val secret: String = "",
    val model: String = "",
    // OpenClaw knows this phone by the Ed25519 key made from this, in Base64.
    val seed: String = "",
    val readAloud: Boolean = false,
    // The dot, and the ChatGPT account it lives in.
    val dot: String = "",
    val account: String = "",
    // The conversation to go on with, where the agent's side needs it named.
    val session: String = "",
) {
    /** What a connection depends on: when it changes, an open one is let go. */
    val connectionKey: String get() = listOf(url, secret, model, seed, dot, account).joinToString("|")

    fun toJson(withSecrets: Boolean = true): JSONObject = JSONObject()
        .put("id", id).put("kind", kind.name).put("name", name).put("enabled", enabled).put("url", url).put("model", model)
        .put("readAloud", readAloud).put("dot", dot).put("account", account)
        .apply { if (withSecrets) put("secret", secret).put("seed", seed).put("session", session) }

    companion object {
        fun from(o: JSONObject) = Agent(
            id = o.getString("id"), kind = AgentKind.valueOf(o.getString("kind")), name = o.optString("name"),
            enabled = o.optBoolean("enabled", true), url = o.optString("url"), secret = o.optString("secret"), model = o.optString("model"),
            seed = o.optString("seed"), readAloud = o.optBoolean("readAloud"), dot = o.optString("dot"), account = o.optString("account"),
            session = o.optString("session"),
        )
    }
}

/** The agents, in this app's private storage with their keys. */
class AgentStore(private val prefs: Prefs) {
    private val _agents = MutableStateFlow(load())
    val agents: StateFlow<List<Agent>> = _agents.asStateFlow()

    fun get(id: String): Agent? = _agents.value.firstOrNull { it.id == id }

    fun add(agent: Agent) = synchronized(this) { save(_agents.value.filter { it.id != agent.id } + agent) }

    /** Changes [id] in place; an agent removed meanwhile stays removed. */
    fun update(id: String, change: (Agent) -> Agent) = synchronized(this) { save(_agents.value.map { if (it.id == id) change(it) else it }) }

    fun remove(id: String) = synchronized(this) { save(_agents.value.filter { it.id != id }) }

    private fun save(list: List<Agent>) {
        prefs.edit().putString(KEY, JSONArray(list.map { it.toJson() }).toString()).apply()
        _agents.value = list
    }

    private fun load(): List<Agent> = runCatching {
        val a = JSONArray(prefs.getString(KEY, "[]") ?: "[]")
        (0 until a.length()).mapNotNull { runCatching { Agent.from(a.getJSONObject(it)) }.getOrNull() }
    }.getOrDefault(emptyList())

    /** The backup's "agents" section. Their keys go in only with [includeKeys]. */
    fun toBackup(includeKeys: Boolean): JSONArray = JSONArray(_agents.value.map { it.toJson(includeKeys) })

    /** Puts the backup's agents back. One without its key cannot connect, so it stays out. */
    fun restoreBackup(a: JSONArray) {
        for (i in 0 until a.length()) {
            val agent = runCatching { Agent.from(a.getJSONObject(i)) }.getOrNull() ?: continue
            val usable = agent.kind == AgentKind.DOT || agent.secret.isNotEmpty() || agent.kind == AgentKind.CHAT
            if (usable && get(agent.id) == null) add(agent)
        }
    }

    private companion object {
        const val KEY = "agents"
    }
}

/** Why an agent did not answer, sorted by what the person can do about it. */
class AgentError(val why: Why, val agent: String, message: String) : IllegalStateException(message) {
    enum class Why {
        /** No connection to it from here. */
        UNREACHABLE,

        /** It does not accept the key, or no longer knows this phone. */
        REFUSED,

        /** The sign-in it needs is over. */
        SIGN_IN,

        /** The setup code ran out or was used. */
        EXPIRED,

        /** The text is no setup code. */
        NOT_A_CODE,

        /** Something answered at the address, but no agent. */
        NOT_AN_AGENT,

        /** The address is open to the internet and has no encryption. */
        NOT_SECURE,

        /** The wearer turned it off or removed it. */
        GONE,

        /** It answered that it failed. */
        FAILED,
    }
}

/** Something an agent may only do with the wearer's leave: [what] is the exact command or action. */
data class Approval(
    val id: String, val agentId: String, val agent: String, val what: String,
    val detail: String = "", val expiresAt: Long = 0, internal val kind: String = "", internal val run: String = "", internal val generation: Long = 0,
)

/** A message an agent sent without being asked. */
data class AgentMessage(val id: String, val agentId: String, val agent: String, val text: String)

/** What an agent is doing, for the settings. */
data class AgentStatus(val phase: Phase = Phase.IDLE, val working: Int = 0) {
    enum class Phase { IDLE, CONNECTING, READY, UNREACHABLE, REFUSED, SIGN_IN }
}

/** One task for an agent. [how] is what Visor adds about the way to answer. */
internal class AgentTask(
    val text: String,
    val how: String,
    val image: ByteArray? = null,
    val past: List<Pair<String, String>> = emptyList(),
    /** Visor's own, kept out of the wearer's conversation. */
    val aside: Boolean = false,
    /** The agent now waits for the wearer. */
    val held: () -> Unit = {},
)

/** A connection to one agent. */
internal interface AgentLink {
    /** Hands over [task] and waits for the whole answer. Cancelling tells the agent to stop. */
    suspend fun ask(task: AgentTask): String

    /** Throws [AgentError] when the agent cannot be asked now. */
    suspend fun check()

    suspend fun resolve(approval: Approval, allow: Boolean) = Unit

    /** Keeps the connection open for what the agent sends by itself. */
    fun listen(on: Boolean) = Unit

    fun close() = Unit
}

/** What a link tells the hub. */
internal interface AgentEvents {
    fun phase(phase: AgentStatus.Phase)
    fun asks(approval: Approval)
    fun settled(approvalId: String)

    /** The approvals open now, after a new connection. */
    fun open(approvals: List<Approval>)
    fun says(id: String, text: String)
    fun note(text: String)
}

/** Whether [url]'s host is on the phone, its own network or its VPN, where an address without encryption will do. */
internal fun isNear(url: String): Boolean {
    val host = url.replaceFirst("ws", "http").toHttpUrlOrNull()?.host?.lowercase()?.trim('[', ']') ?: return false
    if (host == "localhost" || host == "::1" || host.endsWith(".local") || host.endsWith(".lan") || '.' !in host && ':' !in host) return true
    if (host.startsWith("fe80:") || host.startsWith("fd") && ':' in host || host.startsWith("fc") && ':' in host) return true
    val parts = host.split('.').map { it.toIntOrNull() ?: return host.endsWith(".ts.net") }
    if (parts.size != 4) return false
    val (a, b) = parts
    return a == 10 || a == 127 || a == 192 && b == 168 || a == 172 && b in 16..31 || a == 169 && b == 254 || a == 100 && b in 64..127
}

internal fun secured(url: String, agent: String) {
    if (!url.startsWith("https://") && !url.startsWith("wss://") && !isNear(url)) throw AgentError(AgentError.Why.NOT_SECURE, agent, "the address has no encryption")
}
