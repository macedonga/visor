package com.macedonga.visor.core.assistant.agents

import com.macedonga.visor.core.assistant.agents.AgentError.Why
import com.macedonga.visor.core.assistant.synchronized
import com.macedonga.visor.core.protocol.currentTimeMillis
import com.macedonga.visor.core.protocol.secureRandomBytes
import kotlin.io.encoding.Base64
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** An agent works on a task for this long at most. */
const val LONGEST_TASK_MS = 60 * 60_000L

/** An agent being connected. */
sealed interface Joining {
    data object Idle : Joining
    data object Trying : Joining

    /** OpenClaw's owner has to approve this phone with [command]. */
    data class Approve(val command: String) : Joining

    /** Which of the account's dots to add. */
    data class Pick(val dots: List<Dot>) : Joining
    data class Done(val id: String) : Joining
    data class Failed(val why: Why) : Joining
}

/** The wearer's agents: how to reach each, what they work on, and what they need leave for. */
class AgentHub(val store: AgentStore, private val version: String, private val os: String, private val dots: DotPage? = null) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val links = HashMap<String, Pair<String, AgentLink>>()

    private val _status = MutableStateFlow<Map<String, AgentStatus>>(emptyMap())
    val status: StateFlow<Map<String, AgentStatus>> = _status.asStateFlow()

    private val _approvals = MutableStateFlow<List<Approval>>(emptyList())

    /** What waits for the wearer's leave, the oldest first. */
    val approvals: StateFlow<List<Approval>> = _approvals.asStateFlow()

    private val _messages = MutableSharedFlow<AgentMessage>(extraBufferCapacity = 16)

    /** What agents wrote without being asked. */
    val messages: SharedFlow<AgentMessage> = _messages.asSharedFlow()

    private val _notes = MutableSharedFlow<String>(extraBufferCapacity = 64)

    /** What happened, for the event log. */
    val notes: SharedFlow<String> = _notes.asSharedFlow()

    private val _joining = MutableStateFlow<Joining>(Joining.Idle)
    val joining: StateFlow<Joining> = _joining.asStateFlow()
    private var join: Job? = null

    /** This phone can show ChatGPT's page, which a dot needs. */
    val takesDots: Boolean get() = dots != null

    init {
        scope.launch {
            store.agents.collect { list ->
                val gone = synchronized(links) {
                    links.filter { (id, link) -> list.none { it.id == id && it.enabled && it.connectionKey == link.first } }.also { links.keys -= it.keys }
                }
                for ((id, link) in gone) {
                    link.second.close()
                    _status.update { it - id }
                    _approvals.update { all -> all.filter { it.agentId != id } }
                }
                for (agent in list) if (agent.enabled && agent.kind.pushes) {
                    val linked = synchronized(links) { agent.id in links }
                    if (agent.readAloud || linked) link(agent)?.listen(agent.readAloud)
                }
            }
        }
        scope.launch {
            while (true) {
                delay(30_000)
                val now = currentTimeMillis()
                _approvals.update { all -> all.filter { it.expiresAt == 0L || it.expiresAt > now } }
            }
        }
    }

    private fun link(agent: Agent): AgentLink? = synchronized(links) {
        links[agent.id]?.takeIf { it.first == agent.connectionKey }?.second ?: make(agent)?.also { links[agent.id] = agent.connectionKey to it }
    }

    private fun make(agent: Agent): AgentLink? {
        val events = object : AgentEvents {
            override fun phase(phase: AgentStatus.Phase) {
                val before = _status.value[agent.id]?.phase
                _status.update { it + (agent.id to (it[agent.id] ?: AgentStatus()).copy(phase = phase)) }
                if (phase != before && phase != AgentStatus.Phase.CONNECTING) note("${agent.kind.name.lowercase()} is ${phase.name.lowercase()}")
            }
            override fun asks(approval: Approval) {
                _approvals.update { all -> all.filter { it.id != approval.id } + approval }
                note("${agent.kind.name.lowercase()} asks for approval")
            }
            override fun settled(approvalId: String) = _approvals.update { all -> all.filter { it.id != approvalId } }
            override fun open(approvals: List<Approval>) = _approvals.update { all -> all.filter { it.agentId != agent.id } + approvals }
            override fun says(id: String, text: String) {
                if (store.get(agent.id)?.readAloud == true) _messages.tryEmit(AgentMessage(id, agent.id, store.get(agent.id)?.name ?: agent.name, text))
            }
            override fun note(text: String) {
                _notes.tryEmit(text)
            }
        }
        return when (agent.kind) {
            AgentKind.OPENCLAW -> ClawLink(agent, version, os, scope, events)
            AgentKind.HERMES -> HermesLink(agent, events)
            AgentKind.CHAT -> ChatLink(agent, events)
            AgentKind.MANUS -> ManusLink(agent, events) { task -> store.update(agent.id) { it.copy(session = task) } }
            AgentKind.DOT -> dots?.let { DotLink(agent, it, events) }
        }
    }

    /** Hands [task] to the agent [id] and waits for its answer. Throws [AgentError]. */
    internal suspend fun ask(id: String, task: AgentTask): String {
        val agent = store.get(id)?.takeIf { it.enabled } ?: throw AgentError(Why.GONE, "", "the agent is off or removed")
        val link = link(agent) ?: throw AgentError(Why.GONE, agent.name, "this phone cannot reach it")
        count(id, 1)
        try {
            return link.ask(task)
        } catch (e: AgentError) {
            _notes.tryEmit("${agent.kind.name.lowercase()} did not answer: ${e.message}")
            throw e
        } finally {
            count(id, -1)
        }
    }

    /** [text] as the wearer typed it, for "Try it". Throws [AgentError]. */
    suspend fun say(id: String, text: String): String = ask(id, AgentTask(text, "[Sent from Visor. Answer in one short sentence.]"))

    /** [typed], an address or a setup code, leads to the phone's own network. */
    fun isLocal(typed: String): Boolean = (SetupCode.read(typed)?.urls ?: listOf(addressOf(typed))).any(::isNear)

    /** [text] is an OpenClaw setup code. */
    fun isCode(text: String): Boolean = SetupCode.read(text) != null

    private fun count(id: String, by: Int) = _status.update { all -> (all[id] ?: AgentStatus()).let { all + (id to it.copy(working = (it.working + by).coerceAtLeast(0))) } }

    /** Looks whether the agent [id] can be asked, for its page. */
    fun check(id: String) {
        val agent = store.get(id)?.takeIf { it.enabled } ?: return
        scope.launch {
            try {
                link(agent)?.check()
            } catch (e: AgentError) {
                val phase = when (e.why) {
                    Why.REFUSED, Why.EXPIRED -> AgentStatus.Phase.REFUSED
                    Why.SIGN_IN -> AgentStatus.Phase.SIGN_IN
                    else -> AgentStatus.Phase.UNREACHABLE
                }
                _status.update { it + (id to (it[id] ?: AgentStatus()).copy(phase = phase)) }
            }
        }
    }

    /** The wearer's answer to [approval]. It leaves the list at once and comes back if the agent did not get it. */
    fun resolve(approval: Approval, allow: Boolean) {
        _approvals.update { all -> all.filter { it.id != approval.id } }
        scope.launch {
            try {
                val agent = store.get(approval.agentId) ?: return@launch
                link(agent)?.resolve(approval, allow)
                _notes.tryEmit("${agent.kind.name.lowercase()} was ${if (allow) "allowed" else "denied"}")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Refused: it was answered elsewhere or ran out.
                if ((e as? AgentError)?.why == Why.UNREACHABLE) _approvals.update { it + approval }
                _notes.tryEmit("an approval did not arrive: ${e.message}")
            }
        }
    }

    // --- connecting ------------------------------------------------------------

    fun cancelJoin() {
        join?.cancel()
        _joining.value = Joining.Idle
    }

    private fun joining(name: String, work: suspend () -> Joining) {
        join?.cancel()
        _joining.value = Joining.Trying
        join = scope.launch {
            _joining.value = try {
                work()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val error = e as? AgentError ?: AgentError(Why.UNREACHABLE, name, e.message.orEmpty())
                _notes.tryEmit("connecting $name failed: ${error.why.name.lowercase()}, ${error.message}")
                Joining.Failed(error.why)
            }
        }
    }

    /** Pairs this phone with the OpenClaw whose setup [code] was pasted or scanned; [replacing] is the agent paired again. */
    fun joinOpenClaw(code: String, replacing: String? = null) = joining("OpenClaw") {
        val setup = SetupCode.read(code) ?: throw AgentError(Why.NOT_A_CODE, "OpenClaw", "no setup code")
        if (setup.expiresAt in 1 until currentTimeMillis()) throw AgentError(Why.EXPIRED, "OpenClaw", "the code ran out")
        val seed = secureRandomBytes(32)
        val identity = ClawIdentity(seed, version, os)
        var last: AgentError? = null
        for (url in setup.urls) {
            try {
                secured(url, "OpenClaw")
                val token = pair(url, identity, setup.token)
                val old = replacing?.let(store::get)
                val agent = (old ?: Agent(kind = AgentKind.OPENCLAW, name = AgentKind.OPENCLAW.title)).copy(url = url, secret = token, seed = Base64.encode(seed))
                store.add(agent)
                return@joining Joining.Done(agent.id)
            } catch (e: AgentError) {
                last = e
                if (e.why != Why.UNREACHABLE && e.why != Why.NOT_SECURE) throw e
            }
        }
        throw last ?: AgentError(Why.UNREACHABLE, "OpenClaw", "no address")
    }

    /** The token the gateway gives this phone, once its owner approved it where that is asked. */
    private suspend fun pair(url: String, identity: ClawIdentity, bootstrap: String): String {
        val until = currentTimeMillis() + APPROVE_MS
        while (true) {
            val socket = ClawSocket(url, identity, bootstrap, true)
            try {
                val auth = socket.open().optJSONObject("auth")
                socket.close()
                return auth?.optString("deviceToken").orEmpty().ifEmpty { throw AgentError(Why.REFUSED, "OpenClaw", "it gave no token") }
            } catch (e: ClawRefused) {
                if (e.detail != "PAIRING_REQUIRED" || currentTimeMillis() > until) throw clawError(e, "OpenClaw")
                _joining.value = Joining.Approve("openclaw devices approve ${e.requestId}".trim())
            }
            delay(APPROVE_LOOK_MS)
        }
    }

    /** Adds the Hermes or the other server at [address], once it answered. */
    fun joinServer(kind: AgentKind, address: String, key: String) = joining(kind.name.lowercase()) {
        val url = addressOf(address)
        var agent = Agent(kind = kind, name = kind.title.ifEmpty { url.substringAfter("://").substringBefore('/').substringBefore(':') }, url = url, secret = key.trim())
        val link = make(agent) ?: throw AgentError(Why.GONE, agent.name, "unknown")
        if (link is ChatLink) agent = agent.copy(model = link.model()) else link.check()
        _status.update { it - agent.id }
        store.add(agent)
        Joining.Done(agent.id)
    }

    fun joinManus(key: String) = joining("Manus") {
        val agent = Agent(kind = AgentKind.MANUS, name = AgentKind.MANUS.title, secret = key.trim())
        make(agent)?.check()
        store.add(agent)
        Joining.Done(agent.id)
    }

    /** The dots of the ChatGPT account signed in on this phone: one is added, of more the wearer picks. */
    fun joinDot() = joining("the dot") {
        val found = DotLink.list(dots ?: throw AgentError(Why.GONE, "", "no page"))
        when (found.size) {
            0 -> Joining.Failed(Why.NOT_AN_AGENT)
            1 -> add(found.single())
            else -> Joining.Pick(found)
        }
    }

    fun pick(dot: Dot) {
        _joining.value = add(dot)
    }

    private fun add(dot: Dot): Joining {
        val agent = store.agents.value.firstOrNull { it.kind == AgentKind.DOT && it.dot == dot.id }?.copy(account = dot.account)
            ?: Agent(kind = AgentKind.DOT, name = dot.name, dot = dot.id, account = dot.account)
        store.add(agent)
        return Joining.Done(agent.id)
    }

    fun remove(id: String) {
        val agent = store.get(id) ?: return
        store.remove(id)
        if (agent.kind == AgentKind.DOT && store.agents.value.none { it.kind == AgentKind.DOT }) dots?.forget()
    }

    private companion object {
        // OpenClaw keeps a request this long.
        const val APPROVE_MS = 5 * 60_000L
        const val APPROVE_LOOK_MS = 3_000L
    }
}
