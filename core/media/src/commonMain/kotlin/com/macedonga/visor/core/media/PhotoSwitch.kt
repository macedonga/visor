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
    apply(mapOf(name to on))
    withTimeoutOrNull(WRITE_MS) { state.first { s -> s.busy == null && s.values[name] == on } }
        ?: note("the glasses did not take the change: ${state.value.note?.why.orEmpty()}")
}

private const val READ_MS = 5 * 60_000L
private const val WRITE_MS = 2 * 60_000L
