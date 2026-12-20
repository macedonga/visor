package com.macedonga.visor.desktop

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.platform.win32.WinDef.HWND
import com.sun.jna.ptr.IntByReference
import com.sun.jna.win32.StdCallLibrary
import java.awt.Window
import java.io.File
import java.io.RandomAccessFile
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.channels.FileLock
import javax.swing.JFrame
import kotlin.concurrent.thread

/** The window's frame is the system's own, so it snaps, resizes and shadows as every window does; only its colour is Visor's. */
object Chrome {
    private interface Dwm : StdCallLibrary {
        fun DwmSetWindowAttribute(window: HWND, attribute: Int, value: IntByReference, size: Int): Int
    }

    fun dress(window: Window, handle: Long) {
        when (Platform.os) {
            Os.WINDOWS -> runCatching {
                val dwm = Native.load("dwmapi", Dwm::class.java)
                val hwnd = HWND(Pointer(handle))
                // A dark frame, then the title bar and its border in the canvas black (Windows 11; 10 keeps its dark grey).
                dwm.DwmSetWindowAttribute(hwnd, DARK_MODE, IntByReference(1), 4)
                dwm.DwmSetWindowAttribute(hwnd, CAPTION_COLOR, IntByReference(BLACK), 4)
                dwm.DwmSetWindowAttribute(hwnd, BORDER_COLOR, IntByReference(BORDER), 4)
            }
            Os.MAC -> (window as? JFrame)?.rootPane?.apply {
                // The content runs under the title bar; the three buttons stay the system's.
                putClientProperty("apple.awt.fullWindowContent", true)
                putClientProperty("apple.awt.transparentTitleBar", true)
                putClientProperty("apple.awt.windowTitleVisible", false)
            }
            Os.LINUX -> Unit
        }
    }

    /** Room at the top of the window for the buttons the content runs under. */
    val inset: Dp = if (Platform.os == Os.MAC) 28.dp else 0.dp

    private const val DARK_MODE = 20
    private const val BORDER_COLOR = 34
    private const val CAPTION_COLOR = 35
    private const val BLACK = 0x000000
    private const val BORDER = 0x1F1D1D
}

/**
 * One Visor per person. The first holds a lock and listens on this computer only; a second one asks the first to come
 * forward and leaves.
 */
class Single private constructor(private val lock: FileLock, private val door: ServerSocket) {
    fun listen(show: () -> Unit) {
        thread(isDaemon = true, name = "visor-single") {
            while (!door.isClosed) {
                runCatching { door.accept().use { it.getInputStream().read() } }.onSuccess { show() }
            }
        }
    }

    companion object {
        /** This run's claim, or null when another Visor already runs: it was asked to show itself. */
        fun claim(dir: File): Single? {
            dir.mkdirs()
            val file = File(dir, "running")
            val held = RandomAccessFile(file, "rw")
            val lock = runCatching { held.channel.tryLock() }.getOrNull()
            if (lock == null) {
                runCatching {
                    val port = held.readLine()?.trim()?.toIntOrNull() ?: return@runCatching
                    Socket(InetAddress.getLoopbackAddress(), port).use { it.getOutputStream().write(1) }
                }
                held.close()
                return null
            }
            // Loopback only: no firewall asks about it.
            val door = ServerSocket(0, 4, InetAddress.getLoopbackAddress())
            held.setLength(0)
            held.writeBytes("${door.localPort}\n")
            return Single(lock, door)
        }
    }
}
