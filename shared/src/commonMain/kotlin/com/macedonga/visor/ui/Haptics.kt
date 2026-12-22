package com.macedonga.visor.ui

import androidx.compose.runtime.Composable

/** The app's touch vocabulary, played by each phone's own vibrator. */
expect class Haptics {
    /** The glasses' light comes on: a swell and a click. */
    fun connected()

    /** A photo on the glasses. */
    fun shutter()

    /** Something finished: an import, a send. */
    fun done()

    /** A detent while turning or dragging something; [touch] follows the phone's Touch feedback switch. */
    fun tick(strength: Float = 0.5f, touch: Boolean = true)

    /** A switch or a choice. */
    fun toggle()

    /** Something went wrong. */
    fun error()
}

@Composable
expect fun rememberHaptics(): Haptics
