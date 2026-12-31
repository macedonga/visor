package com.macedonga.visor.outside

import android.content.Context
import android.content.Intent
import com.macedonga.visor.core.settings.GlassesSettings
import com.macedonga.visor.features.HOLD_KEY
import com.macedonga.visor.log.EventLog
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Touch and hold as a broadcast other apps react to (#185). The glasses have no such action: it is stored on them as
 * [CARRIER], Amazon Music, which two of Meta's switches make them leave to the phone (keepAssistantConfig turns them on).
 * Which of the two is meant is kept here for each pair.
 */
@Singleton
class HoldIntent @Inject constructor(@ApplicationContext private val context: Context, private val settings: GlassesSettings, private val log: EventLog) {
    private val prefs = context.getSharedPreferences("hold_intent", Context.MODE_PRIVATE)
    private val _pairs = MutableStateFlow(prefs.getStringSet(PAIRS, null).orEmpty().toSet())

    /** The serials of the pairs whose touch and hold is the broadcast. */
    val pairs: StateFlow<Set<String>> = _pairs.asStateFlow()

    init {
        CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
            var before: Pair<String?, String?> = null to null
            settings.state.map { it.pair to it.stored[HOLD_KEY] }.distinctUntilChanged().collect { now ->
                // Another action chosen elsewhere, for the same pair, ends it.
                if (now.first == before.first && before.second == CARRIER && now.second != null && now.second != CARRIER) set(false)
                before = now
            }
        }
    }

    /** Whether the glasses' touch and hold is the broadcast now. Until their settings are read, what was picked counts. */
    val on: Boolean get() {
        val state = settings.state.value
        return state.pair in _pairs.value && (state.readAt == null || settings.value(HOLD_KEY) == CARRIER)
    }

    /** The app touch and hold is set to, by the name the glasses have for it; [CARRIER_PARTNER] for the broadcast too. */
    val partner: String? get() = if (on) CARRIER_PARTNER else MUSIC[settings.value(HOLD_KEY)]

    /** How far the glasses are with sending the gesture to the phone; [problem] is why they may not. */
    class Step(val working: Boolean = false, val problem: Int? = null)

    /** Null before it is picked and once the glasses send it. The first time takes minutes: their configuration has to be read. */
    val step = MutableStateFlow<Step?>(null)

    /** Whether Visor turned on this pair's switches that send the gesture to the phone, and so turns them off again. */
    var flagged: Boolean
        get() = settings.state.value.pair in prefs.getStringSet(FLAGGED, null).orEmpty()
        set(value) {
            val pair = settings.state.value.pair ?: return
            val before = prefs.getStringSet(FLAGGED, null).orEmpty()
            prefs.edit().putStringSet(FLAGGED, if (value) before + pair else before - pair).apply()
        }

    fun set(on: Boolean) {
        val pair = settings.state.value.pair ?: return
        restore(if (on) _pairs.value + pair else _pairs.value - pair)
    }

    fun restore(pairs: Set<String>) {
        _pairs.value = pairs
        prefs.edit().putStringSet(PAIRS, pairs).apply()
    }

    /** Sent without a package, as automation apps receive only those. */
    fun send() {
        context.sendBroadcast(Intent(EVENT).putExtra(DeveloperIntents.EXTRA_TIME, System.currentTimeMillis()))
        log.add("Touch and hold: sent $EVENT")
        // It came, so whatever the row says about setting it up is over.
        step.value = null
    }

    companion object {
        const val CARRIER = "4"
        const val CARRIER_PACKAGE = "com.amazon.mp3"
        const val CARRIER_PARTNER = "amazon_music"
        const val EVENT = "com.macedonga.visor.event.TAP_AND_HOLD"

        /** What stands for it where a value of the setting is kept or picked. */
        const val ID = "visor_intent"
        private val MUSIC = mapOf("3" to "spotify", CARRIER to CARRIER_PARTNER, "5" to "apple_music")
        private const val PAIRS = "pairs"
        private const val FLAGGED = "flagged"
    }
}
