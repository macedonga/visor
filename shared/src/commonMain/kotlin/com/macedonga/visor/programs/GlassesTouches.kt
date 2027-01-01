package com.macedonga.visor.programs

import com.macedonga.visor.core.connection.GlassesConnection
import com.macedonga.visor.core.connection.SVC_STATUS
import com.macedonga.visor.core.connection.isDisplayBuild
import com.macedonga.visor.core.session.LinkState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Glasses without a display tell the phone of a touch or a button only during the tour of their first setup, so a step
 * of that tour stays on while an app listens. A step opens nothing on the glasses (only type 2200 starts the tour's own
 * app), and they act on every touch as always.
 */
internal class GlassesTouches(private val connection: GlassesConnection) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val gate = Mutex()
    private var listeners = 0
    private var job: Job? = null

    /** The glasses tell of their touches while [listen] runs. */
    suspend fun during(listen: suspend () -> Unit) {
        gate.withLock { if (listeners++ == 0) job = scope.launch { keepTelling() } }
        try {
            listen()
        } finally {
            withContext(NonCancellable) {
                gate.withLock {
                    if (--listeners == 0) {
                        job?.cancel()
                        job = null
                        if (reachable()) send(TOUR_END)
                    }
                }
            }
        }
    }

    // Again on every link: the glasses forget the step when they restart.
    private suspend fun keepTelling() {
        connection.state.map { reachable() }.distinctUntilChanged().collect { if (it) send(TOUR_MUSIC) }
    }

    private fun reachable(): Boolean = connection.state.value.let { now ->
        now.link == LinkState.READY && now.info?.build?.let { !isDisplayBuild(it) } == true
    }

    private fun send(type: Int) = connection.submit { it.sendOnService(SVC_STATUS, type, ByteArray(0)) }

    private companion object {
        const val TOUR_END = 2201
        const val TOUR_MUSIC = 2204
    }
}
