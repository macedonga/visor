package com.macedonga.visor.desktop.stage

import com.macedonga.visor.core.design.stage.Model
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.jetbrains.skia.Image
import java.util.concurrent.atomic.AtomicReference
import org.lwjgl.opengl.GL33C as G

/**
 * The pair drawn live, off screen, on a thread of its own: frames go in, pictures come out. One for the app. Where
 * OpenGL is missing it says so, and the Home shows the pair from its pictures instead.
 */
object LiveStage {
    enum class State { STARTING, READY, GONE }

    internal class Shot(val image: Image, val frame: Frame)

    private val _state = MutableStateFlow(State.STARTING)
    val state: StateFlow<State> = _state
    private val asked = AtomicReference<Frame?>()
    private val done = AtomicReference<Shot?>()
    private val wake = Object()
    private var thread: Thread? = null

    /** Loads the model and gets ready to draw. Asked for early, so the Home does not wait for it. */
    @Synchronized
    fun start(log: (String) -> Unit) {
        if (thread != null) return
        thread = Thread({ run(log) }, "visor-stage").apply {
            isDaemon = true
            start()
        }
    }

    /** The picture wanted next. Only the newest ask is drawn. */
    internal fun ask(frame: Frame) {
        asked.set(frame)
        synchronized(wake) { wake.notifyAll() }
    }

    /** The newest picture drawn, once. Whoever takes it closes it. */
    internal fun take(): Shot? = done.getAndSet(null)

    private fun run(log: (String) -> Unit) {
        try {
            val context = Context()
            try {
                val file = LiveStage::class.java.getResourceAsStream("/glasses.glb")?.use { it.readBytes() } ?: error("no model")
                val renderer = Renderer(Model(file))
                log("Stage: the pair is drawn by ${G.glGetString(G.GL_RENDERER)}")
                _state.value = State.READY
                while (true) {
                    val frame = next()
                    done.getAndSet(Shot(renderer.draw(frame), frame))?.image?.close()
                }
            } finally {
                context.close()
            }
        } catch (e: InterruptedException) {
            _state.value = State.GONE
        } catch (e: Throwable) {
            // No OpenGL 3.3, no driver, a library that does not load: the pair is shown from its pictures.
            log("Stage: the pair is not drawn live: ${e.message ?: e.javaClass.simpleName}")
            _state.value = State.GONE
        }
    }

    private fun next(): Frame {
        while (true) {
            asked.getAndSet(null)?.let { return it }
            synchronized(wake) { if (asked.get() == null) wake.wait() }
        }
    }
}
