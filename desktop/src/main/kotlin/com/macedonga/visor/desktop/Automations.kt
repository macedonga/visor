package com.macedonga.visor.desktop

import com.macedonga.visor.core.link.LinkState
import com.macedonga.visor.kit.KitException
import com.macedonga.visor.kit.protocol.GlassesStatus
import com.macedonga.visor.kit.protocol.Link
import com.macedonga.visor.kit.protocol.Topics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.awt.Desktop
import java.io.File
import java.io.IOException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap

/** When [event] happens, do [action] with [text]. */
@Serializable
data class Automation(
    val id: String,
    val on: Boolean = true,
    val event: String = CAPTURED,
    /** For [BATTERY]: at or under this many percent. */
    val level: Int = 20,
    val action: String = RUN,
    /** The command, what to open, the words to show or the address to call. `{file}` and the like are filled in. */
    val text: String = "",
) {
    companion object {
        /** A photo or a video was taken with the glasses. */
        const val CAPTURED = "captured"

        /** A photo or a video landed on this computer. */
        const val IMPORTED = "imported"
        const val CONNECTED = "connected"
        const val DISCONNECTED = "disconnected"
        const val BATTERY = "battery"
        const val WORN = "worn"
        const val TAKEN_OFF = "taken_off"
        val EVENTS = listOf(IMPORTED, CAPTURED, CONNECTED, DISCONNECTED, BATTERY, WORN, TAKEN_OFF)

        const val RUN = "run"
        const val OPEN = "open"
        const val NOTIFY = "notify"
        const val WEBHOOK = "webhook"

        /** Brings over what is new. */
        const val IMPORT = "import"
        val ACTIONS = listOf(RUN, OPEN, NOTIFY, WEBHOOK, IMPORT)

        /** What an event knows, for [text]: `{file}` is the file that landed, `{battery}` the glasses' percent. */
        fun facts(event: String): List<String> = when (event) {
            IMPORTED -> listOf("file", "name", "type")
            CAPTURED -> listOf("id", "type")
            else -> emptyList()
        } + listOf("battery", "glasses", "event", "time")
    }
}

/** How an automation last went: [failure] is null when it did what it was for. */
data class Ran(val at: Long, val failure: String? = null, val output: String = "")

/**
 * The person's automations, kept in [file], and the watch that runs them. They run while the phone is linked and
 * answering: what the glasses do while it is away is not seen. A command is started as written, word by word, with no
 * shell in between, so a file's name is one word however it is spelled.
 */
class Automations(
    private val file: File,
    private val phone: Phone,
    private val importer: Importer,
    private val prefs: Prefs,
    private val ledger: Ledger,
    private val scope: CoroutineScope,
    private val log: (String) -> Unit,
) {
    @Serializable
    private data class Kept(val list: List<Automation> = emptyList())

    private val _list = MutableStateFlow(
        file.takeIf { it.isFile }?.let { runCatching { Files_.decodeFromString(Kept.serializer(), it.readText()) }.getOrNull() }?.list.orEmpty(),
    )
    val list: StateFlow<List<Automation>> = _list.asStateFlow()

    private val _ran = MutableStateFlow<Map<String, Ran>>(emptyMap())

    /** How each went the last time, by id, since the app started. */
    val ran: StateFlow<Map<String, Ran>> = _ran.asStateFlow()

    private val _running = MutableStateFlow<Set<String>>(emptySet())
    val running: StateFlow<Set<String>> = _running.asStateFlow()

    // One at a time for each automation: a script meets its files in the order they came.
    private val turns = ConcurrentHashMap<String, Mutex>()

    @Synchronized
    fun put(one: Automation) {
        _list.update { old -> if (old.any { it.id == one.id }) old.map { if (it.id == one.id) one else it } else old + one }
        keep()
    }

    @Synchronized
    fun remove(id: String) {
        _list.update { old -> old.filter { it.id != id } }
        _ran.update { it - id }
        keep()
    }

    private fun keep() {
        runCatching { save(file, Files_.encodeToString(Kept.serializer(), Kept(_list.value))) }
    }

    fun start() {
        scope.launch {
            importer.saved.collect { (item, saved) -> fire(Automation.IMPORTED, mapOf("file" to saved.path, "name" to saved.name, "type" to item.type)) }
        }
        scope.launch {
            phone.state.collectLatest { state ->
                val session = (state as? LinkState.Connected)?.session ?: return@collectLatest
                try {
                    session.events(Topics.CAPTURES_AVAILABLE, Unit).collect { fire(Automation.CAPTURED, mapOf("id" to it.id, "type" to it.type.id)) }
                } catch (e: KitException) {
                    // A phone that does not say: the other events still come.
                } catch (e: IOException) {
                }
            }
        }
        scope.launch {
            var before: GlassesStatus? = null
            phone.status.collect { now ->
                val was = before
                before = now
                // The first read is how things are, not something that happened; and another pair is another story.
                if (was == null || now == null || was.serial != now.serial) return@collect
                val there = now.link == Link.CONNECTED
                if (there && was.link != Link.CONNECTED) fire(Automation.CONNECTED)
                if (!there && was.link == Link.CONNECTED) fire(Automation.DISCONNECTED)
                if (there && was.worn == false && now.worn == true) fire(Automation.WORN)
                if (there && was.worn == true && now.worn == false) fire(Automation.TAKEN_OFF)
                val old = was.battery
                val new = now.battery
                if (there && old != null && new != null && new < old) fire(Automation.BATTERY) { new <= it.level && old > it.level }
            }
        }
    }

    private fun fire(event: String, facts: Map<String, String> = emptyMap(), only: (Automation) -> Boolean = { true }) {
        val all = common(event) + facts
        for (one in _list.value) if (one.on && one.event == event && only(one)) scope.launch { run(one, all) }
    }

    private fun common(event: String): Map<String, String> {
        val status = phone.status.value
        return mapOf(
            "event" to event,
            "time" to Instant.now().toString(),
            "glasses" to (status?.name ?: status?.model).orEmpty(),
            "battery" to status?.battery?.toString().orEmpty(),
        )
    }

    /** Facts to try [event] with, when it has not happened: the newest file that came over, if any. */
    fun sample(event: String): Map<String, String> {
        val newest = ledger.marks.value.values.lastOrNull()?.let(::File)?.takeIf { it.isFile } ?: File(prefs.folder, "photo.jpg")
        return common(event) + when (event) {
            Automation.IMPORTED -> mapOf("file" to newest.path, "name" to newest.name, "type" to "photo")
            Automation.CAPTURED -> mapOf("id" to "sample", "type" to "photo")
            else -> emptyMap()
        }
    }

    /** Does what [one] is for, now, and keeps how it went. */
    suspend fun run(one: Automation, facts: Map<String, String> = sample(one.event)): Ran = turns.getOrPut(one.id) { Mutex() }.withLock {
        _running.update { it + one.id }
        val ran = try {
            act(one, facts)
        } finally {
            _running.update { it - one.id }
        }
        _ran.update { it + (one.id to ran) }
        // Never the command or the address: they may hold a key.
        if (ran.failure != null) log("Automations: ${one.event} then ${one.action} failed: ${ran.failure}")
        ran
    }

    private suspend fun act(one: Automation, facts: Map<String, String>): Ran = withContext(Dispatchers.IO) {
        val at = System.currentTimeMillis()
        try {
            when (one.action) {
                Automation.RUN -> command(one.text, facts, at)
                Automation.OPEN -> {
                    open(fill(one.text.trim(), facts))
                    Ran(at)
                }
                Automation.NOTIFY -> {
                    Platform.notify(fill(one.text, facts))
                    Ran(at)
                }
                Automation.WEBHOOK -> post(one.text.trim(), facts, at)
                Automation.IMPORT -> {
                    importer.add(importer.fresh.value)
                    Ran(at)
                }
                else -> Ran(at, one.action)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Ran(at, e.message?.lineSequence()?.firstOrNull()?.take(120) ?: e.javaClass.simpleName)
        }
    }

    private fun command(text: String, facts: Map<String, String>, at: Long): Ran {
        val words = words(text).map { fill(it, facts) }
        if (words.isEmpty()) return Ran(at, T.autoNothing)
        val process = try {
            ProcessBuilder(words).redirectErrorStream(true).apply {
                // For a script that would rather read them than be handed them.
                for ((name, value) in facts) environment()["VISOR_" + name.uppercase()] = value
                directory(File(System.getProperty("user.home")))
            }.start()
        } catch (e: IOException) {
            // Said in the person's words: the system's own line names folders nobody asked about.
            return Ran(at, T.autoNoProgram)
        }
        process.outputStream.close()
        // What it said, the end of it: enough to see why it failed.
        val said = StringBuilder()
        process.inputStream.bufferedReader().use { reader ->
            val buffer = CharArray(2048)
            while (true) {
                val n = reader.read(buffer)
                if (n < 0) break
                said.append(buffer, 0, n)
                if (said.length > KEEP * 2) said.delete(0, said.length - KEEP)
            }
        }
        val code = process.waitFor()
        return Ran(at, if (code == 0) null else T.autoExit.fill(code), said.toString().takeLast(KEEP).trim())
    }

    private fun open(target: String) {
        if (target.isEmpty()) throw IOException(T.autoNothing)
        if (ADDRESS.containsMatchIn(target)) Desktop.getDesktop().browse(URI(target)) else Desktop.getDesktop().open(File(target))
    }

    private fun post(address: String, facts: Map<String, String>, at: Long): Ran {
        val uri = runCatching { URI(address) }.getOrNull()?.takeIf { it.scheme == "http" || it.scheme == "https" } ?: return Ran(at, T.autoNoAddress)
        val body = JsonObject(facts.mapValues { (name, value) -> value.toIntOrNull()?.takeIf { name == "battery" }?.let { JsonPrimitive(it) } ?: JsonPrimitive(value) }).toString()
        val request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(20)).header("Content-Type", "application/json")
            .header("User-Agent", "Visor").POST(HttpRequest.BodyPublishers.ofString(body)).build()
        val answer = HTTP.send(request, HttpResponse.BodyHandlers.ofString())
        return Ran(at, if (answer.statusCode() < 300) null else "HTTP ${answer.statusCode()}", answer.body().takeLast(KEEP).trim())
    }

    companion object {
        private const val KEEP = 4_000
        private val ADDRESS = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*://")
        private val FACT = Regex("""\{([a-z_]+)}""")
        private val HTTP: HttpClient by lazy { HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build() }

        /** [text] with each `{name}` it knows filled in; one it does not know stays as written. */
        fun fill(text: String, facts: Map<String, String>): String = FACT.replace(text) { facts[it.groupValues[1]] ?: it.value }

        /** A command line as its words: blanks part them, and quotes of either kind keep blanks inside one word. */
        fun words(line: String): List<String> {
            val out = ArrayList<String>()
            val word = StringBuilder()
            var quote = 0.toChar()
            var open = false
            for (c in line) {
                when {
                    quote != 0.toChar() -> if (c == quote) quote = 0.toChar() else word.append(c)
                    c == '"' || c == '\'' -> {
                        quote = c
                        open = true
                    }
                    c.isWhitespace() -> {
                        if (open || word.isNotEmpty()) out += word.toString()
                        word.setLength(0)
                        open = false
                    }
                    else -> word.append(c)
                }
            }
            if (open || word.isNotEmpty()) out += word.toString()
            return out
        }
    }
}
