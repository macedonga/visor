@file:OptIn(ExperimentalCoroutinesApi::class)

package com.macedonga.visor.shared

import com.macedonga.visor.core.connection.GlassesConnection
import com.macedonga.visor.core.connection.GlassesLink
import com.macedonga.visor.core.session.LinkState
import com.macedonga.visor.log.FoldedLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import platform.CoreBluetooth.CBManager
import platform.CoreBluetooth.CBManagerAuthorizationDenied
import platform.CoreBluetooth.CBManagerAuthorizationRestricted
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.Foundation.NSUserDefaults
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationDidEnterBackgroundNotification
import platform.UIKit.UIApplicationProtectedDataDidBecomeAvailable
import platform.UIKit.UIApplicationState
import platform.UIKit.UIApplicationWillEnterForegroundNotification
import platform.UIKit.UIBackgroundTaskIdentifier
import platform.UIKit.UIBackgroundTaskInvalid
import platform.darwin.NSObjectProtocol

private var launched: IosPhone? = null

/**
 * The Swift shell calls this as iOS launches Visor, [byBluetooth] when iOS relaunched it in the background for the
 * glasses. The phone and its link start here, before any screen, once Visor's defaults are open. Relaunched for the
 * glasses, the Bluetooth manager is made in this call, so iOS can hand back the links it kept; otherwise it is made as
 * the phone starts with a pair linked, or at the setup's first scan, after the setup has said why Visor uses Bluetooth,
 * since making it asks for Bluetooth.
 */
fun appLaunched(byBluetooth: Boolean) {
    if (NSUserDefaults.standardUserDefaults.stringForKey("fake") != null) return
    if (byBluetooth) Bluetooth.start()
    whenDefaultsOpen {
        val phone = launchedPhone()
        if (byBluetooth) phone.log.add("App: iOS started Visor in the background for the glasses")
        if (phone.pairs.value.any { it.linked }) Bluetooth.start()
    }
}

/** The Swift shell calls this with a link iOS opened Visor with, such as visor://link/?c=… from a computer's code. */
fun appOpened(url: String) {
    openedLinks.value = url
}

/** The last link Visor was opened with, until the app has taken it. */
internal val openedLinks = MutableStateFlow<String?>(null)

/** The one phone of this run, made at launch once the defaults are open. */
internal fun launchedPhone(): IosPhone = launched ?: IosPhone(appVersion().first.ifEmpty { "0" }).also {
    launched = it
    NSUserDefaults.standardUserDefaults.setBool(true, DEFAULTS_READ)
}

/**
 * Runs [then] on the main queue once Visor's defaults can be read: at once, or when iOS opens the iPhone's protected
 * data at the first unlock after a restart. Until then they read as empty and what is written to them is lost, so
 * nothing that reads or writes them starts.
 */
internal fun whenDefaultsOpen(then: () -> Unit) {
    // Locked again later, the protected data is closed but the defaults stay open: the mark written once says so.
    if (UIApplication.sharedApplication.protectedDataAvailable || NSUserDefaults.standardUserDefaults.boolForKey(DEFAULTS_READ)) return then()
    val center = NSNotificationCenter.defaultCenter
    var waiting: NSObjectProtocol? = null
    waiting = center.addObserverForName(UIApplicationProtectedDataDidBecomeAvailable, null, NSOperationQueue.mainQueue) { _ ->
        waiting?.let { center.removeObserver(it) }
        waiting = null
        then()
    }
}

private const val DEFAULTS_READ = "app.defaults_read"

/** The person said no to Bluetooth for Visor, in iOS's question or in Settings. */
internal fun bluetoothRefused(): Boolean =
    CBManager.authorization == CBManagerAuthorizationDenied || CBManager.authorization == CBManagerAuthorizationRestricted

/**
 * What Android's foreground service does for the link, on an iPhone: the LE link held while the connection runs, the
 * session told the moment the glasses can be reached, time asked of iOS while a link comes up, and each step in the
 * event log.
 */
internal fun CoroutineScope.keepInBackground(connection: GlassesConnection, log: FoldedLog) {
    launch { LeHold.notes.collect(log::add) }
    LeHold.cue = connection::retryNow
    LeHold.wanted = { connection.running.value && !connection.paused && connection.state.value.target?.link is GlassesLink.Bluetooth }
    launch(Dispatchers.Main) {
        // Let go once the connection has ended, not in the moment between a stop and a start.
        connection.running.collectLatest { running ->
            if (running) return@collectLatest
            delay(LET_GO_MS)
            LeHold.release()
        }
    }
    launch(Dispatchers.Main) {
        connection.state.map { it.device?.inDeepSleep }.distinctUntilChanged().collect { asleep ->
            if (asleep != null) LeHold.sleep(asleep)
        }
    }
    val time = LinkTime(log::add)
    launch(Dispatchers.Main) {
        connection.state.map { it.link }.distinctUntilChanged().collect { link ->
            when (link) {
                LinkState.CONNECTING, LinkState.LINK_SETUP, LinkState.TRUST -> time.begin()
                LinkState.READY -> {
                    time.end("the link is ready")
                    LeHold.ready()
                }
                LinkState.LOST, LinkState.DISCONNECTED -> time.end("the attempt ended")
            }
        }
    }
    val center = NSNotificationCenter.defaultCenter
    center.addObserverForName(UIApplicationDidEnterBackgroundNotification, null, NSOperationQueue.mainQueue) { _ ->
        log.add("App: in the background")
        // iOS can end Visor from here on without a word.
        log.save()
    }
    center.addObserverForName(UIApplicationWillEnterForegroundNotification, null, NSOperationQueue.mainQueue) { _ ->
        log.add("App: in front")
        if (LeHold.wanted() && connection.state.value.link == LinkState.LOST) {
            LeHold.note("back in front; ending the reconnect wait")
            connection.retryNow()
        }
    }
}

/**
 * The time iOS gives Visor to bring a link up, in the background too: asked at the start of each attempt, given back
 * once the session is ready or the attempt has ended. Used on the main queue only.
 */
private class LinkTime(private val note: (String) -> Unit) {
    private var task: UIBackgroundTaskIdentifier = UIBackgroundTaskInvalid

    fun begin() {
        if (task != UIBackgroundTaskInvalid) return
        val app = UIApplication.sharedApplication
        task = app.beginBackgroundTaskWithName("Visor link") {
            note("Background: iOS ended the time to connect")
            end(null)
        }
        if (inBackground()) note("Background: connecting, ${app.backgroundTimeRemaining.toInt()} s given")
    }

    fun end(why: String?) {
        if (task == UIBackgroundTaskInvalid) return
        if (why != null && inBackground()) note("Background: $why, time given back")
        UIApplication.sharedApplication.endBackgroundTask(task)
        task = UIBackgroundTaskInvalid
    }

    private fun inBackground() = UIApplication.sharedApplication.applicationState == UIApplicationState.UIApplicationStateBackground
}

private const val LET_GO_MS = 2_000L
