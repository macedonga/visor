package com.macedonga.visor.core.media

/** One H.264 frame out of [AvcTranscoder]: Annex-B, on the glasses' clock. */
class AvcFrame(val ptsUs: Long, val key: Boolean, val data: ByteArray)

/**
 * The glasses' HEVC re-encoded to H.264 for services that take nothing else, by the phone's own decoder and encoder.
 * [onConfig] gets the SPS and PPS, Annex-B, [onFrame] every frame, both on the encoder's thread.
 */
expect class AvcTranscoder(
    width: Int,
    height: Int,
    hevcConfig: ByteArray,
    bitrate: Int,
    frameRate: Int,
    onConfig: (ByteArray) -> Unit,
    onFrame: (AvcFrame) -> Unit,
) {
    val failed: Boolean

    fun feed(frame: VideoFrame)

    fun release()
}
