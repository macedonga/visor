package com.macedonga.visor.desktop

import com.sun.jna.platform.win32.Advapi32Util
import com.sun.jna.platform.win32.WinReg
import java.io.File

/**
 * Visor among the programs the system opens when the person signs in. The system's own list is the truth: it is
 * read each time, since the person may take Visor off it in the system's settings.
 */
object Autostart {
    /** On the list, and whether it then opens [hidden], with no window. */
    data class State(val on: Boolean, val hidden: Boolean)

    // The installed app's own program. A run from the build has none, and cannot be opened by the system.
    private val program: String? = System.getProperty("jpackage.app-path")?.takeIf { File(it).isFile }

    val possible: Boolean get() = program != null

    fun read(): State = runCatching {
        when (Platform.os) {
            Os.WINDOWS -> {
                val line = if (Advapi32Util.registryValueExists(WinReg.HKEY_CURRENT_USER, RUN, NAME)) Advapi32Util.registryGetStringValue(WinReg.HKEY_CURRENT_USER, RUN, NAME) else null
                // Turned off in the system's own list of startup apps: an odd first byte.
                val off = Advapi32Util.registryValueExists(WinReg.HKEY_CURRENT_USER, APPROVED, NAME) &&
                    Advapi32Util.registryGetBinaryValue(WinReg.HKEY_CURRENT_USER, APPROVED, NAME).firstOrNull()?.let { it.toInt() and 1 == 1 } == true
                State(line != null && !off, line?.contains(HIDDEN) ?: true)
            }
            Os.MAC -> agent.takeIf { it.isFile }?.readText().let { State(it != null, it?.contains(HIDDEN) ?: true) }
            Os.LINUX -> entry.takeIf { it.isFile }?.readText().let { State(it != null && "Hidden=true" !in it, it?.contains(HIDDEN) ?: true) }
        }
    }.getOrDefault(State(false, true))

    /** Puts Visor on the list or takes it off. False when the system did not take it. */
    fun write(on: Boolean, hidden: Boolean): Boolean = runCatching {
        val program = program ?: return false
        when (Platform.os) {
            Os.WINDOWS -> {
                if (on) {
                    Advapi32Util.registrySetStringValue(WinReg.HKEY_CURRENT_USER, RUN, NAME, "\"$program\"" + if (hidden) " $HIDDEN" else "")
                    // Asked for here: what the system's list said before no longer holds.
                    if (Advapi32Util.registryValueExists(WinReg.HKEY_CURRENT_USER, APPROVED, NAME)) Advapi32Util.registryDeleteValue(WinReg.HKEY_CURRENT_USER, APPROVED, NAME)
                } else if (Advapi32Util.registryValueExists(WinReg.HKEY_CURRENT_USER, RUN, NAME)) {
                    Advapi32Util.registryDeleteValue(WinReg.HKEY_CURRENT_USER, RUN, NAME)
                }
            }
            Os.MAC -> if (on) {
                agent.parentFile.mkdirs()
                val words = listOfNotNull(program, HIDDEN.takeIf { hidden }).joinToString("") { "<string>${xml(it)}</string>" }
                agent.writeText(
                    """<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0"><dict><key>Label</key><string>$ID</string><key>ProgramArguments</key><array>$words</array><key>RunAtLoad</key><true/></dict></plist>
""",
                )
            } else agent.delete()
            Os.LINUX -> if (on) {
                entry.parentFile.mkdirs()
                entry.writeText("[Desktop Entry]\nType=Application\nName=Visor\nExec=\"$program\"${if (hidden) " $HIDDEN" else ""}\nX-GNOME-Autostart-enabled=true\n")
            } else entry.delete()
        }
        read().let { it.on == on && (!on || it.hidden == hidden) }
    }.getOrDefault(false)

    private fun xml(text: String) = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    /** The word the system opens Visor with for a start with no window. */
    const val HIDDEN = "--hidden"
    private const val NAME = "Visor"
    private const val ID = "com.macedonga.visor"
    private const val RUN = "Software\\Microsoft\\Windows\\CurrentVersion\\Run"
    private const val APPROVED = "Software\\Microsoft\\Windows\\CurrentVersion\\Explorer\\StartupApproved\\Run"
    private val home = File(System.getProperty("user.home"))
    private val agent = File(home, "Library/LaunchAgents/$ID.plist")
    private val entry = File(System.getenv("XDG_CONFIG_HOME")?.takeIf { it.isNotBlank() } ?: File(home, ".config").path, "autostart/visor.desktop")
}
