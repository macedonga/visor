package com.macedonga.visor.media

import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.macedonga.visor.core.media.Screencast
import com.macedonga.visor.core.media.ScreencastPhase
import com.macedonga.visor.core.media.ScreencastState
import com.macedonga.visor.log.EventLog
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

@HiltViewModel
class MirrorModel @Inject constructor(val screencast: Screencast, private val log: EventLog) : ViewModel(), PhoneMirror {
    // The decoder is touched on this one thread only.
    private val decoding = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1))
    private var decoder: MirrorDecoder? = null

    private val feed = decoding.launch { screencast.frames.collect { decoder?.feed(it) } }

    init {
        viewModelScope.launch {
            screencast.state.collect { s ->
                when (s.phase) {
                    ScreencastPhase.FAILED -> log.add("Mirror failed: ${s.fault} ${s.detail}".trim())
                    ScreencastPhase.LIVE -> log.add("Mirror live")
                    else -> Unit
                }
            }
        }
    }

    /** The surface the picture goes to, or null when it is gone. */
    fun attach(surface: Surface?) {
        decoding.launch {
            decoder?.release()
            decoder = surface?.let { MirrorDecoder(it) }
        }
    }

    override val state: StateFlow<ScreencastState> = screencast.state

    override fun start() = screencast.start()

    override fun stop() = screencast.stop()

    @Composable
    override fun Picture(modifier: Modifier) {
        AndroidView(
            modifier = modifier,
            factory = { context ->
                SurfaceView(context).apply {
                    holder.addCallback(object : SurfaceHolder.Callback {
                        override fun surfaceCreated(holder: SurfaceHolder) = attach(holder.surface)
                        override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit
                        override fun surfaceDestroyed(holder: SurfaceHolder) = attach(null)
                    })
                }
            },
        )
    }

    override fun onCleared() {
        decoding.launch { decoder?.release(); decoder = null }
        feed.cancel()
    }
}

/** The Display's screen, on the phone: the shared page over the screencast. */
@Composable
fun MirrorScreen(model: MirrorModel = hiltViewModel()) = MirrorPage(model)
