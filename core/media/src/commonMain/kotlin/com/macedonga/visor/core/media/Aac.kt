package com.macedonga.visor.core.media

/** An encoded audio packet, AAC-LC, on the glasses' clock like the video. */
class AudioPacket(val ptsUs: Long, val data: ByteArray)

/** AAC-LC as the recorder and RTMP take it: [asc] is the AudioSpecificConfig. */
class AacFormat(val sampleRate: Int, val channels: Int, val asc: ByteArray)

/** An AAC AudioSpecificConfig read for what a decoder and a container need. Null if it is not one. */
fun aacFormatOf(asc: ByteArray): AacFormat? {
    if (asc.size < 2) return null
    val type = (asc[0].toInt() and 0xFF) shr 3
    if (type !in 1..4) return null
    val index = ((asc[0].toInt() and 0x07) shl 1) or ((asc[1].toInt() and 0x80) shr 7)
    val rate = AAC_RATES.getOrNull(index) ?: return null
    val channels = (asc[1].toInt() shr 3) and 0x0F
    return AacFormat(rate, channels.coerceAtLeast(1), asc)
}

/** The AAC-LC AudioSpecificConfig for what [config] asks for: 11 90 for 48 kHz stereo. */
fun aacFormatFor(config: AudioConfig): AacFormat? {
    val index = AAC_RATES.indexOf(config.sampleRate).takeIf { it >= 0 } ?: return null
    return aacFormatOf(byteArrayOf(((2 shl 3) or (index shr 1)).toByte(), (((index and 1) shl 7) or (config.channels shl 3)).toByte()))
}

private val AAC_RATES = intArrayOf(96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350)
