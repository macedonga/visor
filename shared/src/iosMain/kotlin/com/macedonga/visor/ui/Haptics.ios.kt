package com.macedonga.visor.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import platform.UIKit.UIImpactFeedbackGenerator
import platform.UIKit.UIImpactFeedbackStyle
import platform.UIKit.UINotificationFeedbackGenerator
import platform.UIKit.UINotificationFeedbackType
import platform.UIKit.UISelectionFeedbackGenerator

/** Played by the Taptic Engine's own impacts and notices. */
actual class Haptics {
    private val light = UIImpactFeedbackGenerator(UIImpactFeedbackStyle.UIImpactFeedbackStyleLight)
    private val medium = UIImpactFeedbackGenerator(UIImpactFeedbackStyle.UIImpactFeedbackStyleMedium)
    private val rigid = UIImpactFeedbackGenerator(UIImpactFeedbackStyle.UIImpactFeedbackStyleRigid)
    private val notice = UINotificationFeedbackGenerator()
    private val selection = UISelectionFeedbackGenerator()

    actual fun connected() = notice.notificationOccurred(UINotificationFeedbackType.UINotificationFeedbackTypeSuccess)

    actual fun shutter() = rigid.impactOccurred()

    actual fun done() = medium.impactOccurred()

    actual fun tick(strength: Float, touch: Boolean) = light.impactOccurredWithIntensity(strength.toDouble().coerceIn(0.0, 1.0))

    actual fun toggle() = selection.selectionChanged()

    actual fun error() = notice.notificationOccurred(UINotificationFeedbackType.UINotificationFeedbackTypeError)
}

@Composable
actual fun rememberHaptics(): Haptics = remember { Haptics() }
