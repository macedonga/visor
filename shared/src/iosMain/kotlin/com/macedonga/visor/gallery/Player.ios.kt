package com.macedonga.visor.gallery

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.UIKitInteropProperties
import androidx.compose.ui.viewinterop.UIKitView
import com.macedonga.visor.shared.captureUrl
import kotlinx.cinterop.CValue
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.readValue
import platform.AVFoundation.AVLayerVideoGravityResize
import platform.AVFoundation.AVPlayer
import platform.AVFoundation.AVPlayerItem
import platform.AVFoundation.AVPlayerItemDidPlayToEndTimeNotification
import platform.AVFoundation.AVPlayerItemStatusFailed
import platform.AVFoundation.AVPlayerItemStatusReadyToPlay
import platform.AVFoundation.AVPlayerLayer
import platform.AVFoundation.currentItem
import platform.AVFoundation.currentTime
import platform.AVFoundation.duration
import platform.AVFoundation.pause
import platform.AVFoundation.play
import platform.AVFoundation.seekToTime
import platform.CoreGraphics.CGRectZero
import platform.CoreMedia.CMTime
import platform.CoreMedia.CMTimeGetSeconds
import platform.CoreMedia.CMTimeMake
import platform.Foundation.NSFileHandle
import platform.Foundation.NSFileManager
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURL
import platform.Foundation.NSUUID
import platform.Foundation.closeFile
import platform.Foundation.fileHandleForReadingFromURL
import platform.Foundation.readDataToEndOfFile
import platform.Foundation.seekToEndOfFile
import platform.Foundation.seekToFileOffset
import platform.Foundation.writeToURL
import platform.QuartzCore.CATransaction
import platform.UIKit.UIView

/** One AVPlayer and the layer it draws on. */
@OptIn(ExperimentalForeignApi::class)
private class AvPlayback : Playback() {
    var player: AVPlayer? = null
    // Stretched over its view, which has the video's shape.
    val layer = AVPlayerLayer().apply { videoGravity = AVLayerVideoGravityResize }

    override fun play(fromStart: Boolean) {
        val p = player ?: return
        if (!ready) return
        if (fromStart) p.seekToTime(at(0), toleranceBefore = at(0), toleranceAfter = at(0))
        p.play()
        playing = true
    }

    override fun pause() {
        player?.takeIf { ready }?.pause()
        playing = false
    }

    override fun seek(ms: Long) {
        player?.takeIf { ready }?.seekToTime(at(ms), toleranceBefore = at(0), toleranceAfter = at(0))
        positionMs = ms
    }
}

@OptIn(ExperimentalForeignApi::class)
private fun at(ms: Long): CValue<CMTime> = CMTimeMake(ms, 1000)

@OptIn(ExperimentalForeignApi::class)
private fun CValue<CMTime>.ms(): Long = CMTimeGetSeconds(this).takeIf { it.isFinite() }?.let { (it * 1000).toLong() } ?: 0L

@OptIn(ExperimentalForeignApi::class)
@Composable
actual fun rememberPlayback(source: ClipSource?, autoplay: Boolean): Playback {
    val playback = remember(source) { AvPlayback() }
    DisposableEffect(source) {
        val file = source?.let(::open)
        val item = file?.let { AVPlayerItem(uRL = it) }
        val player = item?.let { AVPlayer(playerItem = it) }
        val ended = item?.let {
            NSNotificationCenter.defaultCenter.addObserverForName(AVPlayerItemDidPlayToEndTimeNotification, it, NSOperationQueue.mainQueue) { _ ->
                playback.playing = false
                playback.positionMs = playback.durationMs
            }
        }
        playback.player = player
        playback.layer.player = player
        onDispose {
            ended?.let(NSNotificationCenter.defaultCenter::removeObserver)
            playback.player = null
            playback.ready = false
            playback.playing = false
            player?.pause()
            playback.layer.player = null
            // A live photo's clip was played from a file of its own.
            if (source != null && source.clipBytes > 0) file?.let { NSFileManager.defaultManager.removeItemAtURL(it, null) }
        }
    }
    // Prepared, and its first frame drawn: asked each frame until both are so.
    LaunchedEffect(playback) {
        while (!playback.showing) {
            val item = playback.player?.currentItem ?: return@LaunchedEffect
            if (item.status == AVPlayerItemStatusFailed) return@LaunchedEffect
            if (!playback.ready && item.status == AVPlayerItemStatusReadyToPlay) {
                playback.ready = true
                playback.durationMs = item.duration.ms()
                if (autoplay) playback.play()
            }
            if (playback.ready && (source?.sound == true || playback.layer.readyForDisplay)) playback.showing = true
            withFrameNanos { }
        }
    }
    LaunchedEffect(playback, playback.playing) {
        while (playback.playing) {
            withFrameNanos { }
            playback.player?.let { playback.positionMs = it.currentTime().ms() }
        }
    }
    return playback
}

/** The file to play: the video itself, or a live photo's clip, the last [ClipSource.clipBytes] of its file, written out on its own. */
@OptIn(ExperimentalForeignApi::class)
private fun open(source: ClipSource): NSURL? {
    val url = if (source.sound) NSURL.fileURLWithPath(source.uri) else captureUrl(source.uri)
    if (source.clipBytes <= 0) return url
    val whole = NSFileHandle.fileHandleForReadingFromURL(url, null) ?: return null
    val total = whole.seekToEndOfFile().toLong()
    whole.seekToFileOffset((total - source.clipBytes).coerceAtLeast(0).toULong())
    val clip = whole.readDataToEndOfFile()
    whole.closeFile()
    val out = NSURL.fileURLWithPath(NSTemporaryDirectory() + NSUUID().UUIDString + ".mp4")
    return out.takeIf { clip.writeToURL(it, atomically = true) }
}

/** A view that keeps the player's layer its own size. */
@OptIn(ExperimentalForeignApi::class)
private class PlayerView(private val video: AVPlayerLayer) : UIView(frame = CGRectZero.readValue()) {
    init {
        layer.addSublayer(video)
    }

    override fun layoutSubviews() {
        super.layoutSubviews()
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        video.frame = bounds
        CATransaction.commit()
    }
}

@OptIn(ExperimentalForeignApi::class)
@Composable
actual fun PlaybackSurface(playback: Playback, modifier: Modifier) {
    playback as AvPlayback
    UIKitView(
        factory = { PlayerView(playback.layer) },
        modifier = modifier,
        // The screen's own gestures stay Compose's: the view only shows.
        properties = UIKitInteropProperties(interactionMode = null),
    )
}
