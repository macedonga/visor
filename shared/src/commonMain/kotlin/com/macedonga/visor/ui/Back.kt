package com.macedonga.visor.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf

/** How a screen takes the phone's way back: Android's back, an iPhone's swipe from the left edge. Each app says how at its root. */
val LocalBackTaker = staticCompositionLocalOf<@Composable (enabled: Boolean, onBack: () -> Unit) -> Unit> { { _, _ -> } }

/** Takes the phone's way back while [enabled]. */
@Composable
fun BackHandler(enabled: Boolean = true, onBack: () -> Unit) = LocalBackTaker.current(enabled, onBack)
