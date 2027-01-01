package com.macedonga.visor.shared

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.macedonga.visor.home.HomeHost
import platform.CoreBluetooth.CBManager
import platform.CoreBluetooth.CBManagerAuthorizationDenied
import platform.CoreBluetooth.CBManagerAuthorizationRestricted
import platform.Foundation.NSURL
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationOpenSettingsURLString

/** What only the iPhone can say or open, for the home. */
// Bluetooth refused shows the way to Visor's page in Settings: iOS asks only once by itself.
@Composable
fun rememberHomeHost(shelf: (@Composable (Modifier, Boolean) -> Unit)? = null): HomeHost {
    var allowed by remember { mutableStateOf(bluetoothAllowed()) }
    var metaAi by remember { mutableStateOf(metaAiInstalled()) }
    LifecycleResumeEffect(Unit) {
        allowed = bluetoothAllowed()
        metaAi = metaAiInstalled()
        onPauseOrDispose { }
    }
    return HomeHost(
        allowed = allowed,
        onAllow = { NSURL.URLWithString(UIApplicationOpenSettingsURLString)?.let { UIApplication.sharedApplication.openURL(it, emptyMap<Any?, Any>(), null) } },
        metaAi = metaAi,
        shelf = shelf,
    )
}

// The address the Meta AI app has registered since it was Meta View. Info.plist has to name it too.
private fun metaAiInstalled(): Boolean =
    NSURL.URLWithString("fb-viewapp://")?.let { UIApplication.sharedApplication.canOpenURL(it) } == true

private fun bluetoothAllowed(): Boolean =
    CBManager.authorization != CBManagerAuthorizationDenied && CBManager.authorization != CBManagerAuthorizationRestricted
