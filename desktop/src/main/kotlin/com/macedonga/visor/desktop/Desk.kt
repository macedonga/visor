package com.macedonga.visor.desktop

import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.platform.win32.COM.Unknown
import com.sun.jna.platform.win32.Guid
import com.sun.jna.platform.win32.Ole32
import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WTypes
import com.sun.jna.platform.win32.WinDef
import com.sun.jna.platform.win32.WinUser
import com.sun.jna.ptr.FloatByReference
import com.sun.jna.ptr.IntByReference
import com.sun.jna.ptr.PointerByReference
import com.sun.jna.win32.StdCallLibrary
import java.awt.Desktop
import java.awt.Toolkit
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection
import java.io.File
import java.net.URI
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/** A program a person starts by its name. [id] is what this system starts it by. */
class Program(val name: String, val id: String)

enum class MediaKey { PLAY, NEXT, PREVIOUS }

/**
 * What the assistant's tools do to this computer. Each says whether it was done. A check hands in one that only writes
 * down what it was asked.
 */
interface Desk {
    fun browse(address: String): Boolean

    /** The programs in the system's own list of them. It may take a second. */
    fun programs(): List<Program>
    fun start(program: Program): Boolean
    fun open(file: File): Boolean

    /** Presses a music key. False where this system gives no way to. */
    fun press(key: MediaKey): Boolean

    /** The volume, 0 to 100, or null where this system does not say. */
    fun volume(): Int?
    fun volume(level: Int): Boolean
    fun mute(on: Boolean): Boolean
    fun copy(text: String): Boolean

    /** The text on the clipboard, or null when it holds none. */
    fun copied(): String?

    /** Types [text] into the window in front. */
    fun type(text: String): Boolean
    fun notify(text: String)
    fun lock(): Boolean
    fun sleep(): Boolean

    companion object {
        val own: Desk by lazy {
            when (Platform.os) {
                Os.WINDOWS -> Windows()
                Os.MAC -> Mac()
                Os.LINUX -> Linux()
            }
        }
    }
}

/** What the three systems do alike. */
private abstract class Common : Desk {
    override fun browse(address: String) = Platform.browse(address)
    override fun open(file: File) = runCatching { Desktop.getDesktop().open(file) }.isSuccess
    override fun copy(text: String) = runCatching { Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(text), null) }.isSuccess
    override fun copied(): String? = runCatching { Toolkit.getDefaultToolkit().systemClipboard.getData(DataFlavor.stringFlavor) as? String }.getOrNull()
    override fun notify(text: String) = Platform.notify(text)

    /** What [command] printed, when it ended well in time. */
    protected fun said(vararg command: String, ms: Long = RUN_MS): String? = runCatching {
        val process = ProcessBuilder(*command).redirectErrorStream(true).start()
        process.outputStream.close()
        val text = process.inputStream.bufferedReader().use { it.readText() }
        if (!process.waitFor(ms, TimeUnit.MILLISECONDS)) {
            process.destroyForcibly()
            return null
        }
        text.takeIf { process.exitValue() == 0 }
    }.getOrNull()

    /** True when one of [commands] ended well: a system has several ways, and not all are installed. */
    protected fun any(vararg commands: List<String>): Boolean = commands.any { said(*it.toTypedArray()) != null }

    private companion object {
        const val RUN_MS = 8_000L
    }
}

private class Windows : Common() {
    // Every program the Start menu lists, with what the shell starts it by: the ones from the Store too.
    override fun programs(): List<Program> = said(
        "powershell.exe", "-NoProfile", "-NonInteractive", "-Command",
        "[Console]::OutputEncoding=[Text.Encoding]::UTF8; Get-StartApps | ForEach-Object { \$_.Name + [char]9 + \$_.AppID }",
        ms = 20_000,
    ).orEmpty().lines().mapNotNull { line ->
        val (name, id) = line.trim().split('\t').takeIf { it.size == 2 } ?: return@mapNotNull null
        Program(name, id).takeIf { name.isNotBlank() && id.isNotBlank() }
    }

    override fun start(program: Program) = runCatching { ProcessBuilder("explorer.exe", "shell:AppsFolder\\${program.id}").start() }.isSuccess

    override fun press(key: MediaKey) = keys(
        listOf(
            when (key) {
                MediaKey.PLAY -> 0xB3
                MediaKey.NEXT -> 0xB0
                MediaKey.PREVIOUS -> 0xB1
            } to 0,
        ),
    )

    // Each character as itself, whatever keyboard is set.
    override fun type(text: String) = text.chunked(TYPED).all { part -> keys(part.map { 0 to it.code }) }

    /** Each a virtual key, or a character when the key is 0: down, then up. */
    private fun keys(keys: List<Pair<Int, Int>>): Boolean = runCatching {
        @Suppress("UNCHECKED_CAST")
        val inputs = WinUser.INPUT().toArray(keys.size * 2) as Array<WinUser.INPUT>
        keys.forEachIndexed { i, (key, char) ->
            for (up in 0..1) inputs[i * 2 + up].apply {
                type = WinDef.DWORD(WinUser.INPUT.INPUT_KEYBOARD.toLong())
                input.setType("ki")
                input.ki.wVk = WinDef.WORD(key.toLong())
                input.ki.wScan = WinDef.WORD(char.toLong())
                input.ki.dwFlags = WinDef.DWORD(((if (key == 0) WinUser.KEYBDINPUT.KEYEVENTF_UNICODE else 0) or (if (up == 1) WinUser.KEYBDINPUT.KEYEVENTF_KEYUP else 0)).toLong())
            }
        }
        User32.INSTANCE.SendInput(WinDef.DWORD(inputs.size.toLong()), inputs, inputs[0].size()).toInt() == inputs.size
    }.getOrDefault(false)

    override fun volume(): Int? = sound { FloatByReference().let { level -> if (it.ask(GET_LEVEL, level) == 0) (level.value * 100).roundToInt() else null } }
    override fun volume(level: Int) = sound { it.ask(SET_LEVEL, level.coerceIn(0, 100) / 100f, null) == 0 } == true
    override fun mute(on: Boolean) = sound { it.ask(SET_MUTE, if (on) 1 else 0, null) == 0 } == true

    private class Com(pointer: Pointer) : Unknown(pointer) {
        fun ask(index: Int, vararg with: Any?): Int = _invokeNativeInt(index, arrayOf(pointer, *with))
    }

    /** The volume of what the system plays through now, for as long as [use] takes. */
    private fun <T> sound(use: (Com) -> T?): T? = runCatching {
        val began = Ole32.INSTANCE.CoInitializeEx(null, Ole32.COINIT_MULTITHREADED).toInt()
        try {
            val found = PointerByReference()
            if (Ole32.INSTANCE.CoCreateInstance(DEVICES, null, WTypes.CLSCTX_ALL, DEVICES_AS, found).toInt() != 0) return null
            val devices = Com(found.value)
            try {
                val device = PointerByReference()
                if (devices.ask(DEFAULT_DEVICE, PLAYING, MULTIMEDIA, device) != 0) return null
                val speaker = Com(device.value)
                try {
                    val volume = PointerByReference()
                    if (speaker.ask(ACTIVATE, Guid.REFIID(VOLUME), WTypes.CLSCTX_ALL, null, volume) != 0) return null
                    val level = Com(volume.value)
                    try {
                        use(level)
                    } finally {
                        level.Release()
                    }
                } finally {
                    speaker.Release()
                }
            } finally {
                devices.Release()
            }
        } finally {
            // A thread that some other part set up its own way is left as it was.
            if (began >= 0) Ole32.INSTANCE.CoUninitialize()
        }
    }.getOrNull()

    override fun lock() = runCatching { User32.INSTANCE.LockWorkStation().booleanValue() }.getOrDefault(false)

    private interface Power : StdCallLibrary {
        fun SetSuspendState(hibernate: Boolean, force: Boolean, noWake: Boolean): Boolean
    }

    override fun sleep() = runCatching { Native.load("powrprof", Power::class.java).SetSuspendState(false, false, false) }.getOrDefault(false)

    private companion object {
        const val TYPED = 200
        val DEVICES = Guid.CLSID("{BCDE0395-E52F-467C-8E3D-C4579291692E}")
        val DEVICES_AS = Guid.IID("{A95664D2-9614-4F35-A746-DE8DB63617E6}")
        val VOLUME = Guid.IID("{5CDF2C82-841E-4546-9722-0CF74078229A}")

        // Where each call sits in its interface, after the three every one of them starts with.
        const val DEFAULT_DEVICE = 4
        const val ACTIVATE = 3
        const val SET_LEVEL = 7
        const val GET_LEVEL = 9
        const val SET_MUTE = 14
        const val PLAYING = 0
        const val MULTIMEDIA = 1
    }
}

private class Mac : Common() {
    override fun programs(): List<Program> = FOLDERS.map { File(it.replace("~", System.getProperty("user.home"))) }.flatMap { folder ->
        folder.listFiles().orEmpty().filter { it.name.endsWith(".app") }.map { Program(it.name.removeSuffix(".app"), it.path) }
    }

    override fun start(program: Program) = said("open", "-a", program.id) != null

    // The system gives a program no way to press them without the person's leave to control the computer.
    override fun press(key: MediaKey) = false
    override fun volume(): Int? = said("osascript", "-e", "output volume of (get volume settings)")?.trim()?.toIntOrNull()
    override fun volume(level: Int) = said("osascript", "-e", "set volume output volume ${level.coerceIn(0, 100)}") != null
    override fun mute(on: Boolean) = said("osascript", "-e", "set volume output muted $on") != null

    // Asks the person once for leave to control the computer, and types nothing until they give it.
    override fun type(text: String) =
        said("osascript", "-e", "tell application \"System Events\" to keystroke \"${text.replace("\\", "\\\\").replace("\"", "\\\"")}\"") != null

    override fun lock() = said("pmset", "displaysleepnow") != null
    override fun sleep() = said("pmset", "sleepnow") != null

    private companion object {
        val FOLDERS = listOf("/Applications", "/Applications/Utilities", "/System/Applications", "/System/Applications/Utilities", "~/Applications")
    }
}

private class Linux : Common() {
    // What the menus list: each a file that names a program and how it starts.
    override fun programs(): List<Program> {
        val home = System.getProperty("user.home")
        val shared = (System.getenv("XDG_DATA_DIRS")?.takeIf { it.isNotBlank() } ?: "/usr/local/share:/usr/share").split(':')
        return (listOf("$home/.local/share") + shared).distinct().flatMap { File(it, "applications").listFiles().orEmpty().toList() }
            .filter { it.name.endsWith(".desktop") }.distinctBy { it.name }.mapNotNull { file ->
                val lines = runCatching { file.readLines() }.getOrNull() ?: return@mapNotNull null
                val entry = lines.dropWhile { it.trim() != "[Desktop Entry]" }.drop(1).takeWhile { !it.startsWith("[") }
                fun value(key: String) = entry.firstOrNull { it.startsWith("$key=") }?.substringAfter('=')?.trim()
                if (value("NoDisplay") == "true" || value("Hidden") == "true" || value("Type") != "Application") return@mapNotNull null
                value("Name")?.takeIf { it.isNotBlank() }?.let { Program(it, file.path) }
            }
    }

    override fun start(program: Program) =
        any(listOf("gio", "launch", program.id), listOf("gtk-launch", File(program.id).name.removeSuffix(".desktop")))

    override fun press(key: MediaKey) = said(
        "playerctl",
        when (key) {
            MediaKey.PLAY -> "play-pause"
            MediaKey.NEXT -> "next"
            MediaKey.PREVIOUS -> "previous"
        },
    ) != null

    override fun volume(): Int? =
        said("wpctl", "get-volume", "@DEFAULT_AUDIO_SINK@")?.let { Regex("""\d+\.\d+""").find(it)?.value?.toDoubleOrNull()?.let { level -> (level * 100).roundToInt() } }
            ?: said("pactl", "get-sink-volume", "@DEFAULT_SINK@")?.let { Regex("""(\d+)%""").find(it)?.groupValues?.get(1)?.toIntOrNull() }

    override fun volume(level: Int) = level.coerceIn(0, 100).let {
        any(listOf("wpctl", "set-volume", "@DEFAULT_AUDIO_SINK@", "%.2f".format(java.util.Locale.ROOT, it / 100.0)), listOf("pactl", "set-sink-volume", "@DEFAULT_SINK@", "$it%"))
    }

    override fun mute(on: Boolean) = (if (on) "1" else "0").let {
        any(listOf("wpctl", "set-mute", "@DEFAULT_AUDIO_SINK@", it), listOf("pactl", "set-sink-mute", "@DEFAULT_SINK@", it))
    }

    override fun type(text: String) = any(listOf("wtype", "--", text), listOf("xdotool", "type", "--clearmodifiers", "--", text))
    override fun lock() = any(listOf("loginctl", "lock-session"), listOf("xdg-screensaver", "lock"))
    override fun sleep() = said("systemctl", "suspend") != null
}

/** An address a browser opens: the web's own two kinds and nothing else. A bare name gets https. */
internal fun webAddress(text: String): URI? {
    val trimmed = text.trim()
    val whole = if ("://" in trimmed) trimmed else "https://$trimmed"
    val uri = runCatching { URI(whole) }.getOrNull() ?: return null
    return uri.takeIf { (it.scheme.equals("http", true) || it.scheme.equals("https", true)) && !it.host.isNullOrBlank() }
}
