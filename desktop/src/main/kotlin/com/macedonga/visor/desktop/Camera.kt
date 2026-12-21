package com.macedonga.visor.desktop

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.WString
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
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
     * Its switch is on, and it is listed among the computer's cameras: [unlisted] when the computer did not take it,
     * so no program finds it. [watched] while a program takes pictures from it; [blind] when this computer has no
     * decoder for what the glasses send, so the camera stays black.
     */
    data class On(val watched: Boolean = false, val blind: Boolean = false, val unlisted: Boolean = false) : CameraState
}

/**
 * The glasses' live picture as a camera of this computer, the kind a call or a recorder lists. A small library does
 * it: Visor hands it the pictures as the glasses encoded them, it decodes them with the system's decoder, and the
 * same library, loaded by the program that opens the camera, gives them out. While the Live is off the camera is black.
 *
 * It is listed for this person only, so no administrator is asked. Pictures only: a camera carries no sound.
 *
 * That list has one place for it, shared by every Visor the person runs, a `--fake` one included. So a Visor takes
 * away only a listing of its own, and one whose switch is on looks at the list each second: what is on the screen is
 * what the list holds, not what was asked for.
 */
class Camera(private val prefs: Prefs, dir: File, private val scope: CoroutineScope, private val log: (String) -> Unit) {
    @Suppress("FunctionName")
    private interface Lib : Library {
        fun visorcam_register(name: WString): Int
        fun visorcam_unregister(): Int
        fun visorcam_registered(): Int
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
        if (on) _state.value = CameraState.On()
        lane.execute {
            // Listed again each start: an update moves the library.
            if (on) list(lib, "listed") else unlist(lib)
        }
        scope.launch {
            while (true) {
                delay(WATCH_MS)
                if (_state.value !is CameraState.On) continue
                // Whatever took it off the list, it goes back for as long as its switch is on.
                if (lib.visorcam_registered() == GONE) {
                    lane.execute { if (_state.value is CameraState.On && lib.visorcam_registered() == GONE) list(lib, "was off the list, listed again") }
                }
                val watched = lib.visorcam_watched() == 1
                _state.update { (it as? CameraState.On)?.copy(watched = watched) ?: it }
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
                list(lib, "listed")
                coming?.let { ready(lib, it) }
            } else {
                shut(lib)
                if (unlist(lib)) {
                    log("Camera: off the list")
                    return@execute
                }
                // Still there: the switch goes back to what is so.
                prefs.change { it.copy(camera = true) }
                _state.value = CameraState.On()
                coming?.let { ready(lib, it) }
            }
        }
    }

    /** Puts the camera on the list and looks whether it is there. Each way it goes is said once. */
    private fun list(lib: Lib, done: String) {
        val answer = lib.visorcam_register(WString(NAME))
        val listed = answer == 0 && lib.visorcam_registered() != GONE
        val before = _state.value as? CameraState.On ?: return
        if (listed) log("Camera: $done") else if (!before.unlisted) log("Camera: could not be listed ($answer)")
        _state.update { (it as? CameraState.On)?.copy(unlisted = !listed) ?: it }
    }

    /** Takes this Visor's listing away, and one whose library is gone. False when its own is still there after that. */
    private fun unlist(lib: Lib): Boolean {
        // Another Visor of the person's listed it: it is that one's to take away.
        if (lib.visorcam_registered() == OTHER) return true
        lib.visorcam_unregister()
        if (lib.visorcam_registered() != OWN) return true
        log("Camera: could not be taken off the list")
        return false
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
        _state.update { (it as? CameraState.On)?.copy(blind = now) ?: it }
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

        // How the library finds the camera on the list.
        const val GONE = 0
        const val OWN = 1
        const val OTHER = 2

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
