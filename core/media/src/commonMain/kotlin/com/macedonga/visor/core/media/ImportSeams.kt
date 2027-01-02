package com.macedonga.visor.core.media

import com.macedonga.visor.core.connection.GlassesLink
import com.macedonga.visor.core.session.DataXConnection
import kotlinx.coroutines.flow.StateFlow

/** The network between this phone and the glasses, for an import. Each phone has its own way to one. */
interface ImportNetwork {
    /** What the phone has on and allows, for the event log. */
    fun state(): String

    /** Why no network can be tried now, or null when one can. */
    fun blocked(): Blocked?

    /** A network for one import; [say] takes its lines for the event log. */
    fun open(say: (String) -> Unit): Path

    class Blocked(val kind: ImportProblem.Kind, val words: String)

    interface Path {
        /** The phone's own side, before the glasses are asked anything. Throws [WifiUnavailable]. */
        suspend fun prepare()

        /**
         * Has the glasses come onto the network, with [before] sent first on the same turn of the Bluetooth session, and
         * returns where they listen on it. Throws [WifiUnavailable].
         */
        suspend fun join(before: suspend (DataXConnection) -> Unit): GlassesLink.Wifi

        /** Lets go of the network. Runs when the import was cancelled too. */
        suspend fun leave()
    }
}

/** Where this phone keeps what an import brings: each capture's files as they land, and the capture once it is whole. */
interface CaptureShelf {
    /** What is on this phone, by capture handle. */
    val kept: StateFlow<Map<String, *>>

    /** Captures the person deleted from the phone: their copy on the glasses is not offered again. */
    val dismissed: StateFlow<Set<String>>

    /** The folder of the glasses' own small pictures, one JPEG for each asset id. */
    val previews: DiskFile

    /** Check the dimensions of an unsized HEIC where the platform has an image reader. */
    fun fullStill(file: DiskFile): Boolean = true

    /** Files arriving during Wi-Fi before Bluetooth has listed their capture. */
    fun holdStill(id: String, file: DiskFile): Boolean = false
    fun restoreStill(capture: Capture): Boolean = false
    fun clearHeld(capture: Capture) {}

    /** Generate a small fallback from the published copy if no preview arrived. */
    fun makePreview(handle: String, file: DiskFile): Boolean = false

    /** Who hears what the shelf does. Called once, before anything else. */
    fun attach(listener: Listener)

    /** Keeps [file], one of [capture]'s assets, and saves the capture when it was the last piece. */
    fun take(capture: Capture, assetId: String, file: DiskFile)

    /** Saves a photo or video the capture list does not know, as it came; returns where it is. */
    fun saveLoose(file: DiskFile, video: Boolean): String

    /** Whether [handle]'s photo or video is here: it is saved when the rest come, or by [saveStragglers] without them. */
    fun hasMain(handle: String): Boolean

    /** Saves whatever has its photo or video and nothing new for [olderThanMs]. */
    fun saveStragglers(olderThanMs: Long)

    /** Keeps the glasses' bug report zip; returns where it is. */
    fun keepBugReport(file: DiskFile): String

    interface Listener {
        fun say(text: String)
        fun saved(handle: String)

        /** [handle] could not be saved, and why. Its pieces stay for the next try. */
        fun failed(handle: String, why: String)
    }
}
