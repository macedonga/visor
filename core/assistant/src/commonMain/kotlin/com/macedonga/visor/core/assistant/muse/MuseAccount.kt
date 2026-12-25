@file:OptIn(ExperimentalCoroutinesApi::class)

package com.macedonga.visor.core.assistant.muse

import com.macedonga.visor.core.assistant.AssistantConfigStore
import com.macedonga.visor.core.assistant.HttpAnswer
import com.macedonga.visor.core.assistant.JSONArray
import com.macedonga.visor.core.assistant.JSONObject
import com.macedonga.visor.core.assistant.Prefs
import com.macedonga.visor.core.assistant.http
import com.macedonga.visor.core.assistant.monoNanos
import com.macedonga.visor.core.protocol.currentTimeMillis
import com.macedonga.visor.core.transport.IOException
import kotlin.io.encoding.Base64
import kotlin.uuid.Uuid
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/** Meta takes the saved login no more, or there is none. */
internal class MetaLoginEnded : IOException("Muse needs a new Meta login", null)

/** The person's Meta login as Muse takes it: whether there is one, and a new Meta AI token of it, null when Meta takes it no more. */
class MetaAiLogin(val present: () -> Boolean, val token: suspend () -> String?)

/**
 * The person's own Muse, reached as a gadget of Meta's Muse Gadget SDK. The Muse app pairs this phone over Bluetooth
 * with the person's SDK token and leaves the tokens in [prefs]; a question then goes to their Muse's machine in a side
 * chat. The SDK's terms make the token personal, so Visor has none of its own.
 */
class MuseAccount(
    private val prefs: Prefs, private val store: AssistantConfigStore, private val radio: GadgetRadio?,
    private val login: MetaAiLogin = MetaAiLogin({ false }, { null }),
) {

    /** Where pairing stands. [Waiting.name] is what the Muse app lists. */
    sealed interface Pairing {
        data object Idle : Pairing
        data class Waiting(val name: String) : Pairing
        data object Finishing : Pairing
        data class Failed(val why: Why, val words: String = "") : Pairing
    }

    enum class Why { NOBODY_CAME, REMOVED, LOGIN, OTHER }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var window: Job? = null

    private val _notes = MutableSharedFlow<String>(extraBufferCapacity = 32)
    /** What the pairing and the connection did, for the event log. */
    val notes: SharedFlow<String> = _notes.asSharedFlow()

    private fun note(text: String) {
        _notes.tryEmit(text)
    }

    private val _pairing = MutableStateFlow<Pairing>(Pairing.Idle)
    val pairing: StateFlow<Pairing> = _pairing.asStateFlow()

    private val _sdkToken = MutableStateFlow(prefs.getString(SDK_TOKEN, null).orEmpty())
    val sdkToken: StateFlow<String> = _sdkToken.asStateFlow()

    fun keepSdkToken(token: String) {
        _sdkToken.value = token.trim()
        prefs.edit().putString(SDK_TOKEN, token.trim()).apply()
    }

    private val me: GadgetIdentity by lazy {
        GadgetIdentity(prefs.getString(MAC, null) ?: GadgetIdentity.newMac().also { prefs.edit().putString(MAC, it).commit() })
    }

    // --- pairing -----------------------------------------------------------

    /** Shows this phone to the Muse app for ten minutes. */
    fun pair() {
        window?.cancel()
        window = scope.launch {
            var link: GadgetLink? = null
            try {
                withTimeout(WINDOW_MS) {
                    link = checkNotNull(radio) { "no Bluetooth here" }.open(me.radioName)
                    _pairing.value = Pairing.Waiting(me.radioName)
                    note("waiting for the Muse app as ${me.radioName}")
                    serve(checkNotNull(link))
                }
                // The app reads the last word before the phone is gone.
                delay(LAST_WORD_MS)
                _pairing.value = Pairing.Idle
            } catch (_: TimeoutCancellationException) {
                note("the Muse app did not come in ten minutes")
                _pairing.value = Pairing.Failed(Why.NOBODY_CAME)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                note("pairing failed: ${e.message}")
                _pairing.value = Pairing.Failed(Why.OTHER, e.message ?: e::class.simpleName.orEmpty())
            } finally {
                link?.close()
            }
        }
    }

    /** The page was left, or the person thought better of it. */
    fun stopPairing() {
        window?.cancel()
        window = null
        if (_pairing.value !is Pairing.Failed) _pairing.value = Pairing.Idle
    }

    /** Whether Visor has a Meta login to pair with. */
    val canSignIn: Boolean get() = login.present()

    /** Pairs with the Meta login Visor already has: Muse gives the gadget's tokens to the account that login is of. */
    fun signIn() {
        if (window?.isActive == true) return
        _pairing.value = Pairing.Finishing
        window = scope.launch {
            try {
                val body = JSONObject().put("device_id", me.node).put("sdk_token", _sdkToken.value).put("abra_device_app_fbid", GADGET_APP)
                val answer = withLogin { ask("$HATCH/device_token/mint", it, body) }
                minted(answer.code, answer.text)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                note("signing in failed: ${e.message}")
                _pairing.value = Pairing.Failed(if (e is MetaLoginEnded) Why.LOGIN else Why.OTHER, e.message ?: e::class.simpleName.orEmpty())
            }
        }
    }

    private val _loginEnded = MutableStateFlow(false)
    /** Muse was needed and there was no Meta login that works. */
    val loginEnded: StateFlow<Boolean> = _loginEnded.asStateFlow()

    /** The person is logging in again; the next use tells whether it worked. */
    fun loggingIn() {
        _loginEnded.value = false
        if (_pairing.value is Pairing.Failed) _pairing.value = Pairing.Idle
    }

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

    /** Keeps the tokens of a mint's answer. */
    private suspend fun minted(status: Int, words: String) {
        val tokens = runCatching { JSONObject(words) }.getOrNull()?.let { it.optJSONObject("payload") ?: it }
        val access = tokens?.words("access_token")
        val refresh = tokens?.words("refresh_token")
        if (status !in 200..299 || access == null || refresh == null) {
            // Without a refusal the answer may hold a token: only its shape is said.
            val why = if (status in 200..299) "no tokens in the answer" else words.take(200)
            note("Muse gave no tokens: HTTP $status $why")
            _pairing.value = Pairing.Failed(Why.OTHER, "HTTP $status $why")
            return
        }
        note("Muse gave a gadget's tokens")
        val kept = accept(MuseHandover(access, refresh, "", API, NOISE_HOST, ""))
        _pairing.value = if (kept) Pairing.Idle else Pairing.Failed(Why.OTHER, "the tokens reach no Muse")
    }

    private suspend fun serve(link: GadgetLink) {
        var paired = false
        val gathered = MusePackets()
        val setup = MusePairing(
            me, _sdkToken.value,
            say = { text ->
                for (packet in if (text.startsWith("{")) MusePackets.split(text.encodeToByteArray(), link.room) else listOf(text.encodeToByteArray())) {
                    link.send(packet)
                    delay(PACKET_GAP_MS)
                }
            },
            drop = {
                delay(DROP_MS)
                link.drop()
            },
            accept = { handover -> accept(handover).also { paired = it } },
            onStep = { _pairing.value = Pairing.Finishing },
        )
        for (packet in link.packets) {
            if (packet.isEmpty()) {
                gathered.reset()
                setup.reset()
                if (paired) return
                _pairing.value = Pairing.Waiting(me.radioName)
                continue
            }
            try {
                setup.hear(gathered.take(packet) ?: continue)
            } catch (e: IOException) {
                // The tokens are kept by now; only the last word to the app was lost.
                if (!paired) throw e
            }
            if (paired) return
        }
        error("Bluetooth stopped")
    }

    /** Whether the tokens the Muse app handed over reach a Muse; then they are this phone's. */
    private suspend fun accept(h: MuseHandover): Boolean {
        val machines = runCatching { machines(h.api, h.access) }.onFailure { note("the new tokens did not work: ${it.message}") }.getOrNull()
        if (machines.isNullOrEmpty()) return false
        close()
        prefs.edit().putString(ACCESS, h.access).putString(REFRESH, h.refresh).putLong(SAVED, currentTimeMillis())
            .putString(USERNAME, h.username).putString(SERVER, h.api).putString(MACHINE, h.machine).remove(UNSURE).commit()
        store.update { it.copy(muse = h.username.ifEmpty { "Muse" }) }
        note("paired")
        return true
    }

    /** Drops the pairing here. The Muse app keeps the gadget in its list until the person removes it there. */
    fun forget() = forget(null)

    private fun forget(why: Why?) {
        close()
        prefs.edit().remove(ACCESS).remove(REFRESH).remove(SAVED).remove(USERNAME).remove(SERVER).remove(MACHINE).remove(UNSURE).commit()
        store.update { it.copy(muse = "") }
        chats.clear()
        _pairing.value = if (why == null) Pairing.Idle else Pairing.Failed(why)
        note(if (why == null) "pairing dropped" else "Muse no longer knows Visor")
    }

    // --- the account -------------------------------------------------------

    private class Machine(val id: String, val token: String, val main: Boolean)
    private class Rejected : IOException("Muse did not take Visor's token", null)

    private val tokens = Mutex()

    private suspend fun ask(url: String, bearer: String, body: JSONObject?): HttpAnswer {
        val headers = buildMap {
            put("Authorization", "Bearer $bearer")
            put("X-API-Version", "1.0.0")
            put("User-Agent", "Visor")
            if (body != null) put("Content-Type", "application/json")
        }
        // A redirect would carry the token along.
        return http(url, headers, body?.toString()?.encodeToByteArray(), connectMs = 10_000, readMs = 15_000, followRedirects = false)
    }

    private suspend fun machines(api: String, access: String): List<Machine> {
        val answer = ask("$api/fetch_vms", access, null)
        if (answer.code == 401) throw Rejected()
        if (answer.code !in 200..299) throw IOException("Muse answered ${answer.code}", null)
        val list = JSONObject(answer.text).optJSONArray("vm_list") ?: return emptyList()
        return (0 until list.length()).mapNotNull { i ->
            val m = list.optJSONObject(i) ?: return@mapNotNull null
            val url = m.words("vm_ws_url") ?: m.words("vm_url") ?: return@mapNotNull null
            val label = url.substringAfter("://", "").takeIf { '.' in it }?.substringBefore('.')?.takeIf { l -> l.all { it.isLetterOrDigit() || it == '-' } }
            Machine(m.words("vm_id") ?: label?.ifEmpty { null } ?: return@mapNotNull null, m.words("vm_auth_token") ?: return@mapNotNull null, m.opt("default") == true)
        }
    }

    private fun server() = prefs.getString(SERVER, null) ?: API

    /** The access token, renewed once it is three hours old or when [refused]. */
    private suspend fun access(refused: String? = null): String = tokens.withLock {
        val now = prefs.getString(ACCESS, null) ?: throw IOException("Muse is not paired", null)
        if (refused != null && refused != now) return now
        val old = currentTimeMillis() - prefs.getLong(SAVED, 0)
        if (refused == null && old in 0..RENEW_MS) return now
        // A renewal without an answer may have used the refresh token up. Muse takes one behind but not two, so it waits.
        if (currentTimeMillis() - prefs.getLong(UNSURE, 0) in 0..RETRY_MS) return if (refused == null) now else throw Rejected()
        // Once sent, its answer is kept even if the question is given up on.
        withContext(NonCancellable) { renew() } ?: if (refused == null) now else throw Rejected()
    }

    /** New tokens in place of the old; null when there were none to have for now. */
    private suspend fun renew(): String? {
        val refresh = prefs.getString(REFRESH, null).orEmpty().substringAfterLast(':')
        val body = JSONObject().put("device_id", me.node).put("sdk_token", _sdkToken.value.ifEmpty { null })
        prefs.edit().putLong(UNSURE, currentTimeMillis()).commit()
        val answer = try {
            ask("${server()}/device_token/refresh", "hatch_refresh:$refresh", body)
        } catch (e: IOException) {
            note("the token was not renewed: ${e.message}")
            return null
        }
        if (answer.code == 401) {
            forget(Why.REMOVED)
            throw IOException("Muse no longer knows Visor: pair again", null)
        }
        val o = runCatching { JSONObject(answer.text) }.getOrNull()?.let { it.optJSONObject("payload") ?: it }
        val access = o?.words("access_token")
        val next = o?.words("refresh_token")
        if (answer.code !in 200..299 || access == null || next == null) {
            note("the token was not renewed: HTTP ${answer.code}")
            if (answer.code in 300..499 || answer.code == 503) prefs.edit().remove(UNSURE).commit()
            return null
        }
        prefs.edit().putString(ACCESS, access).putString(REFRESH, next).putLong(SAVED, currentTimeMillis()).remove(UNSURE).commit()
        return access
    }

    private suspend fun machine(): Machine {
        val token = access()
        val all = try {
            machines(server(), token)
        } catch (_: Rejected) {
            machines(server(), access(refused = token))
        }
        val wanted = prefs.getString(MACHINE, null)
        return all.firstOrNull { it.id == wanted } ?: all.firstOrNull { it.main } ?: all.firstOrNull() ?: throw IOException("this account has no Muse", null)
    }

    /** Whether Muse still takes Visor's tokens; throws why not. */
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

    private suspend fun session(specs: String): MuseSession = opening.withLock {
        idle?.cancel()
        session?.let { if (it.alive && it.commands == specs) return it else close() }
        var machine = machine()
        var woken = false
        repeat(OPEN_TRIES) { attempt ->
            val next = MuseSession(scope, me.node, specs, ::command) { forget(Why.REMOVED) }
            try {
                next.open(NOISE_HOST, machine.id, machine.token)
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

    /** Only the person's own login wakes a machine; a gadget's token is refused (401). */
    private suspend fun wake(machine: String) {
        val answer = withLogin { ask("$HATCH/vm/wake", it, JSONObject().put("vm_id", machine).put("retry_count", 0)) }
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
    private val asking = Mutex()

    /**
     * Muse's answer to [question] after [past], the questions and answers before it, newest last. [guide] says how to
     * answer and goes along when it changed. [spoken] asks for the short sentences of a wearable.
     */
    internal suspend fun answer(
        guide: String, past: List<Pair<String, String>>, question: String, image: ByteArray?, audio: ByteArray?, spoken: Boolean, offered: MuseCommands?,
    ): String = asking.withLock {
        val last = past.lastOrNull()?.second?.trim()
        val chat = last?.let(chats::remove) ?: Chat(Uuid.random().toString())
        val before = if (chat.open || past.isEmpty()) "" else past.joinToString("\n", "What was said before:\n", "\n") { (q, a) -> "Wearer: $q\nYou: $a" }
        val about = (if (guide == chat.told) "" else "$guide\n") + before
        val text = (if (about.isEmpty()) "" else "[Visor: ${about.trim()}]\n\n") + question
        commands = offered
        try {
            val said = converse(chat, text, image, audio, spoken, (offered?.specs ?: JSONObject()).toString())
            chat.told = guide
            chats[said.trim()] = chat
            while (chats.size > MAX_CHATS) chats.remove(chats.keys.first())
            return said
        } finally {
            commands = null
            idle = scope.launch {
                delay(IDLE_MS)
                opening.withLock { close() }
            }
        }
    }

    /** One text written by Muse outside any conversation, in a chat kept for that. */
    internal suspend fun write(system: String, text: String): String = asking.withLock {
        val id = prefs.getString(NOTES_CHAT, null)
        val chat = Chat(id ?: Uuid.random().toString(), open = id != null)
        converse(chat, "[Visor: $system]\n\n$text", null, null, spoken = false, session?.takeIf { it.alive }?.commands ?: "{}")
            .also { if (id == null) prefs.edit().putString(NOTES_CHAT, chat.id).apply() }
    }

    private suspend fun converse(chat: Chat, text: String, image: ByteArray?, audio: ByteArray?, spoken: Boolean, specs: String): String {
        val muse = session(specs)
        val body = JSONObject().put("message", text).put("output_modality", "text").put("device_id", me.node).put("session_id", chat.id)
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
        const val MAC = "mac"
        const val SDK_TOKEN = "sdk_token"
        const val ACCESS = "access"
        const val REFRESH = "refresh"
        const val SAVED = "saved_at"
        const val UNSURE = "renewing_since"
        const val USERNAME = "username"
        const val SERVER = "api"
        const val MACHINE = "vm_id"
        const val NOTES_CHAT = "notes_chat"

        const val WINDOW_MS = 10 * 60_000L
        const val LAST_WORD_MS = 1_500L
        const val DROP_MS = 300L
        const val PACKET_GAP_MS = 50L
        const val RENEW_MS = 3 * 3_600_000L
        const val RETRY_MS = 5 * 60_000L
        const val IDLE_MS = 5 * 60_000L
        const val WAKE_MS = 3_000L
        const val OPEN_TRIES = 8
        const val TICK_MS = 250L
        const val MAX_CHATS = 20
        // Where the Meta AI app asks for the same things as Muse's own app.
        const val HATCH = "https://hatch-api.meta.ai/hatch"

        // The app id the Muse app gives a gadget of the SDK.
        const val GADGET_APP = 1503079994796347L

    }
}
