package com.macedonga.visor.core.assistant

import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

internal const val READY_SOUND_RATE = 24_000

/** Two rising notes: Live AI hears the wearer. */
internal fun readySound(): ShortArray = note(880.0) + note(1318.5)

private fun note(hz: Double): ShortArray {
    val length = READY_SOUND_RATE * NOTE_MS / 1000
    return ShortArray(length) { i ->
        val t = i.toDouble() / READY_SOUND_RATE
        val left = (length - i).toDouble() / READY_SOUND_RATE
        // Neither end clicks: a quick rise, a decay, and a few milliseconds down to nothing.
        val shape = minOf(1.0, t / RISE_S) * exp(-t / DECAY_S) * minOf(1.0, left / RISE_S)
        // The overtones carry over a street, where the glasses' small open speakers lose a pure low note.
        val wave = sin(2 * PI * hz * t) + 0.35 * sin(4 * PI * hz * t) + 0.15 * sin(6 * PI * hz * t)
        (wave / 1.5 * shape * LOUDNESS * Short.MAX_VALUE).toInt().toShort()
    }
}

private const val NOTE_MS = 110
private const val RISE_S = 0.008
private const val DECAY_S = 0.06
private const val LOUDNESS = 0.18
