package com.macedonga.visor.core.media

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Why the last change is not in use, or not known to be. */
enum class LengthFault { NOT_READ, NOT_SENT, KEPT, UNCONFIRMED }

data class LengthState(
    /** In ms, as last read or written; null while it is not known. */
    val ms: Long? = null,
    val busy: Boolean = false,
    val fault: LengthFault? = null,
    /** The glasses' configuration has no such value, or cannot be read. */
    val absent: Boolean = false,
)

/**
 * How long a Display recording runs before the glasses stop it: their recorder waits out one value of their
 * configuration, whatever it is, and reads it anew for each recording.
 */
class RecordingLength(private val config: GlassesConfig, private val pair: StateFlow<String?>, private val scope: CoroutineScope) {
    private class Step(val pair: String?, val asked: Long? = null, val fault: LengthFault? = null)

    private val step = MutableStateFlow(Step(null))
    private var work: Job? = null

    val state: StateFlow<LengthState> = combine(config.state, step, pair) { c, last, serial ->
        val s = last.takeIf { it.pair == serial }
        val held = c.values.length()
        val reported = c.reported.length()
        LengthState(
            ms = s?.asked ?: if (s?.fault == LengthFault.KEPT) reported else held,
            busy = s?.asked != null,
            fault = if (s?.asked != null) null else s?.fault ?: LengthFault.UNCONFIRMED.takeIf { reported != null && held != reported },
            absent = c.unserved || (c.params.isNotEmpty() && MAX_RECORDING !in c.params),
        )
    }.stateIn(scope, SharingStarted.Eagerly, LengthState())

    /** Goes on when the page that asked is gone; an ask while one is under way is dropped. */
    fun set(ms: Long) {
        if (work?.isActive == true) return
        work = scope.launch {
            val serial = pair.value
            step.value = Step(serial, asked = ms)
            step.value = Step(serial, fault = put(ms, serial))
        }
    }

    private suspend fun put(ms: Long, serial: String?): LengthFault? {
        if (config.state.value.params.isEmpty() && !read()) return LengthFault.NOT_READ
        // Another pair chosen meanwhile is not the one this was for.
        if (pair.value != serial) return LengthFault.NOT_SENT
        if (MAX_RECORDING !in config.state.value.params) return null
        if (config.send(mapOf(MAX_RECORDING to ms)) != null) return LengthFault.NOT_SENT
        if (!read()) return LengthFault.UNCONFIRMED
        return LengthFault.KEPT.takeIf { config.state.value.reported.length() != ms }
    }

    private suspend fun read(): Boolean = withTimeoutOrNull(READ_MS) { config.readNow() } == true

    private fun Map<String, Any>.length(): Long? = (this[MAX_RECORDING] as? Number)?.toLong()

    private companion object {
        const val MAX_RECORDING = "ondevicecapture.max_session_duration"
        const val READ_MS = 3 * 60_000L
    }
}
