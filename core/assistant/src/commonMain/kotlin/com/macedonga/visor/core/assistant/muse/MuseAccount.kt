@file:OptIn(ExperimentalCoroutinesApi::class)

package com.macedonga.visor.core.assistant.muse

import com.macedonga.visor.core.assistant.AssistantConfigStore
import com.macedonga.visor.core.assistant.HttpAnswer
import com.macedonga.visor.core.assistant.JSONArray
import com.macedonga.visor.core.assistant.JSONObject
import com.macedonga.visor.core.assistant.Prefs
import com.macedonga.visor.core.assistant.http
import com.macedonga.visor.core.assistant.monoNanos
import com.macedonga.visor.core.transport.IOException
import kotlin.io.encoding.Base64
import kotlin.uuid.Uuid
import kotlin.concurrent.Volatile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Meta takes the saved login no more, or there is none. */
internal class MetaLoginEnded : IOException("Muse needs a new Meta login", null)

/** The person's Meta login as Muse takes it: whether there is one, and a new Meta AI token of it, null when Meta takes it no more. */
class MetaAiLogin(val present: () -> Boolean, val token: suspend () -> String?)

/**
 * The person's own Muse, on the machine Meta keeps for their account. The Meta login Visor already has names the machine
 * and its key; Visor registers there as a gadget and asks in a side chat.
 */
class MuseAccount(
    private val prefs: Prefs, private val store: AssistantConfigStore, private val login: MetaAiLogin = MetaAiLogin({ false }, { null }),
) {

    /** Where connecting stands. */
    sealed interface Link {
        data object Idle : Link
        data object Connecting : Link
        data class Failed(val why: Why, val words: String = "") : Link
    }

    enum class Why { LOGIN, NO_MUSE, REMOVED, OTHER }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _notes = MutableSharedFlow<String>(extraBufferCapacity = 32)
    /** What the connection did, for the event log. */
    val notes: SharedFlow<String> = _notes.asSharedFlow()

    private fun note(text: String) {
        _notes.tryEmit(text)
    }

    private val _link = MutableStateFlow<Link>(Link.Idle)
    val link: StateFlow<Link> = _link.asStateFlow()

    // Muse keeps a gadget by this name, so it stays the same.
    private val node: String by lazy {
        prefs.getString(NODE, null) ?: "gadget-${Uuid.random().toHexString().take(12)}".also { prefs.edit().putString(NODE, it).commit() }
    }

    // --- the account -------------------------------------------------------

    /** Whether Visor has a Meta login to reach a Muse with. */
    val canConnect: Boolean get() = login.present()

    private var connecting: Job? = null

    /** Finds the account's Muse and takes it as the one that answers. */
    fun connect() {
        if (connecting?.isActive == true) return
        _link.value = Link.Connecting
        connecting = scope.launch {
            _link.value = try {
                machine()
                store.update { it.copy(muse = it.muse.ifEmpty { "Muse" }) }
                // The name comes with the connection, which also shows now whether questions will get through.
                opening.withLock { session ?: open("{}") }
                rest()
                Link.Idle
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                note("connecting failed: ${e.message}")
                val why = when (e) {
                    is MetaLoginEnded -> Why.LOGIN
                    is NoMuse -> Why.NO_MUSE
                    else -> Why.OTHER
                }
                store.update { it.copy(muse = "") }
                Link.Failed(why, e.message ?: e::class.simpleName.orEmpty())
            }
        }
    }

    private val _loginEnded = MutableStateFlow(false)
    /** Muse was needed and there was no Meta login that works. */
    val loginEnded: StateFlow<Boolean> = _loginEnded.asStateFlow()

    /** The person was at the login page; the next use tells whether it worked. */
    fun backFromLogin() {
        _loginEnded.value = false
        if (_link.value is Link.Failed) _link.value = Link.Idle
    }

    private fun removed() {
        close()
        chats.clear()
        endLasting()
        store.update { it.copy(muse = "") }
        _link.value = Link.Failed(Why.REMOVED)
        note("Visor was removed in the Muse app")
    }

    private class Machine(val id: String, val key: String, val main: Boolean)
    private class NoMuse : IOException("this Meta account has no Muse", null)

    private val signingIn = Mutex()

    private var metaAi: String? = null

    /**
     * One token for the run, renewed only when refused: each new one ends the one before it, and a burst of them was
     * followed by Meta ending the login itself.
     */
    private suspend fun withLogin(use: suspend (String) -> HttpAnswer): HttpAnswer = signingIn.withLock {
        metaAi?.let { kept -> use(kept).let { if (it.code != 401) return@withLock it } }
        metaAi = login.token()
        _loginEnded.value = metaAi == null
        use(metaAi ?: throw MetaLoginEnded())
    }

    private suspend fun ask(url: String, body: JSONObject?): HttpAnswer = withLogin { token ->
        val headers = buildMap {
            put("Authorization", "Bearer $token")
            put("X-API-Version", "1.0.0")
            put("User-Agent", "Visor")
            if (body != null) put("Content-Type", "application/json")
        }
        // A redirect would carry the token along.
        http(url, headers, body?.toString()?.encodeToByteArray(), connectMs = 10_000, readMs = 15_000, followRedirects = false)
    }

    private suspend fun machine(): Machine {
        val answer = ask("$HATCH/fetch_vms", null)
        if (answer.code !in 200..299) throw IOException("Muse answered ${answer.code}", null)
        val list = JSONObject(answer.text).optJSONArray("vm_list") ?: throw NoMuse()
        val all = (0 until list.length()).mapNotNull { i ->
            val m = list.optJSONObject(i) ?: return@mapNotNull null
            Machine(m.words("vm_id") ?: return@mapNotNull null, m.words("vm_auth_token") ?: return@mapNotNull null, m.opt("default") == true)
        }
        return all.firstOrNull { it.main } ?: all.firstOrNull() ?: throw NoMuse()
    }

    /** Whether the login still reaches a Muse; throws why not. */
    suspend fun check() {
        withContext(Dispatchers.IO) { machine() }
    }

    // --- questions ---------------------------------------------------------

    private val opening = Mutex()
    private var session: MuseSession? = null
    private var idle: Job? = null
    private var commands: MuseCommands? = null

    // Muse's commands run one at a time, and only while a question is open.
    private val running = Mutex()

    private fun close() {
        session?.close()
        session = null
    }

    /** Lets the machine sleep once nothing was asked for a while. */
    private fun rest() {
        idle?.cancel()
        idle = scope.launch {
            delay(IDLE_MS)
            opening.withLock { close() }
        }
    }

    private suspend fun session(specs: String): MuseSession = opening.withLock {
        idle?.cancel()
        session?.let { if (it.alive && it.commands == specs) return it else close() }
        open(specs)
    }

    /** A new connection, with [opening] held. */
    private suspend fun open(specs: String): MuseSession {
        var machine = machine()
        var woken = false
        repeat(OPEN_TRIES) { attempt ->
            val next = MuseSession(scope, node, specs, ::command, ::removed)
            try {
                next.open(NOISE_HOST, machine.id, machine.key)
                session = next
                note("connected")
                learnName(next)
                return next
            } catch (e: MuseRefused) {
                note("${e.message}")
                when {
                    e.status == 401 && attempt == 0 -> machine = machine()
                    // The edge has no way to a machine that sleeps until something wakes it.
                    e.status in 502..504 -> {
                        if (!woken) wake(machine.id)
                        woken = true
                        delay(WAKE_MS)
                    }
                    else -> throw e
                }
            }
        }
        throw IOException("Muse did not wake up", null)
    }

    private suspend fun wake(machine: String) {
        val answer = ask("$HATCH/vm/wake", JSONObject().put("vm_id", machine).put("retry_count", 0))
        note("waking Muse: HTTP ${answer.code}")
        if (answer.code !in 200..299) throw IOException("Muse did not wake up: HTTP ${answer.code}", null)
    }

    private fun learnName(from: MuseSession) {
        scope.launch {
            val name = runCatching { from.call("GET", "/api/gadget/me", null, gadget = true).second?.optJSONObject("result")?.words("muse_name") }.getOrNull()?.trim()
            if (!name.isNullOrEmpty()) store.update { if (it.muse.isEmpty()) it else it.copy(muse = name) }
        }
    }

    private suspend fun command(name: String, input: JSONObject): JSONObject = running.withLock {
        val now = commands ?: return MuseSession.failed("this runs only while the wearer is asking something")
        now.run(name, input)
    }

    /** Muse's side of a conversation: its chat, and what Visor last told it about how to answer. */
    private class Chat(val id: String, var told: String = "", var open: Boolean = false)

    // By the last answer in each, which is how the next question names its conversation.
    private val chats = LinkedHashMap<String, Chat>()

    // The chat that lasts, where the person wants one; Muse has it from its first answer on.
    @Volatile private var lasting: Chat? = null

    private fun endLasting() {
        lasting = null
        prefs.edit().remove(LASTING_CHAT).apply()
    }

    init {
        // Off and on again starts another.
        scope.launch { store.config.map { it.museOneChat }.distinctUntilChanged().collect { if (!it) endLasting() } }
    }

    private fun lastingChat(): Chat =
        lasting ?: prefs.getString(LASTING_CHAT, null).let { Chat(it ?: Uuid.random().toString(), open = it != null) }.also { lasting = it }
    private val asking = Mutex()

    // The questions waiting for Muse or being answered, and the commands the last one offered.
    private val questions = MutableStateFlow(0)
    private var offeredLast = "{}"

    /**
     * Muse's answer to [question] after [past], the questions and answers before it, newest last. [guide] says how to
     * answer and goes along when it changed. [pastImage], a photo from [past], goes only to a chat that has not seen it.
     * [spoken] asks for the short sentences of a wearable.
     */
    internal suspend fun answer(
        guide: String, past: List<Pair<String, String>>, question: String, image: ByteArray?, pastImage: ByteArray?, audio: ByteArray?,
        spoken: Boolean, offered: MuseCommands?,
    ): String {
        questions.update { it + 1 }
        try {
            return asking.withLock { answerNow(guide, past, question, image, pastImage, audio, spoken, offered) }
        } finally {
            questions.update { it - 1 }
        }
    }

    private suspend fun answerNow(
        guide: String, past: List<Pair<String, String>>, question: String, image: ByteArray?, pastImage: ByteArray?, audio: ByteArray?,
        spoken: Boolean, offered: MuseCommands?,
    ): String {
        val last = past.lastOrNull()?.second?.trim()
        val one = store.config.value.museOneChat
        val chat = if (one) lastingChat() else last?.let(chats::remove) ?: Chat(Uuid.random().toString())
        val before = if (chat.open || past.isEmpty()) "" else past.joinToString("\n", "What was said before:\n", "\n") { (q, a) -> "Wearer: $q\nYou: $a" }
        val about = (if (guide == chat.told) "" else "$guide\n") + before
        val text = (if (about.isEmpty()) "" else "[Visor: ${about.trim()}]\n\n") + question
        commands = offered
        offeredLast = (offered?.specs ?: JSONObject()).toString()
        try {
            val said = converse(chat, text, image ?: pastImage.takeUnless { chat.open }, audio, spoken, offeredLast)
            chat.told = guide
            if (one) {
                if (store.config.value.museOneChat && prefs.getString(LASTING_CHAT, null) != chat.id) prefs.edit().putString(LASTING_CHAT, chat.id).apply()
            } else {
                chats[said.trim()] = chat
                while (chats.size > MAX_CHATS) chats.remove(chats.keys.first())
            }
            return said
        } finally {
            commands = null
            rest()
        }
    }

    /** The chat that gave [answer] is not gone on with: the next question about it gets one of its own. Only [anew] ends the one that lasts. */
    internal suspend fun leave(answer: String, anew: Boolean) {
        asking.withLock {
            chats.remove(answer.trim())
            if (anew) endLasting()
        }
    }

    /** One text written by Muse outside any conversation, in a chat kept for that. A question goes first: it is then written anew after it. */
    internal suspend fun write(system: String, text: String): String {
        while (true) {
            questions.first { it == 0 }
            unlessAsked { asking.withLock { writeNow(system, text) } }?.let { return it }
        }
    }

    /** What [work] gives; null when a question came and cut it off. */
    private suspend fun unlessAsked(work: suspend () -> String): String? = coroutineScope {
        var cut = false
        val job = async { work() }
        val asked = launch {
            questions.first { it > 0 }
            cut = true
            job.cancel()
        }
        try {
            job.await()
        } catch (cancel: CancellationException) {
            currentCoroutineContext().ensureActive()
            if (cut) null else throw cancel
        } finally {
            asked.cancel()
        }
    }

    private suspend fun writeNow(system: String, text: String): String {
        val id = prefs.getString(NOTES_CHAT, null)
        val chat = Chat(id ?: Uuid.random().toString(), open = id != null)
        try {
            return converse(chat, "[Visor: $system]\n\n$text", null, null, spoken = false, session?.takeIf { it.alive }?.commands ?: offeredLast)
                .also { if (id == null) prefs.edit().putString(NOTES_CHAT, chat.id).apply() }
        } finally {
            rest()
        }
    }

    private suspend fun converse(chat: Chat, text: String, image: ByteArray?, audio: ByteArray?, spoken: Boolean, specs: String): String {
        val muse = session(specs)
        val body = JSONObject().put("message", text).put("output_modality", "text").put("device_id", node).put("session_id", chat.id)
        if (spoken) body.put("device", "mcu-wearable")
        if (image != null || audio != null) {
            // With items Muse reads only those, so the text is one of them.
            val items = JSONArray().put(JSONObject().put("type", "text").put("text", text))
            image?.let { items.put(JSONObject().put("type", "image").put("mime_type", "image/jpeg").put("data_base64", Base64.encode(it))) }
            audio?.let { items.put(JSONObject().put("type", "file").put("mime_type", "audio/wav").put("filename", "voice_note.wav").put("data_base64", Base64.encode(it))) }
            body.put("items", items)
        }
        // A chat Muse has is listened to before the question goes; a new one is there only once it has.
        var events = if (chat.open) muse.follow(chat.id) else null
        val fresh = events == null
        try {
            val (status, ack) = muse.call("POST", "/chat/stream", body)
            if (status !in 200..299 || ack == null) throw IOException("Muse answered $status", null)
            chat.open = true
            val from = events ?: checkNotNull(muse.follow(chat.id)) { "Muse did not open the chat" }.also { events = it }
            val turn = MuseTurn(ack, chat.id, fresh, clock())
            while (!turn.answered(clock())) {
                val more = select {
                    from.all.onReceiveCatching { got ->
                        got.getOrNull()?.let { turn.hear(it, clock()) }
                        got.exceptionOrNull()?.let { throw it }
                        !got.isClosed
                    }
                    onTimeout(TICK_MS) { true }
                }
                if (!more) break
            }
            return turn.text
        } finally {
            events?.close()
        }
    }

    private fun clock() = monoNanos() / 1_000_000

    private companion object {
        const val NODE = "node"
        const val NOTES_CHAT = "notes_chat"
        const val LASTING_CHAT = "lasting_chat"

        const val IDLE_MS = 5 * 60_000L
        const val WAKE_MS = 3_000L
        const val OPEN_TRIES = 8
        const val TICK_MS = 250L
        const val MAX_CHATS = 20

        // Where the Meta AI app asks for the same things as Muse's own app.
        const val HATCH = "https://hatch-api.meta.ai/hatch"
        const val NOISE_HOST = "hatch.metaaivm.com"
    }
}
