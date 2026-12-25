package com.macedonga.visor.gallery

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier

/**
 * A video in the phone's library, or the [clipBytes] at the end of a photo there: a live photo's clip. With [sound],
 * [uri] is the path of a sound file.
 */
data class ClipSource(val uri: String, val clipBytes: Long = 0, val sound: Boolean = false)

/** One player, as Compose state: whether it is ready and playing, and where it is. */
abstract class Playback {
    var ready by mutableStateOf(false)
        internal set
    var playing by mutableStateOf(false)
        internal set
    /** True once the first frame is drawn. */
    var showing by mutableStateOf(false)
        internal set
    var durationMs by mutableLongStateOf(0L)
        internal set
    var positionMs by mutableLongStateOf(0L)
        internal set

    abstract fun play(fromStart: Boolean = false)
    abstract fun pause()
    abstract fun seek(ms: Long)
}

/** A player for [source], released when it leaves; [autoplay] starts it once prepared. */
@Composable
expect fun rememberPlayback(source: ClipSource?, autoplay: Boolean): Playback

/** Where [playback] draws. */
@Composable
expect fun PlaybackSurface(playback: Playback, modifier: Modifier = Modifier)
