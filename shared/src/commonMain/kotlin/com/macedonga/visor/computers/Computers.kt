package com.macedonga.visor.computers

import com.macedonga.visor.core.link.Peer
import com.macedonga.visor.kit.protocol.Scope

/** Visor on a computer, as either phone's door for it sees it. */
object Computers {
    /** The uid a linked computer's calls carry, next to the network door's -1 and a web app's -2. */
    const val UID = -3

    /**
     * What a linked computer may do: see the glasses, switch pairs, bring captures over, change settings, and
     * offer the assistant its tools.
     */
    val SCOPES: Set<Scope> = setOf(Scope.STATE, Scope.PAIRS, Scope.CAMERA, Scope.SETTINGS, Scope.ASSISTANT)

    /**
     * What the assistant's model is told about the computers while none can be asked: nothing while one offers its
     * tools. [offering] names the ones that do.
     */
    fun note(linked: List<Peer>, connected: Set<String>, offering: Set<String>): String {
        val here = linked.filter { it.id in connected }
        fun named(peers: List<Peer>, between: String) = peers.joinToString(between) { it.name }
        return when {
            linked.isEmpty() -> " No computer is connected to Visor. If the wearer asks for something on a computer, say that none is connected."
            here.isEmpty() -> " The wearer's computer ${named(linked, " or ")} is not connected now: it is off, asleep, on another network, or " +
                "Visor is closed on it. If they ask for something on it, say so briefly."
            here.none { it.name in offering } -> " The wearer's computer ${named(here, " and ")} is connected but offers the assistant nothing: " +
                "the assistant may be switched off in Visor's preferences on it. If they ask for something on it, say so briefly."
            else -> ""
        }
    }

    /**
     * For a computer's diagnostics file: the event log's lines about the glasses' link, their media and settings, and
     * the door. A line about anything else stays on the phone: what the assistant heard, a call, a message.
     */
    fun reported(lines: List<String>): List<String> = lines.filter { line -> REPORTED.any { line.startsWith(it, STAMP) } }.takeLast(REPORT_LINES)

    // A line of the event log opens with its time, "12:34:56.789  ", and then says what it is about.
    private const val STAMP = 14
    private const val REPORT_LINES = 1000
    private val REPORTED = listOf(
        "Computers: ", "Kit: ", "Glasses: ", "Glasses build: ", "No glasses", "Link: ", "Link handshake: ", "Reason: ", "Connect failed: ",
        "Verdict: ", "Device status", "Hinge: ", "Charging: ", "Power: ", "Warning: ", "LE: ", "Wi-Fi link: ", "Media: ", "Albums: ",
        "Pictures: ", "Fetch: ", "Settings: ", "Live: ", "Capture: ", "Camera: ",
    )
}
