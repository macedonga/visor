package com.macedonga.visor.media

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.ImageBitmap

/** An RTMP server's address: rtmp:// or rtmps://, a host, and a path naming the application. */
internal class RtmpAddress(val host: String, val path: String)

/** [url] read as an RTMP server's address; null when it is not one. */
internal expect fun rtmpAddress(url: String): RtmpAddress?

/** A small picture written again and again, [width] by [height]: the glow's colours. */
internal expect class GlowPicture(width: Int, height: Int) {
    val image: ImageBitmap

    /** [pixels] as ARGB, row by row. */
    fun write(pixels: IntArray)
}

/** The status bar's room whether it shows or not: what goes by it does not move when it comes back. */
internal expect val WindowInsets.Companion.statusRoom: WindowInsets
    @Composable get

/** The navigation bar's room whether it shows or not. */
internal expect val WindowInsets.Companion.navigationRoom: WindowInsets
    @Composable get

/** [x] with one decimal, in the phone's own way of writing numbers, as the readouts show a rate. */
internal expect fun oneDecimal(x: Float): String
