package com.macedonga.visor.stage

/** What the stage asks of the glasses this frame. Written by Compose, read by the renderer, both on the main thread. */
class GlassesPose {
    /** Each temple, 0 open to 1 folded. */
    var foldLeft = 0f
    var foldRight = 0f
    /** How far the framing has followed the pair as it folds: 0 framed open, 1 framed folded. */
    var framing = 0f
    var yawDegrees = 0f
    /** A gesture of the pair's own: the dip of a nod, the turn of a shake. */
    var pitchDegrees = 0f
    var gestureYaw = 0f
    /** From the phone's tilt: a few degrees of turn and lean, and a few millimetres of drift. */
    var tiltYawDegrees = 0f
    var tiltPitchDegrees = 0f
    var shiftX = 0f
    var shiftY = 0f
    /** Sideways out of the light, in stage widths. */
    var slide = 0f
    /** Its own slow drift, so it never looks frozen. */
    var idleYaw = 0f
    var idlePitch = 0f
    var idleRoll = 0f
    var idleLift = 0f
    var led = 0f
    /** Where a screen that tells a story turns and leans the pair, on top of everything else. */
    var viewYaw = 0f
    var viewPitch = 0f
    /** The notification LED inside the frame, 0 off to 1 lit blue, and the capture button lit up, 0 to 1. */
    var innerLed = 0f
    var button = 0f
    /** The model's material variants for the pair's look, best first: the first the model has is drawn. */
    var variants = variantsOf(null)
}
