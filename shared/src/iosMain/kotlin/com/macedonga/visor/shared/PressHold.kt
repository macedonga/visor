package com.macedonga.visor.shared

import com.macedonga.visor.core.assistant.PressTime
import platform.Foundation.NSThread
import platform.Foundation.NSTimer
import platform.UIKit.UIApplication
import platform.UIKit.UIBackgroundTaskIdentifier
import platform.UIKit.UIBackgroundTaskInvalid
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue

/**
 * The background time for a press on a ready link, in one background task. Each of the glasses' notifications on the
 * PSM characteristic holds it [NOTIFIED_MS]; a press holds it from the microphone's opening until its answer has gone,
 * and [PressTime.answered]'s time more. Each hold restarts the one timer; iOS ending the time ends it too.
 */
internal object PressHold : PressTime {
    private var task: UIBackgroundTaskIdentifier = UIBackgroundTaskInvalid
    private var timer: NSTimer? = null
    private var pressing = false

    /** Hold on [ms] from now; a press being answered holds on until its answer. */
    fun hold(ms: Long) = onMain {
        begin()
        if (!pressing) restart(ms)
    }

    override fun pressed() = onMain {
        begin()
        pressing = true
        restart(PRESS_CAP_MS)
    }

    override fun answered(ms: Long) = onMain {
        pressing = false
        if (task != UIBackgroundTaskInvalid) restart(ms)
    }

    private fun begin() {
        if (task != UIBackgroundTaskInvalid) return
        task = UIApplication.sharedApplication.beginBackgroundTaskWithName("Visor press") { end() }
    }

    private fun restart(ms: Long) {
        timer?.invalidate()
        timer = NSTimer.scheduledTimerWithTimeInterval(ms / 1000.0, repeats = false) { _ -> end() }
    }

    private fun end() {
        timer?.invalidate()
        timer = null
        pressing = false
        if (task == UIBackgroundTaskInvalid) return
        UIApplication.sharedApplication.endBackgroundTask(task)
        task = UIBackgroundTaskInvalid
    }

    private fun onMain(block: () -> Unit) {
        if (NSThread.isMainThread) block() else dispatch_async(dispatch_get_main_queue(), block)
    }

    /** A keep-alive from the glasses: time for the session to open its channel and hear the press that may follow. */
    const val NOTIFIED_MS = 25_000L

    // A press whose answer never goes: iOS's own end comes first.
    private const val PRESS_CAP_MS = 60_000L
}
