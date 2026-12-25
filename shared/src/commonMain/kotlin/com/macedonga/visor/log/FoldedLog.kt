package com.macedonga.visor.log

import com.macedonga.visor.computers.Computers
import com.macedonga.visor.core.assistant.dayOf
import com.macedonga.visor.core.protocol.Monitor
import com.macedonga.visor.ui.nowMillis
import com.macedonga.visor.ui.timeOfDay
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.consumeEach
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Where the log stays between runs. */
interface LogFile {
    fun read(): String

    /** Puts [bytes] in the file from [at] on. Nothing stays after them. */
    fun write(at: Long, bytes: ByteArray)
}

/**
 * The event log: the last lines, one line for each day, and one count for what only repeats, as the tries of a night
 * without the glasses do. With a [file] it goes on where the last run ended. The file gets the lines about [topics],
 * or all of them for null: what was heard, answered or asked for stays in memory and goes with the run.
 */
open class FoldedLog(private val file: LogFile? = null, private val topics: List<String>? = KEPT) : LogBook {
    private val monitor = Monitor()
    private val held = ArrayList<LogLine>()
    private var day = ""
    private val _lines = MutableStateFlow<List<String>>(emptyList())
    override val lines: StateFlow<List<String>> = _lines.asStateFlow()

    private val writing = Monitor()

    // The lines the file holds, or null when that is not known: it is then written whole.
    private var written: List<String>? = null
    private val changed = Channel<Unit>(Channel.CONFLATED)
    private val urgent = Channel<Unit>(Channel.CONFLATED)

    init {
        if (file != null) {
            runCatching(file::read).getOrDefault("").lineSequence().mapNotNullTo(held, ::logLine)
            day = held.lastOrNull { it.isDay }?.text.orEmpty()
            publish()
            CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
                changed.consumeEach {
                    withTimeoutOrNull(SAVE_EVERY_MS) { urgent.receive() }
                    save()
                }
            }
        }
    }

    override fun add(text: String) {
        monitor.locked {
            val now = nowMillis()
            val today = dayOf(now).toString()
            if (today != day) {
                day = today
                held += LogLine("", today)
            }
            held += LogLine(timeOfDay(now), text)
            held.fold()
            if (held.size > LIMIT) held.cut()
            publish()
        }
        if (isTrouble(text)) urgent.trySend(Unit)
        changed.trySend(Unit)
    }

    override fun clear() {
        monitor.locked {
            held.clear()
            day = ""
            publish()
        }
        urgent.trySend(Unit)
        changed.trySend(Unit)
    }

    override fun text(): String = _lines.value.joinToString("\n")

    override fun about(topics: List<String>): List<String> = monitor.locked { held.about(topics) }.map { it.shown }

    /** Brings the file up to date now, for when the app may be about to end. */
    fun save() {
        val file = file ?: return
        writing.locked {
            val kept = monitor.locked { if (topics == null) held.toList() else held.about(topics) }.map { it.shown.replace('\n', ' ') }
            val before = written
            if (kept == before) return@locked
            val same = kept.indices.takeWhile { kept[it] == before?.getOrNull(it) }.size
            val at = kept.take(same).sumOf { it.encodeToByteArray().size + 1L }
            val rest = kept.drop(same).joinToString("") { it + "\n" }.encodeToByteArray()
            written = if (runCatching { file.write(at, rest) }.isSuccess) kept else null
        }
    }

    private fun publish() {
        _lines.value = held.map { it.shown }
    }

    private companion object {
        const val SAVE_EVERY_MS = 5_000L
    }
}

/** A line of the log: a day without a [time], something that happened, or a count of how often the lines above came [again]. */
private class LogLine(val time: String, val text: String, val again: Again? = null) {
    constructor(time: String, again: Again) : this(time, again.words(), again)

    val shown = if (time.isEmpty()) text else "$time  $text"
    val isDay get() = time.isEmpty()
}

/** The [lines] lines above came [times] more times, the first of them at [since]. */
private data class Again(val lines: Int, val times: Int, val since: String) {
    fun words() = (if (lines == 1) "The line above" else "The $lines lines above") + (if (times == 1) ", once more" else ", $times more times") + " since $since"
}

private val LINE = Regex("""(\d\d:\d\d:\d\d\.\d{3})  (.*)""")
private val AGAIN = Regex("""The (?:line|(\d+) lines) above, (?:once more|(\d+) more times) since (\S+)""")
private val DAY = Regex("""\d{4}-\d\d-\d\d""")

/** Whether [line] of the log is the start of a day. */
internal fun isLogDay(line: String) = DAY.matches(line)

private fun logLine(line: String): LogLine? {
    if (isLogDay(line)) return LogLine("", line)
    val (time, text) = LINE.matchEntire(line)?.destructured ?: return null
    val again = AGAIN.matchEntire(text)?.destructured?.let { (lines, times, since) -> Again(lines.toIntOrNull() ?: 1, times.toIntOrNull() ?: 1, since) }
    return LogLine(time, text, again)
}

/** The texts of the [n] lines before [end] whatever their order, as two parts of Visor write them; null where a day or a count is among them. */
private fun List<LogLine>.round(n: Int, end: Int): List<String>? {
    if (end < n) return null
    val lines = subList(end - n, end)
    return if (lines.any { it.isDay || it.again != null }) null else lines.map { it.text }.sorted()
}

/** Counts the last lines instead of keeping them, when they only say once more what the lines before them say. */
private fun MutableList<LogLine>.fold() {
    for (n in 1..LONGEST_ROUND) {
        val said = round(n, size) ?: return
        val again = getOrNull(size - n - 1)?.again
        // A single line stays when it comes a second time: the count would be no shorter.
        val rounds = if (n == 1) 2 else 1
        val (gone, count) = when {
            again != null && again.lines == n && round(n, size - n - 1) == said -> n + 1 to again.copy(times = again.times + 1)
            (1..rounds).all { round(n, size - it * n) == said } -> rounds * n to Again(n, rounds, this[size - rounds * n].time)
            else -> continue
        }
        val time = last().time
        subList(size - gone, size).clear()
        add(LogLine(time, count))
        return
    }
}

/** Drops the oldest quarter, not a line at a time: a new first line has the file written whole. The day of what stays goes on top. */
private fun MutableList<LogLine>.cut() {
    val old = subList(0, size - LIMIT * 3 / 4)
    val day = old.lastOrNull { it.isDay }
    old.clear()
    if (day != null) add(0, day)
}

/** The days and the lines about [topics]. A count says how many of its lines are still above it. */
private fun List<LogLine>.about(topics: List<String>): List<LogLine> {
    fun kept(line: LogLine) = line.isDay || topics.any(line.text::startsWith)
    return mapIndexedNotNull { i, line ->
        if (line.again == null) return@mapIndexedNotNull line.takeIf(::kept)
        val lines = subList(maxOf(0, i - line.again.lines), i).count(::kept)
        if (lines == 0) null else LogLine(line.time, line.again.copy(lines = lines))
    }
}

private const val LIMIT = 2000

/** The most lines that count as one round: a try that fails says six things. */
private const val LONGEST_ROUND = 8

/** What stays on the phone between runs: the link, the setup and what a computer may read, but not the sites the glasses load. */
val KEPT = Computers.REPORTED - "Fetch: " + listOf(
    "App: ", "Background: ", "Band", "Bond: ", "Classic bond: ", "Companion", "Developer mode: ", "Manifest: ", "Pairs: ", "Setup",
)
