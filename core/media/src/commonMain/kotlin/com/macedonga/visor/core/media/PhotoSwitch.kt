package com.macedonga.visor.core.media

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** Meta's Robusta demo switch: with it on, the glasses take a photo for the phone. */
const val PHOTO_SWITCH = "wearables_robusta.demo_enabled"

/** Whether the glasses take a photo the phone asks for: their Robusta demo switch is on, as last read or written. */
val GlassesConfig.takesPhotos: Boolean get() = state.value.values[PHOTO_SWITCH] == true

/** Puts the demo switch [on] or off, as the developer mode keeps it. What happens goes to [note]. */
suspend fun GlassesConfig.keepPhotoSwitch(on: Boolean, note: (String) -> Unit) =
    keepSwitch(PHOTO_SWITCH, on, if (on) "letting the glasses take photos for the phone" else "the glasses no longer take photos for the phone", note)

/**
 * Puts the switch [name] [on] or off, on glasses that have it: a configuration never read is read once to turn it on,
 * and never just to turn it off. [doing] goes to [note] before a write, and so does a failure.
 */
suspend fun GlassesConfig.keepSwitch(name: String, on: Boolean, doing: String, note: (String) -> Unit) {
    if (state.value.params.isEmpty()) {
        // A switch Visor never read, it never turned on.
        if (!on) return
        if (!readOnce(READ_MS) { note("reading the glasses' configuration once") }) return
    }
    val now = state.first { it.busy == null }
    if (name !in now.params || (now.values[name] == true) == on) return
    note(doing)
    putAndWait(name, on, note)
}

/** The glasses wait [seconds] for an answer before they speak an error of their own, on those that can be told; 20 from the factory. */
suspend fun GlassesConfig.keepAnswerWait(seconds: Long, note: (String) -> Unit) {
    if (!readOnce(READ_MS) { note("reading the glasses' configuration once") }) return
    val now = state.first { it.busy == null }
    if (ANSWER_WAIT !in now.params || answerWaitS == seconds) return
    note("letting the glasses wait $seconds s for an answer, not ${answerWaitS ?: "their own time"}")
    putAndWait(ANSWER_WAIT, seconds, note)
}

/** How long the glasses wait for an answer, as last read or written; null when not known. */
val GlassesConfig.answerWaitS: Long? get() = (state.value.values[ANSWER_WAIT] as? Number)?.toLong()

private suspend fun GlassesConfig.putAndWait(name: String, value: Any, note: (String) -> Unit) {
    apply(mapOf(name to value))
    withTimeoutOrNull(WRITE_MS) { state.first { s -> s.busy == null && s.values[name] == value } }
        ?: note("the glasses did not take the change: ${state.value.note?.why.orEmpty()}")
}

private const val ANSWER_WAIT = "assistant_on_sn.default_processing_timeout_s"

private const val READ_MS = 5 * 60_000L
private const val WRITE_MS = 2 * 60_000L
