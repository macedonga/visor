package com.macedonga.visor.desktop

import com.sun.jna.platform.win32.KnownFolders
import com.sun.jna.platform.win32.Shell32Util
import java.awt.Desktop
import java.awt.SystemTray
import java.awt.Toolkit
import java.awt.TrayIcon
import java.io.File
import java.net.InetAddress
import java.net.URI

enum class Os { WINDOWS, MAC, LINUX }

/** What differs between the three systems: where things are kept and how a folder opens. */
object Platform {
    val os: Os = System.getProperty("os.name").orEmpty().lowercase().let {
        when {
            "win" in it -> Os.WINDOWS
            "mac" in it || "darwin" in it -> Os.MAC
            else -> Os.LINUX
        }
    }

    private val home = File(System.getProperty("user.home"))

    /** The link's key, the phone, the preferences and the list of what was imported. */
    val data: File = when (os) {
        Os.WINDOWS -> File(System.getenv("APPDATA")?.takeIf { it.isNotBlank() } ?: File(home, "AppData/Roaming").path, "Visor")
        Os.MAC -> File(home, "Library/Application Support/Visor")
        Os.LINUX -> File(System.getenv("XDG_CONFIG_HOME")?.takeIf { it.isNotBlank() } ?: File(home, ".config").path, "visor")
    }

    /** Files that can be made again: the photos and videos fetched to look at. The system may empty it. */
    val cache: File = when (os) {
        Os.WINDOWS -> File(System.getenv("LOCALAPPDATA")?.takeIf { it.isNotBlank() } ?: File(home, "AppData/Local").path, "Visor/Cache")
        Os.MAC -> File(home, "Library/Caches/Visor")
        Os.LINUX -> File(System.getenv("XDG_CACHE_HOME")?.takeIf { it.isNotBlank() } ?: File(home, ".cache").path, "visor")
    }

    /** The person's Pictures folder, wherever the system keeps it. */
    val pictures: File by lazy {
        val known = when (os) {
            // OneDrive and the like move it.
            Os.WINDOWS -> runCatching { Shell32Util.getKnownFolderPath(KnownFolders.FOLDERID_Pictures) }.getOrNull()
            Os.LINUX -> runCatching {
                ProcessBuilder("xdg-user-dir", "PICTURES").redirectErrorStream(true).start().inputStream.bufferedReader().readLine()
            }.getOrNull()
            Os.MAC -> null
        }
        known?.takeIf { it.isNotBlank() }?.let(::File)?.takeIf { it != home } ?: File(home, "Pictures")
    }

    /** Where a file the person asked for is put, to be found again. */
    val downloads: File by lazy { known(KnownFolders.FOLDERID_Downloads, "DOWNLOAD", "Downloads") }

    val desktop: File by lazy { known(KnownFolders.FOLDERID_Desktop, "DESKTOP", "Desktop") }

    val documents: File by lazy { known(KnownFolders.FOLDERID_Documents, "DOCUMENTS", "Documents") }

    private fun known(windows: com.sun.jna.platform.win32.Guid.GUID, linux: String, plain: String): File {
        val path = when (os) {
            Os.WINDOWS -> runCatching { Shell32Util.getKnownFolderPath(windows) }.getOrNull()
            Os.LINUX -> runCatching {
                ProcessBuilder("xdg-user-dir", linux).redirectErrorStream(true).start().inputStream.bufferedReader().readLine()
            }.getOrNull()
            Os.MAC -> null
        }
        return path?.takeIf { it.isNotBlank() }?.let(::File)?.takeIf { it != home } ?: File(home, plain)
    }

    val computerName: String by lazy {
        (System.getenv("COMPUTERNAME") ?: System.getenv("HOSTNAME") ?: runCatching { InetAddress.getLocalHost().hostName }.getOrNull())
            ?.substringBefore('.')?.takeIf { it.isNotBlank() } ?: "Computer"
    }

    val osName: String = when (os) {
        Os.WINDOWS -> "windows"
        Os.MAC -> "macos"
        Os.LINUX -> "linux"
    }

    /** Opens [folder] in the system's file manager. */
    fun show(folder: File) {
        runCatching {
            folder.mkdirs()
            Desktop.getDesktop().open(folder)
        }
    }

    /** Opens [file] in its folder, with the file picked where the system can do that. */
    fun reveal(file: File) {
        runCatching {
            when (os) {
                Os.WINDOWS -> ProcessBuilder("explorer.exe", "/select,", file.absolutePath).start()
                Os.MAC -> ProcessBuilder("open", "-R", file.absolutePath).start()
                Os.LINUX -> Desktop.getDesktop().open(file.parentFile)
            }
        }
    }

    /** Opens [file] with whatever the system opens it with. */
    fun open(file: File) {
        runCatching { Desktop.getDesktop().open(file) }
    }

    /** Opens [address] in the browser. False when this system has no way to. */
    fun browse(address: String): Boolean = runCatching { Desktop.getDesktop().browse(URI(address)) }.isSuccess

    /** A notice from the system, signed Visor. Best effort: a system without a way to show one shows none. */
    fun notify(text: String) {
        runCatching {
            when (os) {
                Os.MAC -> ProcessBuilder("osascript", "-e", "display notification \"${script(text)}\" with title \"Visor\"").start()
                Os.LINUX -> ProcessBuilder("notify-send", "--app-name=Visor", "Visor", text).start()
                Os.WINDOWS -> {
                    if (!SystemTray.isSupported()) return
                    val tray = SystemTray.getSystemTray()
                    val picture = Toolkit.getDefaultToolkit().createImage(Platform::class.java.getResource("/icon.png"))
                    // Windows shows a notice only from an icon in the tray: it is there for as long as the notice is.
                    val icon = TrayIcon(picture, "Visor").apply { isImageAutoSize = true }
                    tray.add(icon)
                    icon.displayMessage("Visor", text, TrayIcon.MessageType.NONE)
                    Thread {
                        Thread.sleep(NOTICE_MS)
                        tray.remove(icon)
                    }.apply { isDaemon = true }.start()
                }
            }
        }
    }

    // Inside an AppleScript string.
    private fun script(text: String) = text.replace("\\", "\\\\").replace("\"", "\\\"")

    private const val NOTICE_MS = 9_000L

    /** The app's version: the release tag's, or "dev". */
    val version: String by lazy {
        Platform::class.java.getResourceAsStream("/visor-version.txt")?.use { it.readBytes().decodeToString().trim() }.orEmpty().ifEmpty { "dev" }
    }
}
