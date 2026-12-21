@file:OptIn(KitInternal::class)

package com.macedonga.visor.desktop

import com.macedonga.visor.core.link.LinkSession
import com.macedonga.visor.core.link.LinkState
import com.macedonga.visor.kit.KitException
import com.macedonga.visor.kit.protocol.KitInternal
import com.macedonga.visor.kit.protocol.LiveConfig
import com.macedonga.visor.kit.protocol.LiveQuality
import com.macedonga.visor.kit.protocol.Methods
import com.macedonga.visor.kit.protocol.Scope
import com.macedonga.visor.kit.protocol.ToolAnswer
import com.macedonga.visor.kit.protocol.ToolCall
import com.macedonga.visor.kit.protocol.ToolSpec
import com.macedonga.visor.kit.protocol.ToolsOffer
import com.macedonga.visor.kit.protocol.Topics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.io.File
import java.io.IOException
import java.text.Normalizer
import java.time.Instant
import java.time.ZoneId

/** One thing the assistant did here. [about] is what it was done to: a site, a program, a file's name; never a text it was handed. */
data class Did(val at: Long, val tool: String, val about: String, val ok: Boolean)

/**
 * The glasses' assistant on this computer. While the phone is connected, the model of the wearer's assistant is
 * offered these tools, and each call of one is done here and answered with what happened. The model never starts a
 * program with words of its own, presses Enter or a shortcut, or deletes, moves or reads a file.
 */
class Assist(
    private val prefs: Prefs,
    private val phone: Phone,
    private val importer: Importer,
    private val ledger: Ledger,
    private val live: LiveCamera,
    private val automations: Automations,
    private val scope: CoroutineScope,
    private val log: (String) -> Unit,
    private val desk: Desk = Desk.own,
) {
    sealed interface State {
        /** Switched off here, or the phone is away. */
        data object Idle : State

        /** The phone's Visor is older than this. */
        data object Old : State

        /** The model has so many tools of this computer. */
        data class Offered(val tools: Int) : State

        /** The phone did not take them. */
        data class Refused(val why: String) : State
    }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state.asStateFlow()

    private val _done = MutableStateFlow<List<Did>>(emptyList())

    /** What the assistant did here since Visor opened, newest first. */
    val done: StateFlow<List<Did>> = _done.asStateFlow()

    private class Said(val text: String, val ok: Boolean = true, val about: String = "")

    private class Tool(val name: String, val group: String, val help: String, val schema: JsonObject = NOTHING, val run: suspend (JsonObject) -> Said)

    /** An automation the model may ask for: what it tells the model, and so what changes the offer. */
    private data class Asked(val id: String, val name: String, val does: String)

    @Volatile
    private var programs: List<Program> = emptyList()

    @Volatile
    private var listed = 0L

    fun start() {
        scope.launch {
            val asked = automations.list.map { list ->
                list.filter { one -> one.on && one.triggers.any { it.kind == Auto.ASSISTANT } }
                    .map { one -> Asked(one.id, title(one), one.triggers.first { it.kind == Auto.ASSISTANT }.text.trim()) }
            }.distinctUntilChanged()
            val choice = prefs.value.map { it.assistant to it.assistantOff }.distinctUntilChanged()
            val link = phone.state.map { it as? LinkState.Connected }.distinctUntilChanged { a, b -> a?.session === b?.session }
            combine(link, choice, asked) { connected, (on, off), autos -> Triple(connected, if (on) off else null, autos) }.collectLatest { (connected, off, autos) ->
                _state.value = State.Idle
                if (connected == null || off == null) return@collectLatest
                // A phone with an older Visor knows the topic and does not let a computer have it.
                if (Topics.ASSISTANT_TOOLS.name !in connected.kit.topics || Scope.ASSISTANT !in connected.kit.granted) {
                    _state.value = State.Old
                    log("the phone's Visor does not take a computer's tools yet")
                    return@collectLatest
                }
                // Two automations of one name are told apart by a number.
                val used = HashSet<String>()
                val runs = autos.map { one ->
                    val base = (RUN + slug(one.name).ifEmpty { "automation" }).take(NAME_CHARS - 3)
                    automation(generateSequence(1) { it + 1 }.map { n -> if (n == 1) base else "${base}_$n" }.first(used::add), one)
                }
                val tools = (tools().filter { it.group !in off } + runs).associateBy { it.name }
                if (tools.isEmpty()) return@collectLatest
                if (GROUP_OPEN !in off) scope.launch(Dispatchers.IO) { programs() }
                offer(connected.session, tools)
            }
        }
    }

    private suspend fun offer(session: LinkSession, tools: Map<String, Tool>) {
        val specs = tools.values.map { tool ->
            ToolSpec {
                name = tool.name
                description = tool.help
                schema = tool.schema
            }
        }
        try {
            _state.value = State.Offered(tools.size)
            log("offered ${tools.size} tools")
            // Each call on its own, and not under this offer: a switch that changes the offer does not stop what was asked for.
            session.events(Topics.ASSISTANT_TOOLS, ToolsOffer(specs)).collect { call -> scope.launch { answer(session, tools, call) } }
        } catch (e: KitException) {
            log("the phone did not take the tools: ${e.reason ?: e.code.id}")
            _state.value = State.Refused(e.reason ?: e.code.id)
        } catch (e: IOException) {
            // The link went: the tools are offered again when it is back.
            _state.value = State.Idle
        }
    }

    private suspend fun answer(session: LinkSession, tools: Map<String, Tool>, call: ToolCall) {
        val tool = tools[call.tool]
        val since = System.nanoTime()
        val said = if (tool == null) Said("This computer offers no tool called ${call.tool}.", false) else try {
            withTimeoutOrNull(ANSWER_MS) { tool.run(call.arguments as? JsonObject ?: JsonObject(emptyMap())) } ?: Said("It took too long, and was given up.", false)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Said("It failed on the computer (${e.javaClass.simpleName}).", false)
        }
        val ms = (System.nanoTime() - since) / 1_000_000
        // Never what was asked with: a text typed or copied is the person's own.
        log("${call.tool}: ${if (said.ok) "done" else "not done"} in $ms ms")
        _done.update { (listOf(Did(System.currentTimeMillis(), call.tool, said.about, said.ok)) + it).take(DONE) }
        try {
            session.call(Methods.ASSISTANT_TOOLS_ANSWER, ToolAnswer(call.id, said.text, !said.ok))
        } catch (e: KitException) {
            log("${call.tool}: the answer came too late for the model (${e.reason ?: e.code.id})")
        } catch (e: IOException) {
        }
    }

    // ----- The tools -----

    private fun tools(): List<Tool> = listOf(
        Tool(
            LINK, GROUP_OPEN, "Opens a web page in the browser of the wearer's computer. Use it when they ask to open, show or look up a site or a link on the computer.",
            schema(listOf("url"), "url" to text("The address, such as https://example.com/page.")),
        ) { input ->
            val address = webAddress(input.text("url")) ?: return@Tool no("Only web addresses that start with http or https are opened.")
            if (desk.browse(address.toString())) Said("Opened ${address.host} in the browser on the computer.", about = address.host) else no("The computer has no browser Visor can open.")
        },
        Tool(
            APP, GROUP_OPEN, "Starts a program that is installed on the wearer's computer, by its name, such as a music player, a browser or a text editor.",
            schema(listOf("name"), "name" to text("The program's name as the wearer said it.")),
        ) { input -> program(input.text("name")) },
        Tool(
            FIND, GROUP_OPEN,
            "Finds files by name on the wearer's computer, in the Desktop, Documents, Downloads and Pictures folders. It reads no file. " +
                "Tell the wearer the names, never the full paths; a path is for $FILE.",
            schema(
                emptyList(),
                "query" to text("Words of the file's name. Empty for the newest files of a kind."),
                "kind" to pick("What kind of file.", "any", "photo", "video", "audio", "document"),
                "days" to number("Only files changed in the last so many days."),
            ),
        ) { input -> find(input.text("query"), input.text("kind"), input.number("days")) },
        Tool(
            FILE, GROUP_OPEN, "Opens a file or a folder on the wearer's computer with the program the computer uses for it. The path comes from $FIND.",
            schema(listOf("path"), "path" to text("The full path, exactly as $FIND gave it.")),
        ) { input -> open(input.text("path")) },
        Tool(
            SHOW, GROUP_CAPTURES, "Shows on the wearer's computer the newest photo or video that the glasses took and the computer imported.",
            schema(emptyList(), "which" to pick("Which one.", "latest", "photo", "video")),
        ) { input -> show(input.text("which")) },
        Tool(BRING, GROUP_CAPTURES, "Copies the new photos and videos of the glasses to the wearer's computer now.") { bring() },
        Tool(
            MEDIA, GROUP_MEDIA, "Controls what plays on the wearer's computer and how loud: play or pause, the next or previous track, and the volume.",
            schema(
                listOf("action"),
                "action" to pick("What to do.", "play_pause", "next", "previous", "volume_up", "volume_down", "set_volume", "mute", "unmute"),
                "level" to number("The volume from 0 to 100, for set_volume."),
            ),
        ) { input -> media(input.text("action"), input.number("level")) },
        Tool(
            COPY, GROUP_TEXT, "Puts a text on the clipboard of the wearer's computer, ready for them to paste.",
            schema(listOf("text"), "text" to text("The text.")),
        ) { input ->
            val text = input.text("text").ifEmpty { return@Tool no("There was no text to copy.") }
            if (desk.copy(text)) Said("Copied to the computer's clipboard.") else no("The computer's clipboard did not take it.")
        },
        Tool(
            TYPE, GROUP_TEXT,
            "Types a text on the wearer's computer, into whatever window is in front there, as if they typed it. It presses no Enter and no other key.",
            schema(listOf("text"), "text" to text("The text, one line, $TYPED characters at most.")),
        ) { input ->
            val text = input.text("text").replace(Regex("""\s*[\r\n]+\s*"""), " ").take(TYPED).ifEmpty { return@Tool no("There was no text to type.") }
            if (withContext(Dispatchers.IO) { desk.type(text) }) Said("Typed ${text.length} characters into the window in front on the computer.")
            else no("The computer did not let Visor type.")
        },
        Tool(
            NOTICE, GROUP_TEXT, "Shows a short notice on the screen of the wearer's computer.",
            schema(listOf("text"), "text" to text("What the notice says.")),
        ) { input ->
            val text = input.text("text").take(NOTICE_CHARS).ifEmpty { return@Tool no("There was nothing to show.") }
            desk.notify(text)
            Said("Shown on the computer.")
        },
        Tool(LOCK, GROUP_POWER, "Locks the wearer's computer, so that it asks for the password again.") {
            if (withContext(Dispatchers.IO) { desk.lock() }) Said("The computer is locked.") else no("The computer did not lock.")
        },
        Tool(SLEEP, GROUP_POWER, "Puts the wearer's computer to sleep. After it, the computer answers nothing until someone wakes it.") {
            // After the answer is on its way: an asleep computer sends none.
            scope.launch(Dispatchers.IO) {
                delay(SLEEP_AFTER_MS)
                if (!desk.sleep()) log("$SLEEP: the system did not go to sleep")
            }
            Said("The computer is going to sleep.")
        },
        Tool(
            LIVE, GROUP_LIVE,
            "Starts or stops the live picture of the glasses' camera on the wearer's computer, where other programs can take it as a camera.",
            schema(listOf("on"), "on" to flag("True to start it, false to stop it.")),
        ) { input -> live(input.flag("on") ?: return@Tool no("Say whether to start or to stop it.")) },
        Tool(READ_CLIPBOARD, READ, "Reads the text that is on the clipboard of the wearer's computer.") {
            val text = withContext(Dispatchers.IO) { desk.copied() }?.trim().orEmpty()
            if (text.isEmpty()) Said("The computer's clipboard holds no text.") else Said("The computer's clipboard holds: ${text.take(READ_CHARS)}")
        },
    )

    private fun automation(name: String, one: Asked): Tool {
        return Tool(
            name, AUTOMATIONS, "Runs the wearer's own automation \"${one.name}\" on their computer. ${one.does}",
            schema(emptyList(), "text" to text("What the wearer said it is for or about, when the automation takes a text.")),
        ) { input ->
            val now = automations.list.value.firstOrNull { it.id == one.id } ?: return@Tool no("That automation is gone.", one.name)
            val run = scope.async { automations.asked(now, input.text("text")) }
            val (result, reply) = withTimeoutOrNull(RUN_MS) { run.await() } ?: return@Tool Said("Started; it is still running on the computer.", about = one.name)
            when (result.state) {
                Mark.OK -> Said(reply?.takeIf { it.isNotBlank() } ?: "Done: \"${one.name}\" ran on the computer.", about = one.name)
                Run.UNMET -> no("It did not run: its conditions are not true now.", one.name)
                else -> no("It failed" + (result.step?.let { " at step $it" } ?: "") + ": ${result.error.orEmpty()}", one.name)
            }
        }
    }

    private fun no(why: String, about: String = "") = Said(why, false, about)

    /** The list of programs, read again when it is old: a program installed a minute ago is asked for by name too. */
    private fun programs(fresh: Boolean = false): List<Program> {
        val now = System.currentTimeMillis()
        if (fresh || programs.isEmpty() || now - listed > PROGRAMS_MS) synchronized(this) {
            if (fresh || programs.isEmpty() || System.currentTimeMillis() - listed > PROGRAMS_MS) {
                programs = desk.programs()
                listed = System.currentTimeMillis()
            }
        }
        return programs
    }

    private suspend fun program(asked: String): Said = withContext(Dispatchers.IO) {
        val words = plain(asked)
        if (words.isEmpty()) return@withContext no("No program was named.")
        // The whole name, then a name that starts with it, then one that holds every word; the shortest of equals.
        fun best(list: List<Program>) = list.map { it to plain(it.name) }.mapNotNull { (program, name) ->
            val rank = when {
                name == words -> 0
                name.startsWith("$words ") -> 1
                words.split(' ').all { it in name.split(' ') } -> 2
                words in name -> 3
                else -> return@mapNotNull null
            }
            Triple(rank, name.length, program)
        }.minWithOrNull(compareBy({ it.first }, { it.second }))?.third
        val found = best(programs()) ?: best(programs(fresh = true))
        if (found == null) {
            val near = programs.filter { program -> words.split(' ').any { it.length > 2 && it in plain(program.name) } }.take(5).joinToString(", ") { it.name }
            return@withContext no("No program called \"$asked\" is on the computer." + if (near.isNotEmpty()) " Close names: $near." else "", asked)
        }
        if (desk.start(found)) Said("Opened ${found.name} on the computer.", about = found.name) else no("${found.name} did not start.", found.name)
    }

    /** The folders the model may look in and open from: the person's own, never the system's. */
    private fun roots(): List<File> {
        val all = listOf(Platform.desktop, Platform.documents, Platform.downloads, Platform.pictures, prefs.folder).mapNotNull { runCatching { it.canonicalFile }.getOrNull() }.distinct()
        return all.filter { one -> all.none { other -> other != one && one.toPath().startsWith(other.toPath()) } }
    }

    private suspend fun find(query: String, kind: String, days: Int?): Said = withContext(Dispatchers.IO) {
        val words = plain(query).split(' ').filter { it.isNotEmpty() }
        val wanted = KINDS[kind]
        val since = days?.takeIf { it > 0 }?.let { System.currentTimeMillis() - it * DAY_MS } ?: 0L
        val until = System.currentTimeMillis() + FIND_MS
        var seen = 0
        val found = ArrayList<File>()
        // As far as a few seconds and so many files reach: a folder with a whole disk in it is not walked to its end.
        look@ for (root in roots()) {
            for (file in root.walkTopDown().maxDepth(FIND_DEPTH).onEnter { !it.isHidden && !it.name.startsWith(".") && it.name != "node_modules" }) {
                if (++seen > FIND_FILES || System.currentTimeMillis() > until) break@look
                if (!file.isFile || file.isHidden) continue
                if (wanted != null && file.extension.lowercase() !in wanted) continue
                if (since > 0 && file.lastModified() < since) continue
                val name = plain(file.name)
                if (words.all { it in name }) found += file
            }
        }
        if (found.isEmpty()) return@withContext Said("No file with that name is in the Desktop, Documents, Downloads or Pictures folders of the computer.", about = brief(query))
        val newest = found.sortedByDescending { it.lastModified() }.take(FOUND)
        val lines = newest.mapIndexed { i, file ->
            val day = Instant.ofEpochMilli(file.lastModified()).atZone(ZoneId.systemDefault()).toLocalDate()
            "${i + 1}. ${file.name}, in ${file.parentFile?.name.orEmpty()}, changed $day, path: ${file.path}"
        }
        Said("Found ${found.size}" + (if (found.size > newest.size) ", the newest ${newest.size}" else "") + ":\n" + lines.joinToString("\n"), about = brief(query))
    }

    private suspend fun open(path: String): Said = withContext(Dispatchers.IO) {
        val file = runCatching { File(path.trim()).canonicalFile }.getOrNull()?.takeIf { it.exists() } ?: return@withContext no("No such file is on the computer.")
        if (roots().none { file.toPath().startsWith(it.toPath()) }) {
            return@withContext no("Only files in the Desktop, Documents, Downloads and Pictures folders are opened.", file.name)
        }
        // Opening one of these runs it, and the model starts no program that is not in the system's list of them.
        if (file.isFile && (file.extension.lowercase() in RUNS || (Platform.os != Os.WINDOWS && file.extension.isEmpty() && file.canExecute()))) {
            return@withContext no("${file.name} is a program or a script: the assistant does not run those.", file.name)
        }
        if (desk.open(file)) Said("Opened ${file.name} on the computer.", about = file.name) else no("The computer has nothing that opens ${file.name}.", file.name)
    }

    private suspend fun show(which: String): Said = withContext(Dispatchers.IO) {
        val wanted = which.takeIf { it == "photo" || it == "video" }
        // What the phone lists says what each is and when it was taken; without the phone's list, the files themselves do.
        val listed = phone.library.value.orEmpty().filter { wanted == null || (it.type == "video") == (wanted == "video") }
            .sortedByDescending { it.time }.firstNotNullOfOrNull { item -> ledger.fileOf(item)?.takeIf { it.isFile } }
        val file = listed ?: ledger.marks.value.values.map(::File).filter { it.isFile && (wanted == null || it.extension.lowercase() in KINDS.getValue(wanted)) }
            .maxByOrNull { it.lastModified() }
            ?: return@withContext no("Nothing of the glasses has been imported to the computer yet.")
        if (desk.open(file)) Said("Showing ${file.name} on the computer.", about = file.name) else no("The computer has nothing that opens ${file.name}.", file.name)
    }

    private fun bring(): Said {
        val fresh = importer.fresh.value
        if (fresh.isEmpty()) return Said("Nothing new to import: everything the phone lists is already on the computer.")
        importer.add(fresh)
        return Said("Importing ${fresh.size} new photos and videos to the computer now.", about = fresh.size.toString())
    }

    private suspend fun media(action: String, level: Int?): Said = withContext(Dispatchers.IO) {
        fun pressed(key: MediaKey, what: String) =
            if (desk.press(key)) Said("Pressed $what on the computer.") else no("This computer gives Visor no way to press the music keys.")
        fun set(to: Int): Said {
            val wanted = to.coerceIn(0, 100)
            return if (desk.volume(wanted)) Said("The computer's volume is now ${desk.volume() ?: wanted}%.", about = "$wanted%") else no("The computer's volume did not change.")
        }
        when (action) {
            "play_pause" -> pressed(MediaKey.PLAY, "play/pause")
            "next" -> pressed(MediaKey.NEXT, "next")
            "previous" -> pressed(MediaKey.PREVIOUS, "previous")
            "set_volume" -> set(level ?: return@withContext no("Say how loud, from 0 to 100."))
            "volume_up", "volume_down" -> {
                val now = desk.volume() ?: return@withContext no("This computer does not tell Visor its volume.")
                set(now + if (action == "volume_up") VOLUME_STEP else -VOLUME_STEP)
            }
            "mute", "unmute" -> if (desk.mute(action == "mute")) Said(if (action == "mute") "The computer is muted." else "The computer's sound is back on.") else no("The computer's sound did not change.")
            else -> no("No such action: $action.")
        }
    }

    private suspend fun live(on: Boolean): Said {
        if (!on) {
            if (live.state.value !is LiveState.On && live.state.value !is LiveState.Starting) return Said("The live picture was already off.")
            live.stop()
            return Said("The live picture is off.")
        }
        if (live.state.value is LiveState.On) return Said("The live picture is already on.")
        if (!live.served) return no("Visor on the phone is too old for the live picture.")
        val choices = prefs.value.value
        live.start(LiveConfig(LiveQuality(choices.liveQuality), choices.liveRate, choices.liveAudio))
        return when (val state = withTimeoutOrNull(LIVE_MS) { live.state.first { it is LiveState.On || it is LiveState.Ended } }) {
            is LiveState.On -> Said("The glasses' live picture is on, on the computer.")
            is LiveState.Ended -> no(if (state.reason == "not_connected") "The glasses are not connected to the phone." else "The glasses did not start their camera (${state.reason}).")
            else -> Said("Asked for; the glasses are still bringing their camera up.")
        }
    }

    companion object {
        // The kinds of things, each with its switch.
        const val GROUP_OPEN = "open"
        const val GROUP_MEDIA = "media"
        const val GROUP_TEXT = "text"
        const val GROUP_CAPTURES = "captures"
        const val GROUP_LIVE = "live"
        const val GROUP_POWER = "power"

        /** Off until the person switches it on: it hands the model what they copied. */
        const val READ = "read"

        /** The person's automations: each is offered by its own trigger. */
        const val AUTOMATIONS = "automations"
        val GROUPS = listOf(GROUP_OPEN, GROUP_MEDIA, GROUP_TEXT, GROUP_CAPTURES, GROUP_LIVE, GROUP_POWER, READ)

        const val LINK = "computer_open_link"
        const val APP = "computer_open_app"
        const val FIND = "computer_find_files"
        const val FILE = "computer_open_file"
        const val SHOW = "computer_show_capture"
        const val BRING = "computer_import"
        const val MEDIA = "computer_media"
        const val COPY = "computer_copy"
        const val TYPE = "computer_type"
        const val NOTICE = "computer_notify"
        const val LOCK = "computer_lock"
        const val SLEEP = "computer_sleep"
        const val LIVE = "computer_live"
        const val READ_CLIPBOARD = "computer_read_clipboard"
        const val RUN = "computer_run_"

        // Inside the 15 seconds the model waits for a tool.
        private const val ANSWER_MS = 13_000L
        private const val RUN_MS = 11_000L
        private const val LIVE_MS = 10_000L
        private const val SLEEP_AFTER_MS = 1_500L
        private const val PROGRAMS_MS = 10 * 60_000L
        private const val FIND_MS = 4_000L
        private const val FIND_FILES = 60_000
        private const val FIND_DEPTH = 6
        private const val FOUND = 8
        private const val DAY_MS = 24L * 60 * 60 * 1000
        private const val VOLUME_STEP = 10
        private const val TYPED = 2_000
        private const val NOTICE_CHARS = 240
        private const val READ_CHARS = 2_000
        private const val NAME_CHARS = 40
        private const val DONE = 20

        private val NOTHING = JsonObject(mapOf("type" to JsonPrimitive("object")))

        private val KINDS = mapOf(
            "photo" to setOf("jpg", "jpeg", "png", "heic", "heif", "webp", "gif", "dng", "tif", "tiff", "bmp"),
            "video" to setOf("mp4", "mov", "mkv", "webm", "avi", "m4v"),
            "audio" to setOf("mp3", "m4a", "wav", "flac", "ogg", "opus", "aac"),
            "document" to setOf("pdf", "doc", "docx", "odt", "rtf", "txt", "md", "xls", "xlsx", "ods", "csv", "ppt", "pptx", "odp", "pages", "numbers", "key", "epub"),
        )

        // What a system runs when it is opened.
        private val RUNS = setOf(
            "exe", "com", "bat", "cmd", "msi", "msix", "msixbundle", "appx", "appxbundle", "ps1", "psm1", "vbs", "vbe", "js", "jse", "wsf", "wsh", "scr", "pif",
            "cpl", "hta", "jar", "lnk", "url", "reg", "scf", "inf", "dll", "msc", "application", "gadget", "sh", "bash", "zsh", "command", "tool", "app", "pkg",
            "dmg", "workflow", "action", "terminal", "scpt", "desktop", "appimage", "run", "deb", "rpm", "py", "pl", "rb",
        )

        private fun text(help: String) = buildJsonObject {
            put("type", "string")
            put("description", help)
        }

        private fun number(help: String) = buildJsonObject {
            put("type", "integer")
            put("description", help)
        }

        private fun flag(help: String) = buildJsonObject {
            put("type", "boolean")
            put("description", help)
        }

        private fun pick(help: String, vararg of: String) = buildJsonObject {
            put("type", "string")
            put("description", help)
            putJsonArray("enum") { of.forEach { add(JsonPrimitive(it)) } }
        }

        private fun schema(required: List<String>, vararg fields: Pair<String, JsonObject>) = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") { for ((name, field) in fields) put(name, field) }
            if (required.isNotEmpty()) putJsonArray("required") { required.forEach { add(JsonPrimitive(it)) } }
        }

        // A model sends a number as text now and then, and a yes as a word.
        private fun JsonObject.text(name: String): String = (this[name] as? JsonPrimitive)?.takeIf { it !is kotlinx.serialization.json.JsonNull }?.content?.trim().orEmpty()
        private fun JsonObject.number(name: String): Int? = (this[name] as? JsonPrimitive)?.let { it.intOrNull ?: it.content.trim().toDoubleOrNull()?.toInt() }
        private fun JsonObject.flag(name: String): Boolean? = (this[name] as? JsonPrimitive)?.let { it.booleanOrNull ?: it.content.trim().lowercase().let { word -> YES[word] } }
        private val YES = mapOf("true" to true, "yes" to true, "on" to true, "1" to true, "false" to false, "no" to false, "off" to false, "0" to false)

        /** Lower case, no accents, and one space for everything that is not a letter or a digit. */
        internal fun plain(text: String): String =
            Normalizer.normalize(text, Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "").lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

        private fun slug(text: String): String = plain(text).replace(Regex("[^a-z0-9]+"), "_").trim('_')

        /** Enough of a text to know it by in the list of what was done. */
        private fun brief(text: String): String = text.replace(Regex("\\s+"), " ").trim().let { if (it.length > BRIEF) it.take(BRIEF - 1) + "…" else it }
        private const val BRIEF = 32
    }
}
