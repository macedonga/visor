package com.macedonga.visor.stage

/**
 * Draws the pair from the stage's light and [GlassesPose], only when one of them changed: Filament on Android,
 * Metal on an iPhone.
 */
expect class GlassesRenderer {
    /** Nothing on screen shows the pair: no frames are drawn until it is wanted again. */
    var paused: Boolean

    /** The pair on show is the Home's own, for a computer that shows it too. */
    var followed: Boolean

    /** Ask for a frame; cheap to call every vsync, it draws only if something changed. */
    fun invalidate()

    /** Where a named part of the model is, as fractions of the view; null while it cannot be told. */
    fun partOnScreen(name: String): Pair<Float, Float>?

    fun cameraOnScreen(): Pair<Float, Float>?

    fun destroy()
}
