package com.macedonga.visor.gallery

import android.content.Context
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.net.Uri
import android.view.Surface
import android.view.TextureView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import java.io.File

/** One MediaPlayer and the surface it draws on. */
private class MediaPlayback : Playback() {
    var player: MediaPlayer? = null
    var surface: Surface? = null

    override fun play(fromStart: Boolean) {
        val p = player ?: return
        if (!ready) return
        if (fromStart) p.seekTo(0L, MediaPlayer.SEEK_CLOSEST)
        p.start()
        playing = true
    }

    override fun pause() {
        player?.takeIf { ready }?.pause()
        playing = false
    }

    override fun seek(ms: Long) {
        player?.takeIf { ready }?.seekTo(ms, MediaPlayer.SEEK_CLOSEST)
        positionMs = ms
    }
}

@Composable
actual fun rememberPlayback(source: ClipSource?, autoplay: Boolean): Playback {
    val context = LocalContext.current
    val playback = remember(source) { MediaPlayback() }
    DisposableEffect(source) {
        val player = source?.let { open(context, it) }
        if (player != null) {
            playback.player = player
            playback.surface?.let { runCatching { player.setSurface(it) } }
            player.setOnPreparedListener {
                playback.ready = true
                playback.durationMs = it.duration.toLong()
                if (autoplay) playback.play()
            }
            player.setOnInfoListener { _, what, _ ->
                if (what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) playback.showing = true
                false
            }
            player.setOnCompletionListener {
                playback.playing = false
                playback.positionMs = playback.durationMs
            }
            runCatching { player.prepareAsync() }
        }
        onDispose {
            playback.player = null
            playback.ready = false
            playback.playing = false
            runCatching { player?.release() }
        }
    }
    LaunchedEffect(playback, playback.playing) {
        while (playback.playing) {
            withFrameNanos { }
            playback.player?.let { p -> runCatching { playback.positionMs = p.currentPosition.toLong() } }
        }
    }
    return playback
}

private fun open(context: Context, source: ClipSource): MediaPlayer? {
    val player = MediaPlayer()
    val uri = if (source.sound) Uri.fromFile(File(source.uri)) else Uri.parse(source.uri)
    return runCatching {
        if (source.clipBytes > 0) {
            // A Motion Photo: the MP4 is the last clipBytes of the file.
            context.contentResolver.openAssetFileDescriptor(uri, "r")!!.use { afd ->
                val total = afd.parcelFileDescriptor.statSize
                player.setDataSource(afd.fileDescriptor, total - source.clipBytes, source.clipBytes)
            }
        } else {
            player.setDataSource(context, uri)
        }
        player
    }.onFailure { player.release() }.getOrNull()
}

@Composable
actual fun PlaybackSurface(playback: Playback, modifier: Modifier) {
    playback as MediaPlayback
    AndroidView(
        factory = { context ->
            TextureView(context).apply {
                surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
                        val surface = Surface(texture)
                        playback.surface = surface
                        runCatching { playback.player?.setSurface(surface) }
                    }
                    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) = Unit
                    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
                        runCatching { playback.player?.setSurface(null) }
                        playback.surface?.release()
                        playback.surface = null
                        return true
                    }
                    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit
                }
            }
        },
        modifier = modifier,
    )
}
