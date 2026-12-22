package com.macedonga.visor.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Density
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.UIKit.UIAccessibilityIsVoiceOverRunning
import platform.UIKit.UIAccessibilityVoiceOverStatusDidChangeNotification
import platform.UIKit.UIApplication
import platform.UIKit.UIContentSizeCategoryAccessibilityExtraExtraExtraLarge
import platform.UIKit.UIContentSizeCategoryAccessibilityExtraExtraLarge
import platform.UIKit.UIContentSizeCategoryAccessibilityExtraLarge
import platform.UIKit.UIContentSizeCategoryAccessibilityLarge
import platform.UIKit.UIContentSizeCategoryAccessibilityMedium
import platform.UIKit.UIContentSizeCategoryDidChangeNotification
import platform.UIKit.UIContentSizeCategoryExtraExtraExtraLarge
import platform.UIKit.UIContentSizeCategoryExtraExtraLarge
import platform.UIKit.UIContentSizeCategoryExtraLarge
import platform.UIKit.UIContentSizeCategoryExtraSmall
import platform.UIKit.UIContentSizeCategoryMedium
import platform.UIKit.UIContentSizeCategorySmall

actual fun Modifier.fieldLabel(label: String): Modifier = if (label.isEmpty()) this else semantics { contentDescription = label }

actual fun Modifier.fieldHint(): Modifier = clearAndSetSemantics { }

/**
 * The iPhone's text size, followed while the app is open. Compose reads it once, when the screen is made; this reads it
 * again whenever Settings changes it, with the scale Compose gives each size.
 */
@Composable
fun FollowTextSize(content: @Composable () -> Unit) {
    val scale = rememberSystem(UIContentSizeCategoryDidChangeNotification) {
        TEXT_SCALES[UIApplication.sharedApplication.preferredContentSizeCategory] ?: 1f
    }
    val density = LocalDensity.current
    CompositionLocalProvider(LocalDensity provides Density(density.density, scale), content = content)
}

/** Whether VoiceOver is on, followed as it is turned on and off. */
@Composable
fun rememberVoiceOver(): Boolean = rememberSystem(UIAccessibilityVoiceOverStatusDidChangeNotification) { UIAccessibilityIsVoiceOverRunning() }

@Composable
private fun <T> rememberSystem(change: String?, read: () -> T): T {
    var value by remember { mutableStateOf(read()) }
    DisposableEffect(change) {
        val observer = NSNotificationCenter.defaultCenter.addObserverForName(change, null, NSOperationQueue.mainQueue) { value = read() }
        onDispose { NSNotificationCenter.defaultCenter.removeObserver(observer) }
    }
    return value
}

private val TEXT_SCALES = mapOf(
    UIContentSizeCategoryExtraSmall to 0.8f,
    UIContentSizeCategorySmall to 0.85f,
    UIContentSizeCategoryMedium to 0.9f,
    UIContentSizeCategoryExtraLarge to 1.1f,
    UIContentSizeCategoryExtraExtraLarge to 1.2f,
    UIContentSizeCategoryExtraExtraExtraLarge to 1.3f,
    UIContentSizeCategoryAccessibilityMedium to 1.4f,
    UIContentSizeCategoryAccessibilityLarge to 1.5f,
    UIContentSizeCategoryAccessibilityExtraLarge to 1.6f,
    UIContentSizeCategoryAccessibilityExtraExtraLarge to 1.7f,
    UIContentSizeCategoryAccessibilityExtraExtraExtraLarge to 1.8f,
)
