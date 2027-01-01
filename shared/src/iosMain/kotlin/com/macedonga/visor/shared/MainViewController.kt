package com.macedonga.visor.shared

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.window.ComposeUIViewController
import com.macedonga.visor.core.design.Visor
import com.macedonga.visor.core.media.CaptureLibrary as ImportLibrary
import com.macedonga.visor.ui.FollowTextSize
import kotlinx.coroutines.MainScope
import platform.Foundation.NSUserDefaults
import platform.UIKit.UIViewController

/**
 * The whole app as one view controller, for the Swift shell to show. Started with `-fake <scene>` it shows a [FakePhone],
 * and with `-captures real` too, that phone's gallery is over the captures this iPhone keeps. `-fake demo` opens the demo
 * itself, with its pill.
 */
fun MainViewController(): UIViewController {
    val scene = NSUserDefaults.standardUserDefaults.stringForKey("fake")
    val real = NSUserDefaults.standardUserDefaults.stringForKey("captures") == "real"
    if (scene != null) {
        val demo = scene == FakePhone.DEMO
        val fake = FakePhone(if (demo) "setup" else scene, if (real) IosLibrary(MainScope(), ImportLibrary()::folder) else null)
        return ComposeUIViewController { FollowTextSize { WithDemo(fake, demo) } }
    }
    return ComposeUIViewController { FollowTextSize {
        // The real phone is the one made at launch, which may have been running in the background since. A screen made
        // before the first unlock after a restart waits for the defaults with it.
        var phone by remember { mutableStateOf<Phone?>(null) }
        DisposableEffect(Unit) {
            whenDefaultsOpen { phone = launchedPhone() }
            onDispose { }
        }
        phone?.let { WithDemo(it) } ?: Box(Modifier.fillMaxSize().background(Visor.colors.canvas))
    } }
}

internal var barsHidden: (Boolean) -> Unit = {}
    private set

/** The Swift shell, which owns the status bar and the home indicator, hides them when [change] says so. */
fun onBarsHidden(change: (Boolean) -> Unit) {
    barsHidden = change
}

/** [phone], or the demo its welcome opens, in memory only: leaving it, or a new launch, is the welcome again. */
@Composable
private fun WithDemo(phone: Phone, demo: Boolean = false) {
    var inDemo by remember { mutableStateOf(demo) }
    var mark by remember { mutableStateOf(!demo) }
    if (inDemo) {
        VisorDemo {
            mark = false
            inDemo = false
        }
    } else {
        VisorApp(phone, mark, onDemo = { inDemo = true })
    }
}
