@file:OptIn(ExperimentalForeignApi::class)

package com.macedonga.visor.core.media

import kotlinx.cinterop.ExperimentalForeignApi
import platform.AVFAudio.AVAudioSession
import platform.AVFAudio.AVAudioSessionSetActiveOptionNotifyOthersOnDeactivation
import platform.AVFAudio.setActive
import platform.Foundation.NSLock

/**
 * The iPhone's one audio session, for every part of Visor that plays or records: each holds it while it works, and the
 * last one done lets it go, so no part ends the session under another's sound or recording.
 */
object PhoneAudio {
    private val lock = NSLock()
    private var holders = 0
    private var active = false

    /** Hold the session and make it active; false, holding nothing, when iOS will not. */
    fun take(): Boolean = locked {
        if (!AVAudioSession.sharedInstance().setActive(true, null)) return@locked false
        active = true
        holders++
        true
    }

    /** Hold the session as it is, active or not: work that needs no activation, but must not lose it midway. */
    fun keep() {
        locked { holders++ }
    }

    /** One holder is done. The last lets an active session go, and other apps' sound comes back. */
    fun give() {
        locked {
            if (holders == 0) return@locked
            holders--
            if (holders == 0 && active) {
                active = false
                AVAudioSession.sharedInstance().setActive(false, AVAudioSessionSetActiveOptionNotifyOthersOnDeactivation, null)
            }
        }
    }

    private inline fun <T> locked(block: () -> T): T {
        lock.lock()
        try {
            return block()
        } finally {
            lock.unlock()
        }
    }
}
