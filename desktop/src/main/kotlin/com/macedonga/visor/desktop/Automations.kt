package com.macedonga.visor.desktop

import com.macedonga.visor.core.link.LibraryItem
import com.macedonga.visor.core.link.LinkSession
import com.macedonga.visor.core.link.LinkState
import com.macedonga.visor.kit.KitException
import com.macedonga.visor.kit.protocol.ErrorCode
import com.macedonga.visor.kit.protocol.GlassesStatus
import com.macedonga.visor.kit.protocol.Link
import com.macedonga.visor.kit.protocol.LiveConfig
import com.macedonga.visor.kit.protocol.LiveQuality
import com.macedonga.visor.kit.protocol.Methods
import com.macedonga.visor.kit.protocol.PhotoRequest
import com.macedonga.visor.kit.protocol.Topics
import com.macedonga.visor.kit.protocol.VideoKind
import com.macedonga.visor.kit.protocol.VideoRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.awt.Desktop
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import java.io.File
import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpConnectTimeoutException
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.net.http.HttpTimeoutException
import java.nio.file.AccessDeniedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.LineEvent
import kotlin.random.Random

/** What starts an automation. [number] and [text] are what its kind asks for: a percent, minutes, a time of day, a key. */
@Serializable
data class Trigger(val kind: String, val number: Int = 0, val text: String = "", val days: List<Int> = emptyList(), val id: String = fresh())

/** Something that must be true. [key] is a setting's key, or the name of a value such as `trigger.type`. */
@Serializable
data class Condition(val subject: String, val op: String = Auto.IS, val value: String = Auto.YES, val key: String = "", val id: String = fresh())

/** One thing to do. An [Auto.IF] holds its own [conditions] and the steps of each way. */
@Serializable
data class Step(
    val kind: String,
    val fields: Map<String, String> = emptyMap(),
    /** What a failure does: [Auto.STOP], [Auto.CONTINUE] or [Auto.RETRY]. */
    val fail: String = Auto.STOP,
    val off: Boolean = false,
    val all: Boolean = true,
    val conditions: List<Condition> = emptyList(),
    val then: List<Step> = emptyList(),
    val otherwise: List<Step>? = null,
    val id: String = fresh(),
)

/** When any of [triggers] happens and [conditions] hold, do [steps] in order. */
@Serializable
data class Automation(
    val id: String,
    /** Empty for one named after what it does. */
    val name: String = "",
    val on: Boolean = true,
    /** Switched off by Visor because it kept starting itself. */
    val paused: Boolean = false,
    val triggers: List<Trigger> = emptyList(),
    val all: Boolean = true,
    val conditions: List<Condition> = emptyList(),
    val steps: List<Step> = emptyList(),
    /** A start while it runs: [Auto.QUEUE], [Auto.SKIP] or [Auto.RESTART]. */
    val overlap: String = Auto.QUEUE,
    /** At most one start in this many seconds. */
    val cooldown: Int = 0,
    /** Says so on this computer when a run fails. */
    val tell: Boolean = true,
)

private fun fresh(): String = buildString { repeat(6) { append("abcdefghijklmnopqrstuvwxyz0123456789"[Random.nextInt(36)]) } }

/** The names automations are written with. */
object Auto {
    // Triggers.
    const val CONNECTED = "connected"
    const val DISCONNECTED = "disconnected"
    const val BATTERY = "battery"
    const val BATTERY_ABOVE = "battery_above"
    const val CHARGING = "charging"
    const val UNPLUGGED = "unplugged"
    const val WORN = "worn"
    const val TAKEN_OFF = "taken_off"
    const val FOLDED = "folded"
    const val OPENED = "opened"
    const val RECORDING = "recording"
    const val RECORDED = "recorded"
    const val CAPTURED = "captured"
    const val ON_PHONE = "on_phone"
    const val IMPORTED = "imported"
    const val IMPORT_FAILED = "import_failed"
    const val SETTING = "setting"
    const val PAIR = "pair"
    const val PHONE = "phone"
    const val PHONE_LOST = "phone_lost"
    const val DAILY = "daily"
    const val EVERY = "every"
    const val STARTED = "started"
    const val LIVE = "live"
    const val LIVE_ENDED = "live_ended"

    /** The glasses' assistant asks for it, with what the wearer said: the trigger's text tells the model what it does. */
    const val ASSISTANT = "assistant"

    val GLASSES = listOf(
        CAPTURED, ON_PHONE, IMPORTED, IMPORT_FAILED, CONNECTED, DISCONNECTED, WORN, TAKEN_OFF, BATTERY, BATTERY_ABOVE, CHARGING, UNPLUGGED,
        FOLDED, OPENED, RECORDING, RECORDED, SETTING, PAIR, ASSISTANT,
    )
    val COMPUTER = listOf(PHONE, PHONE_LOST, LIVE, LIVE_ENDED, STARTED)
    val TIMES = listOf(DAILY, EVERY)

    /** Not a trigger: who started a run by hand. */
    const val MANUAL = "manual"
    const val TEST = "test"

    // What a condition is about.
    const val LIVE_ON = "live_on"
    const val PHONE_ON = "phone_on"
    const val CLOCK = "clock"
    const val WEEKDAY = "weekday"
    const val VALUE = "value"
    val FLAGS = listOf(CONNECTED, WORN, CHARGING, FOLDED, RECORDING, LIVE_ON, PHONE_ON)
    val SUBJECTS = listOf(CONNECTED, WORN, CHARGING, FOLDED, RECORDING, BATTERY, PAIR, SETTING, CLOCK, WEEKDAY, PHONE_ON, LIVE_ON, VALUE)

    const val IS = "is"
    const val IS_NOT = "is_not"
    const val CONTAINS = "contains"
    const val STARTS = "starts"
    const val ENDS = "ends"
    const val EMPTY = "empty"
    const val BELOW = "below"
    const val ABOVE = "above"
    const val EQUALS = "equals"
    const val BETWEEN = "between"
    const val YES = "yes"
    const val NO = "no"

    fun ops(subject: String): List<String> = when (subject) {
        BATTERY -> listOf(BELOW, ABOVE, EQUALS)
        PAIR, SETTING -> listOf(IS, IS_NOT)
        CLOCK -> listOf(BETWEEN)
        WEEKDAY -> listOf(IS)
        VALUE -> listOf(IS, IS_NOT, CONTAINS, STARTS, ENDS, EMPTY, BELOW, ABOVE)
        else -> listOf(IS)
    }

    // Steps.
    const val PHOTO = "photo"
    const val VIDEO_START = "video_start"
    const val VIDEO_STOP = "video_stop"
    const val IMPORT = "import"
    const val LIVE_START = "live_start"
    const val LIVE_STOP = "live_stop"
    const val LIVE_PHOTO = "live_photo"
    const val SET = "set"
    const val USE = "use"
    const val MOVE = "move"
    const val COPY = "copy"
    const val RENAME = "rename"
    const val LINE = "line"
    const val RUN = "run"
    const val OPEN = "open"
    const val NOTIFY = "notify"
    const val CLIPBOARD = "clipboard"
    const val SOUND = "sound"
    const val WEB = "web"
    const val IF = "if"
    const val WAIT = "wait"
    const val REPLY = "reply"
    const val END = "end"

    val ON_GLASSES = listOf(PHOTO, VIDEO_START, VIDEO_STOP, IMPORT, LIVE_START, LIVE_STOP, LIVE_PHOTO, SET, USE)
    val ON_FILES = listOf(MOVE, COPY, RENAME, LINE)
    val ON_COMPUTER = listOf(RUN, OPEN, NOTIFY, CLIPBOARD, SOUND)
    val ON_WEB = listOf(WEB)
    val FLOW = listOf(IF, WAIT, REPLY, END)

    /** Steps that ask the phone, so they wait for it. */
    val ASKS = setOf(PHOTO, VIDEO_START, VIDEO_STOP, IMPORT, LIVE_START, LIVE_PHOTO, SET, USE)

    const val STOP = "stop"
    const val CONTINUE = "continue"
    const val RETRY = "retry"
    const val QUEUE = "queue"
    const val SKIP = "skip"
    const val RESTART = "restart"

    // A step's own choices.
    const val NEW = "new"
    const val EVENT = "event"
    const val NUMBER = "number"
    const val REPLACE = "replace"
    const val NONE = "none"
    const val JSON = "json"
    const val FORM = "form"
    const val TEXT = "text"
    const val FILE = "file"
    const val MULTIPART = "multipart"
    const val FAILED = "failed"
    const val OK = "ok"

    private val COMMON = listOf("time", "glasses", "battery", "event")

    /** The values a trigger brings, by name. */
    fun gives(kind: String): List<String> = when (kind) {
        IMPORTED -> listOf("file", "name", "folder", "type", "size", "width", "height", "duration", "taken")
        CAPTURED, ON_PHONE -> listOf("id", "type", "taken", "size")
        IMPORT_FAILED -> listOf("id", "reason")
        SETTING -> listOf("key", "label", "value", "before")
        PAIR -> listOf("serial")
        PHONE, PHONE_LOST -> listOf("phone")
        LIVE -> listOf("address")
        ASSISTANT -> listOf("text")
        else -> emptyList()
    } + COMMON

    /** The values a step leaves for the steps after it. */
    fun leaves(kind: String): List<String> = when (kind) {
        PHOTO -> listOf("file", "name", "id", "type")
        IMPORT -> listOf("count", "file")
        LIVE_START -> listOf("address")
        LIVE_PHOTO -> listOf("file", "name")
        SET -> listOf("value")
        MOVE, COPY, RENAME -> listOf("file", "name")
        LINE -> listOf("file")
        RUN -> listOf("output", "last", "code")
        WEB -> listOf("status", "body", "field")
        else -> emptyList()
    }

    /** Values that are a moment, kept as milliseconds and written as a date. */
    val MOMENTS = setOf("time", "taken")
    val DATES = listOf("date", "minute", "day", "stamp")

    /** Never kept on disk: they open something. */
    val SECRET = setOf("address")

    /** Every step, the ones inside an If too, in the order they are numbered. */
    fun flat(steps: List<Step>): List<Step> = steps.flatMap { listOf(it) + flat(it.then) + flat(it.otherwise.orEmpty()) }

    /** `{trigger.file}`, `{k3x9ab.code}`, and a date's form after a colon. */
    val TOKEN = Regex("""\{([a-z0-9]+)\.([a-z_]+)(?::([a-z]+))?}""")
}

/** How one step of a run stands. */
data class Mark(val state: String, val note: String? = null, val ms: Long = 0, val output: String = "") {
    companion object {
        const val RUNNING = "running"
        const val PHONE = "phone"
        const val OK = "ok"
        const val FAILED = "failed"
        const val SKIPPED = "skipped"
    }
}

@Serializable
data class StepRun(val id: String, val state: String, val ms: Long = 0, val error: String? = null, val output: String = "")

/** A run that ended. [by] is the trigger's kind, [Auto.MANUAL] or [Auto.TEST]; [step] the number of the step that broke it. */
@Serializable
data class Run(
    val at: Long,
    val by: String,
    val state: String,
    val ms: Long = 0,
    val error: String? = null,
    val step: Int? = null,
    val steps: List<StepRun> = emptyList(),
    val facts: Map<String, String> = emptyMap(),
) {
    companion object {
        /** The conditions were not true: nothing ran, and nothing is kept. */
        const val UNMET = "unmet"
    }
}

/** Something that happened, kept to try automations with. */
data class Happened(val kind: String, val at: Long, val facts: Map<String, String>)

/**
 * The person's automations, kept in [file], and the watch that runs them. Glasses events are seen while the phone is
 * linked and answering: what the glasses do while it is away is not made up later. A program is started as written,
 * each argument one word, with no shell in between.
 */
class Automations(
    private val file: File,
    private val phone: Phone,
    private val importer: Importer,
    private val prefs: Prefs,
    private val ledger: Ledger,
    private val live: LiveCamera,
    private val liveAddress: () -> String,
    private val scope: CoroutineScope,
    private val log: (String) -> Unit,
) {
    @Serializable
    private data class Kept(val list: List<Automation> = emptyList())

    // As automations were written when each was one event and one action.
    @Serializable
    private data class Old(val event: String? = null, val level: Int = 20, val action: String? = null, val text: String = "")

    @Serializable
    private data class OldKept(val list: List<Old> = emptyList())

    @Serializable
    private data class History(val runs: Map<String, List<Run>> = emptyMap())

    private val history = File(file.absoluteFile.parentFile, "runs.json")

    /** True when there was a file and it could not be read. It is kept beside the new one, as `automations.broken.json`. */
    var unread = false
        private set

    private val _list = MutableStateFlow(read())
    val list: StateFlow<List<Automation>> = _list.asStateFlow()

    private val _runs = MutableStateFlow(
        history.takeIf { it.isFile }?.let { runCatching { Files_.decodeFromString(History.serializer(), it.readText()) }.getOrNull() }?.runs.orEmpty(),
    )

    /** The last runs of each, newest first. */
    val runs: StateFlow<Map<String, List<Run>>> = _runs.asStateFlow()

    private val _running = MutableStateFlow<Set<String>>(emptySet())
    val running: StateFlow<Set<String>> = _running.asStateFlow()

    private val _marks = MutableStateFlow<Map<String, Map<String, Mark>>>(emptyMap())

    /** How each step of the run going on, or of the last one, stands: by automation, then by step. */
    val marks: StateFlow<Map<String, Map<String, Mark>>> = _marks.asStateFlow()

    private val _recent = MutableStateFlow<List<Happened>>(emptyList())

    /** What happened lately, newest first. */
    val recent: StateFlow<List<Happened>> = _recent.asStateFlow()

    // One at a time for each automation: a script meets its files in the order they came.
    private val turns = ConcurrentHashMap<String, Mutex>()
    private val jobs = ConcurrentHashMap<String, Job>()
    private val waiting = ConcurrentHashMap<String, Int>()
    private val started = ConcurrentHashMap<String, Long>()
    private val starts = ConcurrentHashMap<String, ArrayDeque<Long>>()
    private val told = ConcurrentHashMap<String, Long>()

    // What a step of an automation has just caused must not start that automation again.
    private val muted = ConcurrentHashMap<String, Long>()

    private fun read(): List<Automation> {
        val text = file.takeIf { it.isFile }?.let { runCatching { it.readText() }.getOrNull() } ?: return emptyList()
        val now = runCatching { Files_.decodeFromString(Kept.serializer(), text) }.getOrNull()?.list ?: run {
            unread = true
            runCatching { file.copyTo(File(file.absoluteFile.parentFile, "automations.broken.json"), overwrite = true) }
            log("Automations: the file could not be read, kept as automations.broken.json")
            return emptyList()
        }
        val old = runCatching { Files_.decodeFromString(OldKept.serializer(), text) }.getOrNull()?.list.orEmpty()
        return now.mapIndexed { i, one -> old.getOrNull(i)?.takeIf { it.event != null && one.triggers.isEmpty() && one.steps.isEmpty() }?.let { moved(one, it) } ?: one }
    }

    private fun moved(one: Automation, old: Old): Automation {
        val text = OLD_FACT.replace(old.text) { "{trigger.${it.groupValues[1]}}" }
        val step = when (old.action) {
            "run" -> words(text).let { Step(Auto.RUN, mapOf("program" to it.firstOrNull().orEmpty(), "args" to it.drop(1).joinToString("\n"))) }
            "open" -> Step(Auto.OPEN, mapOf("target" to text))
            "notify" -> Step(Auto.NOTIFY, mapOf("text" to text))
            "webhook" -> Step(Auto.WEB, mapOf("method" to "POST", "address" to text, "body" to Auto.JSON))
            else -> Step(Auto.IMPORT)
        }
        return one.copy(triggers = listOf(Trigger(old.event ?: Auto.CAPTURED, old.level)), steps = listOf(step))
    }

    @Synchronized
    fun put(one: Automation, at: Int? = null) {
        _list.update { old ->
            when {
                old.any { it.id == one.id } -> old.map { if (it.id == one.id) one else it }
                at != null -> old.toMutableList().apply { add(at.coerceIn(0, size), one) }
                else -> old + one
            }
        }
        keep()
    }

    @Synchronized
    fun remove(id: String) {
        _list.update { old -> old.filter { it.id != id } }
        jobs.remove(id)?.cancel()
        keep()
    }

    private fun keep() {
        runCatching { save(file, Files_.encodeToString(Kept.serializer(), Kept(_list.value))) }
    }

    fun start() {
        scope.launch {
            importer.saved.collect { (item, saved) -> fire(Auto.IMPORTED, landed(item, saved)) }
        }
        scope.launch {
            var before = importer.missed.value
            importer.missed.collect { now ->
                for (missed in now) if (before.none { it.item.key == missed.item.key }) {
                    fire(Auto.IMPORT_FAILED, mapOf("id" to (missed.item.capture ?: missed.item.key), "reason" to missed.why.name.lowercase()))
                }
                before = now
            }
        }
        scope.launch {
            phone.state.collectLatest { state ->
                val session = (state as? LinkState.Connected)?.session ?: return@collectLatest
                coroutineScope {
                    launch {
                        hears {
                            session.events(Topics.CAPTURES_AVAILABLE, Unit).collect {
                                fire(Auto.CAPTURED, mapOf("id" to it.id, "type" to it.type.id, "taken" to it.time?.toString().orEmpty(), "size" to it.size?.toString().orEmpty()))
                            }
                        }
                    }
                    launch {
                        hears {
                            session.events(Topics.CAPTURES_IMPORTED, Unit).collect {
                                fire(Auto.ON_PHONE, mapOf("id" to it.id, "type" to it.type.id, "taken" to it.time?.toString().orEmpty(), "size" to it.size?.toString().orEmpty()))
                            }
                        }
                    }
                    launch {
                        hears {
                            session.events(Topics.CAPTURES_FAILED, Unit).collect {
                                fire(Auto.IMPORT_FAILED, mapOf("id" to it.id, "reason" to (it.failure.reason ?: it.failure.code.id)))
                            }
                        }
                    }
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
                fun turned(a: Boolean?, b: Boolean?, on: String, off: String) {
                    if (there && a == false && b == true) fire(on)
                    if (there && a == true && b == false) fire(off)
                }
                if (there && was.link != Link.CONNECTED) fire(Auto.CONNECTED)
                if (!there && was.link == Link.CONNECTED) fire(Auto.DISCONNECTED)
                turned(was.worn, now.worn, Auto.WORN, Auto.TAKEN_OFF)
                turned(was.charging, now.charging, Auto.CHARGING, Auto.UNPLUGGED)
                turned(was.folded, now.folded, Auto.FOLDED, Auto.OPENED)
                turned(was.recording, now.recording, Auto.RECORDING, Auto.RECORDED)
                val old = was.battery
                val new = now.battery
                if (there && old != null && new != null && new < old) fire(Auto.BATTERY) { new <= it.number && old > it.number }
                if (there && old != null && new != null && new > old) fire(Auto.BATTERY_ABOVE) { new >= it.number && old < it.number }
            }
        }
        scope.launch {
            var before = phone.settings.value
            var serial = phone.status.value?.serial
            phone.settings.collect { now ->
                val was = before
                before = now
                val pair = phone.status.value?.serial
                if (pair != serial) {
                    serial = pair
                    return@collect
                }
                for ((key, one) in now) {
                    val old = was[key] ?: continue
                    if (one.pending || old.value == one.value) continue
                    fire(Auto.SETTING, mapOf("key" to key, "label" to (one.label ?: key), "value" to one.value.orEmpty(), "before" to old.value.orEmpty())) {
                        it.text.isEmpty() || it.text == key
                    }
                }
            }
        }
        scope.launch {
            var before = phone.pairs.value.firstOrNull { it.active }?.serial
            phone.pairs.collect { pairs ->
                val now = pairs.firstOrNull { it.active }?.serial
                if (now != null && before != null && now != before) fire(Auto.PAIR, mapOf("serial" to now))
                if (now != null) before = now
            }
        }
        scope.launch {
            var before = phone.state.value is LinkState.Connected
            phone.state.drop(1).collect { state ->
                val now = state is LinkState.Connected
                if (now != before) fire(if (now) Auto.PHONE else Auto.PHONE_LOST, mapOf("phone" to named(state)))
                before = now
            }
        }
        scope.launch {
            var before = live.state.value is LiveState.On
            live.state.drop(1).collect { state ->
                val now = state is LiveState.On
                if (now && !before) fire(Auto.LIVE, mapOf("address" to liveAddress()))
                if (!now && before) fire(Auto.LIVE_ENDED)
                before = now
            }
        }
        scope.launch {
            // The clock: a time of day once in its minute, and every so many minutes counted from when Visor started.
            val last = HashMap<String, Long>()
            val since = System.currentTimeMillis()
            while (true) {
                delay(CLOCK_MS)
                val now = LocalDateTime.now()
                val minute = now.toLocalDate().toEpochDay() * 1440 + now.hour * 60 + now.minute
                val at = "%02d:%02d".format(now.hour, now.minute)
                fire(Auto.DAILY) { it.text == at && (it.days.isEmpty() || now.dayOfWeek.value in it.days) && last.put(it.id, minute) != minute }
                val ms = System.currentTimeMillis()
                fire(Auto.EVERY) {
                    val every = it.number.coerceAtLeast(1) * 60_000L
                    val due = ms - (last[it.id] ?: since) >= every
                    if (due) last[it.id] = ms
                    due
                }
            }
        }
        fire(Auto.STARTED)
    }

    // A phone that does not say: the other events still come.
    private suspend fun hears(listen: suspend () -> Unit) {
        try {
            listen()
        } catch (e: KitException) {
        } catch (e: IOException) {
        }
    }

    private fun named(state: LinkState): String = when (state) {
        is LinkState.Connected -> state.phone.name
        is LinkState.Searching -> state.phone.name
        is LinkState.Refused -> state.phone.name
        LinkState.Unlinked -> ""
    }

    private fun landed(item: LibraryItem, saved: File) = mapOf(
        "file" to saved.path, "name" to saved.name, "folder" to saved.parent.orEmpty(), "type" to item.type, "size" to item.size.toString(),
        "width" to item.width.toString(), "height" to item.height.toString(), "duration" to (item.durationMs / 1000).toString(), "taken" to item.time.toString(),
    )

    private fun fire(kind: String, facts: Map<String, String> = emptyMap(), only: (Trigger) -> Boolean = { true }) {
        val all = common(kind) + facts
        var heard = false
        for (one in _list.value) {
            if (!one.on) continue
            if (one.triggers.none { it.kind == kind && only(it) }) continue
            heard = true
            if ((muted["${one.id}|$kind"] ?: 0) > System.currentTimeMillis()) continue
            begin(one, kind, all)
        }
        // Kept to try with, when it is of a kind somebody waits for or it brings something to work on.
        if (heard || kind in KEPT) _recent.update { (listOf(Happened(kind, System.currentTimeMillis(), all)) + it).take(RECENT) }
    }

    private fun common(kind: String): Map<String, String> {
        val status = phone.status.value
        return mapOf(
            "event" to kind,
            "time" to System.currentTimeMillis().toString(),
            "glasses" to (status?.name ?: status?.model).orEmpty(),
            "battery" to status?.battery?.toString().orEmpty(),
        )
    }

    /** Values to try [kind] with when it has not happened: the newest file that came over, if any. */
    fun sample(kind: String): Map<String, String> {
        val newest = ledger.marks.value.values.lastOrNull()?.let(::File)?.takeIf { it.isFile } ?: File(prefs.folder, "photo.jpg")
        val now = System.currentTimeMillis().toString()
        return common(kind) + when (kind) {
            Auto.IMPORTED -> mapOf(
                "file" to newest.path, "name" to newest.name, "folder" to newest.parent.orEmpty(), "type" to "photo", "size" to newest.length().toString(),
                "width" to "3024", "height" to "4032", "duration" to "0", "taken" to now,
            )
            Auto.CAPTURED, Auto.ON_PHONE -> mapOf("id" to "sample", "type" to "photo", "taken" to now, "size" to "2400000")
            Auto.IMPORT_FAILED -> mapOf("id" to "sample", "reason" to "glasses")
            Auto.SETTING -> phone.settings.value.values.firstOrNull().let {
                mapOf("key" to it?.key.orEmpty(), "label" to (it?.label ?: it?.key).orEmpty(), "value" to it?.value.orEmpty(), "before" to it?.value.orEmpty())
            }
            Auto.PAIR -> mapOf("serial" to phone.status.value?.serial.orEmpty())
            Auto.PHONE, Auto.PHONE_LOST -> mapOf("phone" to named(phone.state.value))
            Auto.LIVE -> mapOf("address" to liveAddress())
            Auto.ASSISTANT -> mapOf("text" to "")
            else -> emptyMap()
        }
    }

    /** Starts [one] for [kind] as an event would: after its limits, in its turn. */
    fun begin(one: Automation, kind: String, facts: Map<String, String> = sample(one.triggers.firstOrNull()?.kind ?: kind)) {
        val now = System.currentTimeMillis()
        val by = kind != Auto.MANUAL
        if (by && one.cooldown > 0 && now - (started[one.id] ?: 0) < one.cooldown * 1000L) return
        if (by) {
            // One that starts itself over and over is stopped before it fills the disk or the glasses.
            val times = starts.getOrPut(one.id) { ArrayDeque() }
            synchronized(times) {
                times.addLast(now)
                while (times.isNotEmpty() && now - times.first() > GUARD_MS) times.removeFirst()
                if (times.size > GUARD) {
                    times.clear()
                    pause(one)
                    return
                }
            }
        }
        val busy = one.id in _running.value || (waiting[one.id] ?: 0) > 0
        when (one.overlap) {
            Auto.SKIP -> if (busy) return record(one.id, Run(now, kind, Mark.SKIPPED, error = T.autoBusySkipped))
            Auto.RESTART -> jobs[one.id]?.cancel()
            else -> if ((waiting[one.id] ?: 0) >= QUEUED) return record(one.id, Run(now, kind, Mark.SKIPPED, error = T.autoQueueFull))
        }
        started[one.id] = now
        waiting.merge(one.id, 1, Int::plus)
        jobs[one.id] = scope.launch {
            try {
                turns.getOrPut(one.id) { Mutex() }.withLock {
                    // Running before it stops waiting: between the two, a second event would find it idle.
                    _running.update { it + one.id }
                    waiting.merge(one.id, -1, Int::plus)
                    try {
                        go(one, kind, facts, force = !by)
                    } finally {
                        _running.update { it - one.id }
                    }
                }
            } catch (e: CancellationException) {
                waiting[one.id] = 0
                throw e
            }
        }
    }

    private fun pause(one: Automation) {
        put(one.copy(on = false, paused = true))
        jobs[one.id]?.cancel()
        log("Automations: ${one.id} paused, it kept starting")
        Platform.notify(T.autoPausedTold.fill(title(one)))
    }

    /**
     * Runs [one] now with [facts], whatever its switch says, and answers when it ended. With [force] its conditions are
     * not asked; without, a run whose conditions are not true ends as [Run.UNMET].
     */
    suspend fun test(one: Automation, facts: Map<String, String>, force: Boolean = false): Run =
        turns.getOrPut(one.id) { Mutex() }.withLock { go(one, Auto.TEST, facts, force) }

    /**
     * The glasses' assistant asks for [one] with what the wearer said: the run, in its turn, and what it answers the
     * assistant with when a step says so.
     */
    suspend fun asked(one: Automation, text: String): Pair<Run, String?> = turns.getOrPut(one.id) { Mutex() }.withLock {
        val run = go(one, Auto.ASSISTANT, common(Auto.ASSISTANT) + ("text" to text), force = false)
        run to left[one.id]?.get(Auto.REPLY)?.takeIf { run.state != Run.UNMET }
    }

    /** Runs the one step [step] of [one], with [facts] and what the last run's steps left. */
    suspend fun testStep(one: Automation, step: Step, facts: Map<String, String>): Mark = turns.getOrPut(one.id) { Mutex() }.withLock {
        val going = Going(one, HashMap(left[one.id].orEmpty()).apply { for ((name, value) in facts) put("trigger.$name", value) })
        _running.update { it + one.id }
        try {
            try {
                walk(listOf(step.copy(off = false, fail = Auto.STOP)), going, alone = true)
            } catch (e: Broke) {
            } catch (e: Ended) {
            }
            left[one.id] = going.values
            _marks.value[one.id]?.get(step.id) ?: Mark(Mark.SKIPPED)
        } finally {
            _running.update { it - one.id }
        }
    }

    // What the last run of each left, for a step tried alone.
    private val left = ConcurrentHashMap<String, Map<String, String>>()

    /** The values the steps of [id]'s last run left, by `step.name`. */
    fun left(id: String): Map<String, String> = left[id].orEmpty().filterKeys { !it.startsWith("trigger.") && it != Auto.REPLY }

    private class Going(val one: Automation, val values: MutableMap<String, String>) {
        val numbers: Map<String, Int> = Auto.flat(one.steps).withIndex().associate { (i, step) -> step.id to i + 1 }
        val done = ArrayList<StepRun>()
    }

    private class Broke(val step: Int, val why: String) : Exception(why)
    private class Ended(val ok: Boolean) : Exception()
    private class Problem(message: String, val output: String = "") : Exception(message)
    private class Done(val leaves: Map<String, String> = emptyMap(), val output: String = "")

    private suspend fun go(one: Automation, by: String, facts: Map<String, String>, force: Boolean): Run {
        val at = System.currentTimeMillis()
        val going = Going(one, HashMap<String, String>().apply { for ((name, value) in facts) put("trigger.$name", value) })
        if (!force && !holds(one.all, one.conditions, going.values)) return Run(at, by, Run.UNMET)
        _running.update { it + one.id }
        _marks.update { it + (one.id to emptyMap()) }
        var error: String? = null
        var step: Int? = null
        try {
            walk(one.steps, going)
        } catch (e: Broke) {
            error = e.why
            step = e.step
        } catch (e: Ended) {
            if (!e.ok) error = T.autoEndedFailed
        } finally {
            _running.update { it - one.id }
        }
        left[one.id] = going.values
        val run = Run(at, by, if (error == null) Mark.OK else Mark.FAILED, System.currentTimeMillis() - at, error, step, going.done, facts.filterKeys { it !in Auto.SECRET })
        record(one.id, run)
        if (error == null) log("Automations: ${one.id} by $by ran in ${run.ms} ms")
        if (error != null) {
            // Never a program's words or an address: they may hold a key.
            log("Automations: ${one.id} by $by failed" + (step?.let { " at step $it" } ?: "") + ": $error")
            if (one.tell && by != Auto.TEST && at - (told[one.id] ?: 0) > TOLD_MS) {
                told[one.id] = at
                Platform.notify(T.autoFailedTold.fill(title(one), error))
            }
        }
        return run
    }

    private fun record(id: String, run: Run) {
        _runs.update { it + (id to (listOf(run) + it[id].orEmpty()).take(RUNS)) }
        // Runs of automations that are gone go with them.
        val known = _list.value.mapTo(HashSet()) { it.id }
        runCatching { save(history, Files_.encodeToString(History.serializer(), History(_runs.value.filterKeys { it in known }))) }
            .onFailure { log("Automations: the runs were not written: ${it.javaClass.simpleName}") }
    }

    private fun mark(going: Going, step: Step, mark: Mark) = _marks.update { it + (going.one.id to (it[going.one.id].orEmpty() + (step.id to mark))) }

    private suspend fun walk(steps: List<Step>, going: Going, alone: Boolean = false) {
        for (step in steps) {
            if (step.off) {
                skip(listOf(step), going)
                continue
            }
            val number = going.numbers[step.id] ?: 0
            val since = System.currentTimeMillis()
            mark(going, step, Mark(Mark.RUNNING))
            var why: String? = null
            var said = ""
            var done: Done? = null
            val tries = if (step.fail == Auto.RETRY) RETRIES.size + 1 else 1
            for (n in 0 until tries) {
                try {
                    done = act(step, going)
                    why = null
                    break
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Ended) {
                    mark(going, step, Mark(Mark.OK, ms = System.currentTimeMillis() - since))
                    going.done += StepRun(step.id, Mark.OK, System.currentTimeMillis() - since)
                    throw e
                } catch (e: Problem) {
                    why = e.message
                    said = e.output
                } catch (e: KitException) {
                    why = words(e)
                } catch (e: Exception) {
                    why = e.message?.lineSequence()?.firstOrNull()?.take(120) ?: e.javaClass.simpleName
                }
                if (n < tries - 1) delay(RETRIES[n])
            }
            val ms = System.currentTimeMillis() - since
            if (why != null) {
                mark(going, step, Mark(Mark.FAILED, why, ms, said))
                going.done += StepRun(step.id, Mark.FAILED, ms, why, said.takeLast(KEPT_OUTPUT))
                if (step.fail == Auto.CONTINUE) continue
                throw Broke(number, why)
            }
            for ((name, value) in done!!.leaves) going.values["${step.id}.$name"] = value
            mark(going, step, Mark(Mark.OK, ms = ms, output = done.output))
            going.done += StepRun(step.id, Mark.OK, ms, output = done.output.takeLast(KEPT_OUTPUT))
            if (step.kind == Auto.IF && !alone) {
                val then = done.leaves["then"] == Auto.YES
                skip(if (then) step.otherwise.orEmpty() else step.then, going)
                walk(if (then) step.then else step.otherwise.orEmpty(), going)
            }
        }
    }

    private fun skip(steps: List<Step>, going: Going) {
        for (step in Auto.flat(steps)) {
            mark(going, step, Mark(Mark.SKIPPED))
            going.done += StepRun(step.id, Mark.SKIPPED)
        }
    }

    private fun words(e: KitException): String = when (e.code) {
        ErrorCode.NOT_CONNECTED -> T.glassesAway
        ErrorCode.BUSY -> T.autoGlassesBusy
        ErrorCode.TIMEOUT -> T.liveNoAnswer
        ErrorCode.UNSUPPORTED, ErrorCode.UNKNOWN_METHOD -> T.updatePhone
        ErrorCode.SCOPE_DENIED, ErrorCode.REFUSED -> T.autoPhoneRefused
        else -> e.reason ?: e.message?.lineSequence()?.firstOrNull()?.take(120) ?: e.code.id
    }

    // --- Conditions ---

    private fun holds(all: Boolean, conditions: List<Condition>, values: Map<String, String>): Boolean {
        if (conditions.isEmpty()) return true
        return if (all) conditions.all { holds(it, values) == true } else conditions.any { holds(it, values) == true }
    }

    /** Whether [condition] is true now, with [values] for what a run would know. Null when there is nothing to tell by. */
    fun holds(condition: Condition, values: Map<String, String>): Boolean? {
        val status = phone.status.value
        val there = phone.state.value is LinkState.Connected
        fun flag(now: Boolean?) = now?.let { it == (condition.value == Auto.YES) }
        fun text(now: String?) = now?.let { if (condition.op == Auto.IS_NOT) it != condition.value else it == condition.value }
        return when (condition.subject) {
            Auto.CONNECTED -> flag(there && status?.link == Link.CONNECTED)
            Auto.WORN -> flag(status?.worn)
            Auto.CHARGING -> flag(status?.charging)
            Auto.FOLDED -> flag(status?.folded)
            Auto.RECORDING -> flag(status?.recording)
            Auto.BATTERY -> compare(status?.battery?.toString(), condition.op, condition.value)
            Auto.PAIR -> text(status?.serial)
            Auto.SETTING -> phone.settings.value[condition.key]?.value?.let { now ->
                val same = now == condition.value || (now.toDoubleOrNull()?.let { it == condition.value.toDoubleOrNull() } ?: false)
                if (condition.op == Auto.IS_NOT) !same else same
            }
            Auto.PHONE_ON -> flag(there)
            Auto.LIVE_ON -> flag(live.state.value.let { it is LiveState.On || it is LiveState.Starting })
            Auto.CLOCK -> {
                val from = time(condition.value.substringBefore('-')) ?: return null
                val to = time(condition.value.substringAfter('-', "")) ?: return null
                val now = LocalTime.now().withSecond(0).withNano(0)
                // A span over midnight is true late and early.
                if (from <= to) now in from..to else now >= from || now <= to
            }
            Auto.WEEKDAY -> LocalDateTime.now().dayOfWeek.value.toString() in condition.value.split(',')
            Auto.VALUE -> if (condition.key.isEmpty()) null else if (condition.key !in values && condition.op != Auto.EMPTY) null else compare(values[condition.key], condition.op, condition.value)
            else -> null
        }
    }

    private fun compare(now: String?, op: String, wanted: String): Boolean? {
        val a = now.orEmpty()
        return when (op) {
            Auto.IS -> a.equals(wanted, ignoreCase = true)
            Auto.IS_NOT -> !a.equals(wanted, ignoreCase = true)
            Auto.CONTAINS -> a.contains(wanted, ignoreCase = true)
            Auto.STARTS -> a.startsWith(wanted, ignoreCase = true)
            Auto.ENDS -> a.endsWith(wanted, ignoreCase = true)
            Auto.EMPTY -> a.isBlank()
            Auto.BELOW -> (a.toDoubleOrNull() ?: return null) < (wanted.toDoubleOrNull() ?: return null)
            Auto.ABOVE -> (a.toDoubleOrNull() ?: return null) > (wanted.toDoubleOrNull() ?: return null)
            Auto.EQUALS -> (a.toDoubleOrNull() ?: return null) == (wanted.toDoubleOrNull() ?: return null)
            else -> null
        }
    }

    // --- Steps ---

    private fun mute(going: Going, ms: Long, vararg kinds: String) {
        for (kind in kinds) muted["${going.one.id}|$kind"] = System.currentTimeMillis() + ms + MUTE_MS
    }

    private suspend fun session(step: Step, going: Going): LinkSession {
        (phone.state.value as? LinkState.Connected)?.let { return it.session }
        mark(going, step, Mark(Mark.PHONE))
        val state = withTimeoutOrNull(PHONE_MS) { phone.state.first { it is LinkState.Connected } } ?: throw Problem(T.autoPhoneAway)
        mark(going, step, Mark(Mark.RUNNING))
        return (state as LinkState.Connected).session
    }

    private suspend fun act(step: Step, going: Going): Done {
        fun field(name: String, otherwise: String = "") = step.fields[name]?.takeIf { it.isNotEmpty() } ?: otherwise
        fun filled(name: String, otherwise: String = "", clean: (String) -> String = { it }) = fill(field(name, otherwise), going.values, clean)
        return when (step.kind) {
            Auto.IF -> Done(mapOf("then" to if (holds(step.all, step.conditions, going.values)) Auto.YES else Auto.NO))
            Auto.WAIT -> {
                delay(((filled("seconds", "5").replace(',', '.').toDoubleOrNull() ?: 5.0).coerceIn(0.0, 86_400.0) * 1000).toLong())
                Done()
            }
            Auto.REPLY -> {
                going.values[Auto.REPLY] = filled("text")
                Done()
            }
            Auto.END -> throw Ended(field("as", Auto.OK) != Auto.FAILED)
            Auto.PHOTO -> photo(step, going, field("bring", Auto.YES) != Auto.NO)
            Auto.VIDEO_START -> {
                mute(going, 0, Auto.RECORDING)
                session(step, going).call(Methods.CAMERA_VIDEO_START, VideoRequest(VideoKind(field("kind", VideoKind.VIDEO.id))))
                Done()
            }
            Auto.VIDEO_STOP -> {
                mute(going, 0, Auto.RECORDED, Auto.CAPTURED)
                session(step, going).call(Methods.CAMERA_VIDEO_STOP)
                Done()
            }
            Auto.IMPORT -> bring(step, going, field("what", Auto.NEW))
            Auto.LIVE_START -> {
                session(step, going)
                if (!live.served) throw Problem(T.updatePhone)
                mute(going, LIVE_MS, Auto.LIVE)
                val choices = prefs.value.value
                live.start(LiveConfig(LiveQuality(choices.liveQuality), choices.liveRate, choices.liveAudio))
                when (val state = withTimeoutOrNull(LIVE_MS) { live.state.first { it is LiveState.On || it is LiveState.Ended || it is LiveState.Off } }) {
                    is LiveState.On -> Done(mapOf("address" to liveAddress()))
                    is LiveState.Ended -> throw Problem(if (state.reason == "not_connected") T.glassesAway else T.liveNotStarted)
                    else -> throw Problem(T.liveNoAnswer)
                }
            }
            Auto.LIVE_STOP -> {
                mute(going, 0, Auto.LIVE_ENDED)
                live.stop()
                Done()
            }
            Auto.LIVE_PHOTO -> {
                if (live.state.value !is LiveState.On) throw Problem(T.autoNoLive)
                val photo = session(step, going).call(Methods.CAMERA_LIVE_PHOTO, PHOTO_MS)
                val bytes = photo.data?.let { runCatching { Base64.getDecoder().decode(it) }.getOrNull() } ?: throw Problem(T.autoNoPhoto)
                withContext(Dispatchers.IO) {
                    val folder = prefs.folder.apply { mkdirs() }
                    val file = free(File(folder, "Live ${STAMP.format(LocalDateTime.now())}." + if ("jpeg" in photo.mime) "jpg" else "heic"))
                    file.writeBytes(bytes)
                    Done(mapOf("file" to file.path, "name" to file.name))
                }
            }
            Auto.SET -> {
                session(step, going)
                val key = field("key").ifEmpty { throw Problem(T.autoNoSetting) }
                val value = filled("value")
                mute(going, SET_MS, Auto.SETTING)
                if (!phone.set(key, value)) throw Problem(T.notSaved)
                Done(mapOf("value" to (phone.settings.value[key]?.value ?: value)))
            }
            Auto.USE -> {
                session(step, going)
                mute(going, USE_MS, Auto.PAIR, Auto.CONNECTED, Auto.DISCONNECTED)
                if (!phone.use(field("serial"))) throw Problem(T.glassesAway)
                Done()
            }
            Auto.MOVE, Auto.COPY, Auto.RENAME -> withContext(Dispatchers.IO) {
                place(step.kind, filled("file", "{trigger.file}"), filled("folder"), filled("name", clean = ::safe), field("exists", Auto.NUMBER), field("make", Auto.YES) != Auto.NO)
            }
            Auto.LINE -> withContext(Dispatchers.IO) {
                val file = File(filled("file").ifBlank { throw Problem(T.autoNoFile) })
                try {
                    file.absoluteFile.parentFile?.mkdirs()
                    file.appendText(filled("text") + System.lineSeparator())
                } catch (e: IOException) {
                    throw Problem(T.autoDenied.fill(file.absoluteFile.parentFile?.name.orEmpty()))
                }
                Done(mapOf("file" to file.path))
            }
            Auto.RUN -> program(
                filled("program").trim(), field("args").lines().filter { it.isNotBlank() }.map { fill(it.trim(), going.values) },
                (field("timeout", "60").toLongOrNull() ?: 60).coerceIn(1, 3_600), going.values,
            )
            Auto.OPEN -> withContext(Dispatchers.IO) {
                val target = filled("target", "{trigger.file}").trim().ifEmpty { throw Problem(T.autoNoFile) }
                if (ADDRESS.containsMatchIn(target)) Desktop.getDesktop().browse(URI(target)) else Desktop.getDesktop().open(File(target).takeIf { it.exists() } ?: throw Problem(T.autoNoFile))
                Done()
            }
            Auto.NOTIFY -> {
                Platform.notify(filled("text").ifBlank { title(going.one) })
                Done()
            }
            Auto.CLIPBOARD -> withContext(Dispatchers.IO) {
                Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(filled("text")), null)
                Done()
            }
            Auto.SOUND -> withContext(Dispatchers.IO) {
                val file = filled("file").trim()
                if (file.isEmpty()) Toolkit.getDefaultToolkit().beep() else try {
                    val clip = AudioSystem.getClip()
                    clip.addLineListener { if (it.type == LineEvent.Type.STOP) clip.close() }
                    clip.open(AudioSystem.getAudioInputStream(File(file)))
                    clip.start()
                } catch (e: Exception) {
                    throw Problem(T.autoNoSound)
                }
                Done()
            }
            Auto.WEB -> web(step, going)
            else -> throw Problem(step.kind)
        }
    }

    private suspend fun photo(step: Step, going: Going, bring: Boolean): Done = coroutineScope {
        val session = session(step, going)
        val since = System.currentTimeMillis()
        mute(going, PHOTO_MS + BRING_MS, Auto.CAPTURED, Auto.ON_PHONE, Auto.IMPORTED)
        // Listening from before the photo: with importing left to Visor, the file may land before the phone answers.
        val seen = java.util.concurrent.ConcurrentLinkedQueue<Pair<LibraryItem, File>>()
        val watch = launch(start = CoroutineStart.UNDISPATCHED) { importer.saved.collect { seen += it } }
        try {
            val capture = session.call(Methods.CAMERA_PHOTO, PhotoRequest(import = bring), PHOTO_MS)
            val leaves = mutableMapOf("id" to capture.id, "type" to capture.type.id)
            if (bring) {
                // The item this capture became: by its handle while the phone still says it, else the newest one taken since.
                fun mine(item: LibraryItem) = item.capture == capture.id || (item.type != LibraryItem.VIDEO && item.time >= since - CLOCK_SLACK_MS)
                var looked = 0L
                val file = until(BRING_MS) {
                    val item = phone.library.value.orEmpty().filter(::mine).maxByOrNull { it.time }
                    val here = seen.firstOrNull { mine(it.first) }?.second ?: item?.let(ledger::fileOf)?.takeIf { it.isFile }
                    if (here == null && item != null) importer.add(listOf(item))
                    if (here == null && item == null && System.currentTimeMillis() - looked > LOOK_MS) {
                        looked = System.currentTimeMillis()
                        phone.refresh()
                    }
                    here
                } ?: throw Problem(T.autoNotBrought)
                leaves["file"] = file.path
                leaves["name"] = file.name
            }
            mute(going, 0, Auto.CAPTURED, Auto.ON_PHONE, Auto.IMPORTED)
            Done(leaves)
        } finally {
            watch.cancel()
        }
    }

    private suspend fun bring(step: Step, going: Going, what: String): Done {
        session(step, going)
        mute(going, IMPORT_MS, Auto.IMPORTED, Auto.ON_PHONE)
        val items = if (what == Auto.EVENT) {
            val id = going.values["trigger.id"].orEmpty()
            // The glasses' new capture shows in the phone's list a moment after it is said.
            val item = until(LIVE_MS, LOOK_MS) {
                phone.library.value.orEmpty().firstOrNull { it.capture == id } ?: null.also { phone.refresh() }
            } ?: throw Problem(T.autoNothingToImport)
            listOf(item)
        } else importer.fresh.value
        if (items.isEmpty()) return Done(mapOf("count" to "0", "file" to ""))
        importer.add(items)
        // Each one either lands or is given up by the importer.
        until(IMPORT_MS) { Unit.takeIf { items.all { ledger.has(it) || importer.missed.value.any { missed -> missed.item.key == it.key } } } } ?: throw Problem(T.autoImportLong)
        mute(going, 0, Auto.IMPORTED, Auto.ON_PHONE)
        val landed = items.filter { ledger.has(it) }
        if (landed.isEmpty()) throw Problem(T.autoImportFailed)
        return Done(mapOf("count" to landed.size.toString(), "file" to landed.firstNotNullOfOrNull { ledger.fileOf(it)?.path }.orEmpty()))
    }

    private suspend fun <T : Any> until(limit: Long, every: Long = POLL_MS, look: suspend () -> T?): T? = withTimeoutOrNull(limit) {
        var found = look()
        while (found == null) {
            delay(every)
            found = look()
        }
        found
    }

    private fun place(kind: String, from: String, into: String, named: String, exists: String, make: Boolean): Done {
        val source = File(from.trim()).takeIf { from.isNotBlank() && it.isFile } ?: throw Problem(T.autoNoFile)
        val folder = if (kind == Auto.RENAME || into.isBlank()) source.absoluteFile.parentFile else File(into.trim())
        var name = named.trim().ifEmpty { source.name }
        // A new name keeps the file's kind unless it says another.
        if ('.' !in name && source.extension.isNotEmpty()) name += "." + source.extension
        try {
            if (!folder.isDirectory && !(make && folder.mkdirs())) throw Problem(T.autoNoFolder)
            var target = File(folder, name)
            if (target.absoluteFile == source.absoluteFile) return Done(mapOf("file" to source.path, "name" to source.name))
            if (target.exists()) when (exists) {
                Auto.REPLACE -> Unit
                Auto.SKIP -> return Done(mapOf("file" to source.path, "name" to source.name))
                else -> target = free(target)
            }
            if (kind == Auto.COPY) Files.copy(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING) else {
                Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
                // The gallery follows the file to where it went.
                ledger.moved(source, target)
            }
            return Done(mapOf("file" to target.path, "name" to target.name))
        } catch (e: AccessDeniedException) {
            throw Problem(T.autoDenied.fill(folder.name))
        } catch (e: IOException) {
            throw Problem(T.autoDenied.fill(folder.name))
        }
    }

    private fun free(wanted: File): File {
        var file = wanted
        var n = 2
        while (file.exists()) {
            file = File(wanted.parentFile, "${wanted.nameWithoutExtension} ($n)" + wanted.extension.let { if (it.isEmpty()) "" else ".$it" })
            n++
        }
        return file
    }

    private suspend fun program(name: String, args: List<String>, seconds: Long, values: Map<String, String>): Done = withContext(Dispatchers.IO) {
        if (name.isEmpty()) throw Problem(T.autoNoProgram)
        val process = try {
            ProcessBuilder(listOf(name) + args).redirectErrorStream(true).apply {
                // For a script that would rather read them than be handed them.
                for ((key, value) in values) if (key.startsWith("trigger.")) environment()["VISOR_" + key.substringAfter('.').uppercase()] = value
                directory(File(System.getProperty("user.home")))
            }.start()
        } catch (e: IOException) {
            // Said in the person's words: the system's own line names folders nobody asked about.
            throw Problem(T.autoNoProgram)
        }
        process.outputStream.close()
        // What it said, the end of it: enough to see why it failed.
        val said = StringBuffer()
        val reader = Thread {
            runCatching {
                process.inputStream.bufferedReader().use { reader ->
                    val buffer = CharArray(2048)
                    while (true) {
                        val n = reader.read(buffer)
                        if (n < 0) break
                        said.append(buffer, 0, n)
                        if (said.length > KEEP * 2) said.delete(0, said.length - KEEP)
                    }
                }
            }
        }.apply { isDaemon = true; start() }
        val since = System.nanoTime()
        try {
            while (!process.waitFor(100, TimeUnit.MILLISECONDS)) {
                ensureActive()
                if ((System.nanoTime() - since) / 1_000_000_000 >= seconds) throw Problem(T.autoStopped.fill(seconds.toInt()), said.toString().takeLast(KEEP).trim())
            }
        } finally {
            if (process.isAlive) {
                // With what it started: a script that is stopped must not leave its children running.
                process.descendants().forEach { it.destroyForcibly() }
                process.destroyForcibly()
            }
        }
        reader.join(500)
        val output = said.toString().takeLast(KEEP).trim()
        val code = process.exitValue()
        if (code != 0) throw Problem(T.autoExit.fill(code), output)
        Done(mapOf("code" to "0", "output" to output, "last" to output.lineSequence().lastOrNull { it.isNotBlank() }.orEmpty().trim()), output)
    }

    private suspend fun web(step: Step, going: Going): Done = withContext(Dispatchers.IO) {
        fun field(name: String, otherwise: String = "") = step.fields[name]?.takeIf { it.isNotEmpty() } ?: otherwise
        val uri = runCatching { URI(fill(field("address"), going.values).trim()) }.getOrNull()?.takeIf { (it.scheme == "http" || it.scheme == "https") && it.host != null }
            ?: throw Problem(T.autoNoAddress)
        val seconds = (field("timeout", "20").toLongOrNull() ?: 20).coerceIn(1, 600)
        val request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(seconds)).header("User-Agent", "Visor")
        var type: String? = null
        val file by lazy { File(fill(field("file", "{trigger.file}"), going.values).trim()).takeIf { it.isFile } ?: throw Problem(T.autoNoFile) }
        val body: HttpRequest.BodyPublisher = when (field("body", Auto.NONE)) {
            Auto.JSON -> {
                type = "application/json"
                // Empty, it is everything the event knows.
                val text = field("content").ifBlank { JsonObject(going.values.filterKeys { it.startsWith("trigger.") }.map { (name, value) -> name.substringAfter('.') to JsonPrimitive(value) }.toMap()).toString() }
                HttpRequest.BodyPublishers.ofString(fill(text, going.values) { JsonPrimitive(it).toString().drop(1).dropLast(1) })
            }
            Auto.FORM -> {
                type = "application/x-www-form-urlencoded"
                HttpRequest.BodyPublishers.ofString(pairs(field("content")).joinToString("&") { (name, value) -> enc(name) + "=" + enc(fill(value, going.values)) })
            }
            Auto.TEXT -> {
                type = "text/plain; charset=utf-8"
                HttpRequest.BodyPublishers.ofString(fill(field("content"), going.values))
            }
            Auto.FILE -> {
                type = Files.probeContentType(file.toPath()) ?: "application/octet-stream"
                HttpRequest.BodyPublishers.ofFile(file.toPath())
            }
            Auto.MULTIPART -> {
                val edge = "visor" + fresh() + fresh()
                type = "multipart/form-data; boundary=$edge"
                val parts = ArrayList<ByteArray>()
                for ((name, value) in pairs(field("content"))) {
                    parts += "--$edge\r\nContent-Disposition: form-data; name=\"${name.replace("\"", "")}\"\r\n\r\n${fill(value, going.values)}\r\n".toByteArray()
                }
                parts += ("--$edge\r\nContent-Disposition: form-data; name=\"file\"; filename=\"${file.name.replace("\"", "")}\"\r\n" +
                    "Content-Type: ${Files.probeContentType(file.toPath()) ?: "application/octet-stream"}\r\n\r\n").toByteArray()
                parts += file.readBytes()
                parts += "\r\n--$edge--\r\n".toByteArray()
                HttpRequest.BodyPublishers.ofByteArrays(parts)
            }
            else -> HttpRequest.BodyPublishers.noBody()
        }
        type?.let { request.header("Content-Type", it) }
        for ((name, value) in pairs(field("headers"), ':') + pairs(field("secrets"), ':')) {
            runCatching { request.setHeader(name, fill(value, going.values)) }.onFailure { throw Problem(T.autoBadHeader.fill(name)) }
        }
        val answer = try {
            HTTP.send(request.method(field("method", "POST"), body).build(), HttpResponse.BodyHandlers.ofString())
        } catch (e: HttpConnectTimeoutException) {
            throw Problem(T.autoUnreachable)
        } catch (e: HttpTimeoutException) {
            throw Problem(T.autoNoAnswerIn.fill(seconds.toInt()))
        } catch (e: IOException) {
            throw Problem(T.autoUnreachable)
        }
        val text = answer.body().orEmpty()
        val shown = text.take(KEEP).trim()
        if (answer.statusCode() >= 400 && field("any", Auto.NO) != Auto.YES) throw Problem(T.autoAnswer.fill(answer.statusCode()), shown)
        Done(mapOf("status" to answer.statusCode().toString(), "body" to shown, "field" to dig(text, field("path"))), shown)
    }

    companion object {
        private const val KEEP = 4_000
        private const val KEPT_OUTPUT = 1_500
        private const val RUNS = 50
        private const val RECENT = 40
        private const val QUEUED = 10
        private const val GUARD = 20
        private const val GUARD_MS = 60_000L
        private const val TOLD_MS = 10 * 60_000L
        private const val MUTE_MS = 10_000L
        private const val CLOCK_MS = 15_000L
        private const val PHONE_MS = 30_000L
        private const val PHOTO_MS = 90_000L
        private const val BRING_MS = 120_000L
        private const val IMPORT_MS = 30 * 60_000L
        private const val LIVE_MS = 40_000L
        private const val SET_MS = 10_000L
        private const val USE_MS = 60_000L
        private const val POLL_MS = 400L
        private const val LOOK_MS = 4_000L
        private const val CLOCK_SLACK_MS = 5_000L
        private val RETRIES = listOf(2_000L, 10_000L, 30_000L)
        private val KEPT = setOf(Auto.IMPORTED, Auto.CAPTURED, Auto.ON_PHONE, Auto.SETTING)
        private val ADDRESS = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*://")
        private val OLD_FACT = Regex("""\{([a-z_]+)}""")
        private val STAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss")
        // HTTP/1.1 asked for outright: the offer to move a plain connection to HTTP/2 leaves a simple server, this
        // computer's own door among them, waiting for a body that never comes.
        private val HTTP: HttpClient by lazy { HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(10)).build() }
        private val FORMS = mapOf(
            "date" to DateTimeFormatter.ofPattern("yyyy-MM-dd"),
            "minute" to DateTimeFormatter.ofPattern("yyyy-MM-dd HH.mm"),
            "day" to DateTimeFormatter.ofPattern("dd-MM-yyyy"),
            "stamp" to STAMP,
        )
        private val WHOLE: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss")

        private fun enc(text: String) = URLEncoder.encode(text, Charsets.UTF_8)

        private fun time(text: String): LocalTime? = runCatching { LocalTime.parse(text.trim()) }.getOrNull()

        /** "name: value" or "name=value", one a line. */
        private fun pairs(text: String, by: Char = '='): List<Pair<String, String>> =
            text.lines().mapNotNull { line -> line.indexOf(by).takeIf { it > 0 }?.let { line.take(it).trim() to line.drop(it + 1).trim() } }

        /** What [path] ("data.items.0.url") reads in a JSON [text], as words; empty when it is not there. */
        fun dig(text: String, path: String): String {
            if (path.isBlank()) return ""
            var at: JsonElement = runCatching { Json.parseToJsonElement(text) }.getOrNull() ?: return ""
            for (part in path.trim().split('.')) {
                at = when (at) {
                    is JsonObject -> at[part]
                    is JsonArray -> part.toIntOrNull()?.let(at::getOrNull)
                    else -> null
                } ?: return ""
            }
            return (at as? JsonPrimitive)?.content ?: at.toString()
        }

        /** A value as it is written: a moment as a date, in [form] when one is asked. */
        fun shown(name: String, value: String, form: String? = null): String {
            if (name.substringAfter('.') !in Auto.MOMENTS) return value
            val at = value.toLongOrNull()?.let { LocalDateTime.ofInstant(Instant.ofEpochMilli(it), ZoneId.systemDefault()) } ?: return value
            return (FORMS[form] ?: WHOLE).format(at)
        }

        /** [text] with each value it names filled in, each passed through [clean]; one that is not known is left empty. */
        fun fill(text: String, values: Map<String, String>, clean: (String) -> String = { it }): String = Auto.TOKEN.replace(text) {
            val name = it.groupValues[1] + "." + it.groupValues[2]
            clean(shown(name, values[name].orEmpty(), it.groupValues[3].ifEmpty { null }))
        }

        // What goes into a file's name: nothing in it may leave the folder.
        fun safe(name: String): String = name.replace(Regex("""[\\/:*?"<>|\u0000-\u001f]"""), "_")

        /** Where the system would find [name], a program's name or its path. */
        fun program(name: String): File? {
            if (name.isBlank()) return null
            val kinds = if (Platform.os == Os.WINDOWS) listOf("") + System.getenv("PATHEXT").orEmpty().split(';').filter { it.isNotBlank() } else listOf("")
            fun at(base: File) = kinds.firstNotNullOfOrNull { kind -> File(base.path + kind).takeIf { it.isFile } }
            if ('/' in name || '\\' in name) return at(File(name))
            return System.getenv("PATH").orEmpty().split(File.pathSeparatorChar).filter { it.isNotBlank() }.firstNotNullOfOrNull { at(File(it, name)) }
        }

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
