package com.macedonga.visor.update

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** A release of Visor, and the address to get it from. */
data class Release(val version: String, val url: String)

/** What the screens read of the look for a newer Visor; each phone answers from the releases made for it. */
interface UpdateModel {
    /** The latest release, when it is newer than this build. */
    val newer: StateFlow<Release?>

    /** Whether Visor looks by itself. */
    val enabled: StateFlow<Boolean>

    /** False for a build no release came from, which never looks. */
    val looks: Boolean

    fun setEnabled(on: Boolean)
}

/** A build its phone's store keeps up to date: Visor never looks for a release of its own. */
object NoUpdates : UpdateModel {
    override val newer: StateFlow<Release?> = MutableStateFlow(null)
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
