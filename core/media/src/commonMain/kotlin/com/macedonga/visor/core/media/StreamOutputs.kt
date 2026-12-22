package com.macedonga.visor.core.media

/**
 * Where the stream goes besides the screen, on each phone: the replay ring always, and what the phone records or
 * plays. Fed by [LiveStream] with every frame and audio packet as it arrives.
 */
expect class LiveOutputs {
    val replay: ReplayRing

    /** A recording or a broadcast runs, which a change of picture size would break. */
    val holdsSize: Boolean

    fun onConfig(next: ByteArray)
    fun onAudioFormat(format: AacFormat)
    fun onVideo(input: VideoFrame)
    fun onAudio(input: AudioPacket)

    /** The person stopped the stream: a recording in progress is closed and kept, a broadcast ends. */
    fun onStreamEnded()

    /** A new stream: the ring starts empty. */
    fun onStreamStarted()
}

/** A recording in progress: when it began, by the wall clock. */
data class RecordingState(val since: Long)

/** How asking for a recording went: [NOT_READY] before the stream has said what it is. */
enum class RecordStart { STARTED, NOT_READY, FAILED }
