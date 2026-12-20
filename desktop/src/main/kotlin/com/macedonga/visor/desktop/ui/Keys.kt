package com.macedonga.visor.desktop.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import com.macedonga.visor.desktop.Os
import com.macedonga.visor.desktop.Platform

/**
 * The window's keys, heard wherever the focus happens to be: a shortcut that works only after a click in the right
 * place is one that does not work. What is on top answers first, and what it leaves goes to what is under it.
 */
class Keys {
    private val layers = ArrayList<(KeyEvent) -> Boolean>()

    fun press(event: KeyEvent): Boolean = layers.toList().asReversed().any { it(event) }

    fun add(layer: (KeyEvent) -> Boolean) {
        layers += layer
    }

    fun remove(layer: (KeyEvent) -> Boolean) {
        layers -= layer
    }
}

val LocalKeys = staticCompositionLocalOf { Keys() }

/** Answers the window's keys for as long as this is on screen, over whatever answered before. */
@Composable
fun KeyLayer(handler: (KeyEvent) -> Boolean) {
    val keys = LocalKeys.current
    val current = rememberUpdatedState(handler)
    DisposableEffect(keys) {
        val layer = { event: KeyEvent -> current.value(event) }
        keys.add(layer)
        onDispose { keys.remove(layer) }
    }
}

/** The window itself: whether it fills the screen, and how to change that, close it or leave the app. */
class Screen(val full: Boolean = false, val toggle: () -> Unit = {}, val close: () -> Unit = {}, val quit: () -> Unit = {})

val LocalScreen = staticCompositionLocalOf { Screen() }

/** Control on Windows and Linux, Command on a Mac. */
val KeyEvent.isCommand: Boolean get() = if (Platform.os == Os.MAC) isMetaPressed else isCtrlPressed
