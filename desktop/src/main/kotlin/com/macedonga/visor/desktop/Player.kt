package com.macedonga.visor.desktop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.kdroidfilter.composemediaplayer.InitialPlayerState
import io.github.kdroidfilter.composemediaplayer.VideoPlayerState
import io.github.kdroidfilter.composemediaplayer.createVideoPlayerState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

/**
 * The one video player, for as long as the app runs. The library's players do their work some time after the call
 * that asks for it, in no promised order, and one closed while it is still opening a file takes the whole app down
 * with it (a read of nothing in its native half). So there is one, it is closed only when the app is, and it is asked
 * one thing at a time and waited for: the file the viewer is on now, whatever it passed on the way there.
 */
class Player(private val scope: CoroutineScope) {
    private data class Want(val path: String, val play: Boolean, val loop: Boolean)

    private val wanted = MutableStateFlow<Want?>(null)
    private var made: VideoPlayerState? = null

    /** Made when the first video is looked at. Read what it says only while [open] is the file in hand. */
    val state: VideoPlayerState
        get() = synchronized(this) {
            made ?: createVideoPlayerState().also {
                made = it
                scope.launch { serve(it) }
            }
        }

    /** The file that is open in the player, once it is; and the one it could not open. */
    var open: String? by mutableStateOf(null)
        private set
    var failed: String? by mutableStateOf(null)
        private set

    /** [file] is the one on screen: open it, playing or held at its first picture. */
    fun show(file: File, play: Boolean, loop: Boolean = false) {
        state
        wanted.value = Want(file.absolutePath, play, loop)
    }

    /** [file] left the screen. Nothing changes if another has taken its place already. */
    fun leave(file: File) {
        wanted.compareAndSet(wanted.value?.takeIf { it.path == file.absolutePath }, null)
    }

    private suspend fun serve(player: VideoPlayerState) {
        var current: Want? = null
        while (true) {
            val want = wanted.value
            if (want == current) {
                wanted.first { it != want }
                continue
            }
            if (current != null) {
                open = null
                failed = null
                player.stop()
                until(STOP_MS) { !player.hasMedia && !player.isLoading && player.error == null }
                current = null
            }
            // Passed on the way to another: never opened.
            if (want == null || wanted.value != want) continue
            player.loop = want.loop
            // Held at its first picture until it is known to be still wanted: a file passed by makes no sound.
            player.openUri(want.path, InitialPlayerState.PAUSE)
            until(OPEN_MS) { player.hasMedia && !player.isLoading || player.error != null }
            current = want
            if (player.error != null || !player.hasMedia) {
                failed = want.path
            } else {
                open = want.path
                if (want.play && wanted.value == want) player.play()
            }
        }
    }

    private suspend fun until(ms: Long, done: () -> Boolean) {
        withTimeoutOrNull(ms) { while (!done()) delay(15) }
    }

    /** Before the app goes: the player's native half has to be let go while the process is still whole. */
    fun close() {
        val player = synchronized(this) { made } ?: return
        runBlocking { withTimeoutOrNull(CLOSE_MS) { while (player.isLoading) delay(20) } }
        runCatching { player.dispose() }
    }

    private companion object {
        const val STOP_MS = 3_000L
        const val OPEN_MS = 12_000L
        const val CLOSE_MS = 1_500L
    }
}
