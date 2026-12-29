package com.macedonga.visor.shared

import com.macedonga.visor.core.connection.GlassesConnection
import com.macedonga.visor.core.media.ImportEngine
import com.macedonga.visor.core.media.WifiLadder
import com.macedonga.visor.core.session.LinkState
import com.macedonga.visor.media.AloneNeeds
import com.macedonga.visor.media.ImportAlone
import kotlin.concurrent.Volatile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import platform.Foundation.NSUserDefaults
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationState

/**
 * The import that starts on its own on an iPhone: with Visor on screen, as iOS stops it in the background, and the
 * glasses charging. It uses only the ways to the glasses that ask nothing.
 */
internal class IosImportAlone(
    private val connection: GlassesConnection,
    private val engine: ImportEngine,
    private val ladder: WifiLadder,
    scope: CoroutineScope,
) : ImportAlone {
    private val prefs = NSUserDefaults.standardUserDefaults
    private val _on = MutableStateFlow(prefs.boolForKey(ON))
    private val _keep = MutableStateFlow(prefs.boolForKey(KEEP))
    private val _running = MutableStateFlow(false)
    override val on: StateFlow<Boolean> = _on.asStateFlow()
    override val keep: StateFlow<Boolean> = _keep.asStateFlow()
    override val running: StateFlow<Boolean> = _running.asStateFlow()

    @Volatile override var welcome = false

    /** Whether something else has the glasses now: the app says, from the Live, the mirror and Live AI. */
    @Volatile var busy: () -> Boolean = { false }

    override fun set(on: Boolean) {
        prefs.setBool(on, ON)
        _on.value = on
    }

    override fun setKeep(on: Boolean) {
        prefs.setBool(on, KEEP)
        _keep.value = on
    }

    override fun needs(): AloneNeeds = when {
        connection.pair.value?.let(ladder::silentWay) == true -> AloneNeeds.NOTHING
        ladder.joinsGlasses -> AloneNeeds.ONE_BY_HAND
        else -> AloneNeeds.SAME_WIFI
    }

    init {
        engine.keepOnGlasses = { _keep.value }
        scope.launch {
            var wait = CHECK_MS
            while (true) {
                delay(wait)
                wait = CHECK_MS
                if (!wanted()) continue
                val before = engine.fresh.value.size
                ladder.unattended = true
                _running.value = true
                try {
                    engine.importAllNew()
                    if (withTimeoutOrNull(START_MS) { engine.importing.first { it } } != null) {
                        withTimeoutOrNull(DONE_MS) { engine.importing.first { !it } }
                    }
                } finally {
                    ladder.unattended = false
                    _running.value = false
                }
                wait = if (engine.fresh.value.size < before) SPACING_MS else RETRY_MS
            }
        }
    }

    private suspend fun wanted(): Boolean {
        val state = connection.state.value
        return _on.value && welcome && state.link == LinkState.READY &&
            state.device?.battery?.charging == true && state.device?.streamingActive != true &&
            engine.fresh.value.isNotEmpty() && !engine.importing.value && engine.inFlight.value.isEmpty() &&
            !busy() && needs() == AloneNeeds.NOTHING &&
            withContext(Dispatchers.Main) { UIApplication.sharedApplication.applicationState == UIApplicationState.UIApplicationStateActive }
    }

    private companion object {
        const val ON = "import.alone"
        const val KEEP = "import.keep_on_glasses"
        const val CHECK_MS = 10_000L
        const val SPACING_MS = 60_000L
        const val RETRY_MS = 10 * 60_000L
        const val START_MS = 10_000L
        const val DONE_MS = 15 * 60_000L
    }
}
