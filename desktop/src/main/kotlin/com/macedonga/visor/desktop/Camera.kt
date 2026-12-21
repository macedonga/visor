package com.macedonga.visor.desktop

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.WString
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/** How the camera other programs list is, on this computer. */
sealed interface CameraState {
    /** This computer cannot have one: not built for this system. */
    data object None : CameraState

    data object Off : CameraState

    /**
     * Listed among the computer's cameras. [watched] while a program takes pictures from it; [blind] when this
     * computer has no decoder for what the glasses send, so the camera stays black.
     */
    data class On(val watched: Boolean = false, val blind: Boolean = false) : CameraState
}

/**
 * The glasses' live picture as a camera of this computer, the kind a call or a recorder lists. A small library does
 * it: Visor hands it the pictures as the glasses encoded them, it decodes them with the system's decoder, and the
 * same library, loaded by the program that opens the camera, gives them out. While the Live is off the camera is black.
 *
 * It is listed for this person only, so no administrator is asked. Pictures only: a camera carries no sound.
 */
class Camera(private val prefs: Prefs, dir: File, private val scope: CoroutineScope, private val log: (String) -> Unit) {
    @Suppress("FunctionName")
    private interface Lib : Library {
        fun visorcam_register(name: WString): Int
        fun visorcam_unregister(): Int
        fun visorcam_open(hevc: Int, width: Int, height: Int): Int
        fun visorcam_feed(unit: ByteArray, length: Int, micros: Long): Int
        fun visorcam_close()
        fun visorcam_watched(): Int
        fun visorcam_why(): Int
    }

    private class Coming(val hevc: Boolean, val width: Int, val height: Int)

    private val lib: Lib? = load(dir)
    private val _state = MutableStateFlow<CameraState>(if (lib == null) CameraState.None else CameraState.Off)
    val state: StateFlow<CameraState> = _state.asStateFlow()

    // The library's decoder is one thread's: everything it is asked goes through this one.
    private val lane = Executors.newSingleThreadExecutor { Thread(it, "visor-camera").apply { isDaemon = true } }
    private val queued = AtomicInteger()

    // Only the lane reads and writes these.
    private var coming: Coming? = null
    private var open = false
    private var failed = 0

    // Behind, or just opened: nothing is decoded until a picture that needs none before it.
    @Volatile
    private var skipping = true

    fun start() {
        val lib = lib ?: return
        val on = prefs.value.value.camera
        lane.execute {
            // Listed again each start: an update moves the library.
            if (on) lib.visorcam_register(WString(NAME)) else lib.visorcam_unregister()
        }
        if (on) _state.value = CameraState.On()
        scope.launch {
            while (true) {
                delay(WATCH_MS)
                val now = _state.value as? CameraState.On ?: continue
                val watched = lib.visorcam_watched() == 1
                if (watched != now.watched) _state.value = (_state.value as? CameraState.On ?: continue).copy(watched = watched)
            }
        }
    }

    /** Lists the camera, or takes it off the list. */
    fun set(on: Boolean) {
        val lib = lib ?: return
        prefs.change { it.copy(camera = on) }
        _state.value = if (on) CameraState.On() else CameraState.Off
        lane.execute {
            if (on) {
                val listed = lib.visorcam_register(WString(NAME))
                log(if (listed == 0) "Camera: listed" else "Camera: could not be listed ($listed)")
                coming?.let { ready(lib, it) }
            } else {
                shut(lib)
                lib.visorcam_unregister()
                log("Camera: off the list")
            }
        }
    }

    /** The Live sends [hevc] or H.264 pictures of this size from now on. */
    fun begin(hevc: Boolean, width: Int?, height: Int?) {
        val lib = lib ?: return
        lane.execute {
            val next = Coming(hevc, width ?: 0, height ?: 0)
            coming = next
            if (_state.value is CameraState.On) ready(lib, next)
        }
    }

    /** One picture as the glasses encoded it, with its start codes; [key] when it needs none before it. */
    fun picture(unit: ByteArray, micros: Long, key: Boolean) {
        val lib = lib ?: return
        if (_state.value !is CameraState.On) return
        if (skipping) {
            if (!key) return
            skipping = false
        }
        // The decoder is slower than the camera: what waits is dropped whole, and it goes on from the next such picture.
        if (queued.get() >= QUEUE) {
            skipping = true
            return
        }
        queued.incrementAndGet()
        lane.execute {
            try {
                if (!open) return@execute
                if (lib.visorcam_feed(unit, unit.size, micros) >= 0) {
                    failed = 0
                } else if (++failed == BLIND_AFTER) {
                    log("Camera: the decoder takes none of the pictures (${"%08x".format(lib.visorcam_why())})")
                    blind(true)
                }
            } finally {
                queued.decrementAndGet()
            }
        }
    }

    /** The Live is over: the camera is black again. */
    fun end() {
        val lib = lib ?: return
        lane.execute {
            coming = null
            shut(lib)
        }
    }

    private fun ready(lib: Lib, from: Coming) {
        val answer = lib.visorcam_open(if (from.hevc) 1 else 0, from.width, from.height)
        open = answer == 0
        failed = 0
        skipping = true
        if (!open) log("Camera: no decoder for ${if (from.hevc) "HEVC" else "H.264"} on this computer ($answer, ${"%08x".format(lib.visorcam_why())})")
        blind(!open)
    }

    private fun shut(lib: Lib) {
        if (open) lib.visorcam_close()
        open = false
        blind(false)
    }

    private fun blind(now: Boolean) {
        val on = _state.value as? CameraState.On ?: return
        if (on.blind != now) _state.value = on.copy(blind = now)
    }

    /** Before the app goes: nothing of the last picture stays on the camera. */
    fun close() {
        val lib = lib ?: return
        runCatching { lane.submit { shut(lib) }.get(CLOSE_MS, java.util.concurrent.TimeUnit.MILLISECONDS) }
    }

    private companion object {
        const val NAME = "Visor"
        const val WATCH_MS = 1_000L
        const val CLOSE_MS = 1_500L

        // Half a second of pictures waiting for the decoder.
        const val QUEUE = 15
        const val BLIND_AFTER = 45

        /**
         * The library out of the app and into [dir], under a name that changes with its contents: a program that has
         * the camera open keeps the old file busy, and an update must not wait for it.
         */
        fun load(dir: File): Lib? {
            if (Platform.os != Os.WINDOWS || System.getProperty("os.arch") != "amd64") return null
            return runCatching {
                val bytes = Camera::class.java.getResourceAsStream("/native/visorcam.dll")?.use { it.readBytes() } ?: return null
                val mark = MessageDigest.getInstance("SHA-1").digest(bytes).take(4).joinToString("") { "%02x".format(it) }
                val home = File(dir, "camera").apply { mkdirs() }
                val file = File(home, "visorcam-$mark.dll")
                if (!file.isFile || file.length() != bytes.size.toLong()) file.writeBytes(bytes)
                home.listFiles { other -> other.name.startsWith("visorcam-") && other.name != file.name }?.forEach { it.delete() }
                Native.load(file.absolutePath, Lib::class.java)
            }.getOrNull()
        }
    }
}
