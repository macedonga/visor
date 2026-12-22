package com.macedonga.visor.shared

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.UIKitInteropProperties
import androidx.compose.ui.viewinterop.UIKitView
import com.macedonga.visor.core.media.MirrorLayer
import com.macedonga.visor.core.media.Screencast
import com.macedonga.visor.core.media.ScreencastPhase
import com.macedonga.visor.media.PhoneMirror
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** The Display's screen on an iPhone: the screencast both phones run, drawn by a layer that decodes its H.264. */
class IosMirror(private val screencast: Screencast, log: (String) -> Unit, scope: CoroutineScope) : PhoneMirror {
    override val state = screencast.state

    init {
        scope.launch {
            screencast.state.collect { s ->
                when (s.phase) {
                    ScreencastPhase.FAILED -> log("Mirror failed: ${s.fault} ${s.detail}".trim())
                    ScreencastPhase.LIVE -> log("Mirror live")
                    else -> Unit
                }
            }
        }
    }

    override fun start() = screencast.start()

    override fun stop() = screencast.stop()

    @Composable
    override fun Picture(modifier: Modifier) {
        val screen = remember { MirrorLayer(screencast.frames) }
        DisposableEffect(screen) { onDispose { screen.release() } }
        UIKitView(factory = { LayerHost(screen.layer) }, modifier = modifier, properties = UIKitInteropProperties(interactionMode = null))
    }
}
