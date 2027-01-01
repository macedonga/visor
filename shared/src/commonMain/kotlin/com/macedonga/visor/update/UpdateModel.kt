package com.macedonga.visor.update

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * A release of Visor and the address to get it from. [page] is its page on GitHub and [notes] what that says, in
 * markdown; [bytes] and [sha256] are its file's.
 */
data class Release(val version: String, val url: String, val page: String = url, val notes: String = "", val bytes: Long = 0, val sha256: String = "")

/** How far a release has come onto this phone. */
sealed interface UpdateStep {
    data object Out : UpdateStep

    /** [done] bytes are here; [forWifi]: the rest waits for Wi-Fi, [stalled]: for any network. */
    data class Coming(val done: Long, val forWifi: Boolean = false, val stalled: Boolean = false) : UpdateStep
    data object Checking : UpdateStep
    data object Ready : UpdateStep

    /** Android has it: it asks the person, or it is at work. */
    data object Installing : UpdateStep
    data class Failed(val noSpace: Boolean = false) : UpdateStep
    data object NotInstalled : UpdateStep
}

/** What an install would cut off: it ends Visor, and the link to the glasses with it. */
enum class InUse { LIVE, LIVE_AI, IMPORT }

/** What the screens read of the look for a newer Visor; each phone answers from the releases made for it. */
interface UpdateModel {
    /** The latest release, when it is newer than this build. */
    val newer: StateFlow<Release?>

    /** The release whose notes can be read: [newer], or else the one installed. */
    val noted: StateFlow<Release?> get() = newer

    /** The phone whose own changes are left out of the notes here. */
    val otherPhone: String

    /** Whether Visor looks by itself. */
    val enabled: StateFlow<Boolean>

    /** False for a build no release came from, which never looks. */
    val looks: Boolean

    /** How far [newer] has come; null on a phone where Visor cannot install it. */
    val step: StateFlow<UpdateStep>? get() = null
    val inUse: StateFlow<InUse?>? get() = null

    /** The network in use counts its data. */
    val metered: Boolean get() = false

    fun setEnabled(on: Boolean)

    /** Downloads [newer], over Wi-Fi alone unless [anyNetwork]. */
    fun get(anyNetwork: Boolean) = Unit
    fun stop() = Unit
    fun install() = Unit
}

/** A build its phone's store keeps up to date: Visor never looks for a release of its own. */
object NoUpdates : UpdateModel {
    override val newer: StateFlow<Release?> = MutableStateFlow(null)
    override val otherPhone = ""
    override val enabled: StateFlow<Boolean> = MutableStateFlow(false)
    override val looks = false
    override fun setEnabled(on: Boolean) = Unit
}

/** 1.2.10 against 1.2.9 by number; a release is newer than its own pre-releases (1.2.0-beta.1). */
fun newerThan(a: String, b: String): Boolean {
    fun parts(v: String) = v.substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
    val x = parts(a)
    val y = parts(b)
    for (i in 0 until maxOf(x.size, y.size)) {
        val d = x.getOrElse(i) { 0 } - y.getOrElse(i) { 0 }
        if (d != 0) return d > 0
    }
    return '-' !in a && '-' in b
}
