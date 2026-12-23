package com.macedonga.visor.log

import com.macedonga.visor.connection.words
import com.macedonga.visor.core.connection.GlassesConnection
import com.macedonga.visor.core.connection.GlassesState
import com.macedonga.visor.core.session.LinkState
import com.macedonga.visor.ui.nowMillis
import com.macedonga.visor.ui.timeOfDay
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.time.TimeSource

/** What happened, in order: each line is `HH:mm:ss.SSS`, two spaces, and what happened. */
interface LogBook {
    val lines: StateFlow<List<String>>
    fun add(text: String)
    fun clear()
    fun text(): String
}

/** A log kept in memory, for as long as the app lives. */
class MemoryLog : LogBook {
    private val _lines = MutableStateFlow<List<String>>(emptyList())
    override val lines: StateFlow<List<String>> = _lines.asStateFlow()

    override fun add(text: String) {
        val line = timeOfDay(nowMillis()) + "  " + text
        _lines.update { (it + line).takeLast(LIMIT) }
    }

    override fun clear() {
        _lines.value = emptyList()
    }

    override fun text(): String = _lines.value.joinToString("\n")

    private companion object {
        const val LIMIT = 1000
    }
}

/** What changed in the link from [before] to [now], as the log says it. [handshake] is asked when the link turns ready. */
fun linkNotes(before: GlassesState, now: GlassesState, handshake: () -> String?): List<String> = buildList {
    val t = now.target
    if (t != null && t != before.target) add("Glasses: ${t.serial} at ${t.link}")
    if (now.noGlasses && !before.noGlasses) add("No glasses set up")
    if (now.link != before.link) add("Link: ${now.link.words()} [${now.link}]")
    if (now.link == LinkState.READY && before.link != LinkState.READY) handshake()?.let { add("Link handshake: $it") }
    if (now.reason != before.reason && now.reason.isNotBlank()) add("Reason: ${now.reason}")
    if (now.failure != before.failure) now.failure?.let { add("Connect failed: ${it.words()} [$it]") }
    if (now.diagnosis != before.diagnosis) now.diagnosis?.let { add("Verdict: ${it.words()} [$it]") }
    if (now.info != before.info) now.info?.let { add("Glasses build: ${it.build}, model ${it.model}") }
    if (before.device == null && now.device != null) add("Device status arrived")
    val old = before.device
    val d = now.device
    if (d != null) {
        if (d.hinge != old?.hinge) add("Hinge: ${d.hinge}")
        d.battery?.let { b -> if (b.charging != old?.battery?.charging) add("Charging: ${b.charging} (${b.percent}%)") }
        if (d.deepSleepPending != old?.deepSleepPending || d.inDeepSleep != old?.inDeepSleep) {
            add("Power: deep sleep pending ${d.deepSleepPending}, in deep sleep ${d.inDeepSleep}")
        }
    }
}

/**
 * The log's lines for the glasses' messages, one a second per service and type with how many came since the last: a
 * stream (the glasses' audio, 50 a second) would push everything else out of the log.
 */
class MessageLines {
    private val start = TimeSource.Monotonic.markNow()
    private val heard = HashMap<Pair<Int, Int>, LongArray>()

    /** The line for a message, or null while one like it was written less than a second ago. */
    fun line(service: Int, type: Int, bytes: Int): String? {
        val now = start.elapsedNow().inWholeMilliseconds
        val seen = heard.getOrPut(service to type) { longArrayOf(now - EVERY_MS, 0) }
        if (now - seen[0] < EVERY_MS) {
            seen[1]++
            return null
        }
        val since = if (seen[1] > 0) " (${seen[1]} more since)" else ""
        seen[0] = now
        seen[1] = 0
        return "Message from service $service, type $type, $bytes bytes$since"
    }

    private companion object {
        const val EVERY_MS = 1_000L
    }
}

/** Writes into [log] what the link does: its changes, the messages of services but the [quiet] ones, and each of [notes] under its tag. */
fun CoroutineScope.feed(log: LogBook, connection: GlassesConnection, quiet: Set<Int>, notes: List<Pair<String, Flow<String>>>) {
    launch {
        var last = GlassesState()
        connection.state.collect { state ->
            linkNotes(last, state) { connection.handshake }.forEach(log::add)
            last = state
        }
    }
    launch {
        val lines = MessageLines()
        connection.serviceData.collect { data ->
            if (data.serviceId !in quiet) lines.line(data.serviceId, data.messageType, data.payload.size)?.let(log::add)
        }
    }
    (listOf("Warning: " to connection.warnings) + notes).forEach { (tag, lines) -> launch { lines.collect { log.add(tag + it) } } }
}
