package com.macedonga.visor.settings

import com.macedonga.visor.core.assistant.AssistantConfigStore
import com.macedonga.visor.core.assistant.Prefs
import com.macedonga.visor.core.connection.GlassesConnection
import com.macedonga.visor.core.settings.GlassesSettings
import com.macedonga.visor.core.settings.asBool
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Muse's own app on the glasses, Hatchling, opens its turns here; Visor does not serve it. */
private const val SVC_HATCHLING_CONTROL = 55080
private const val MT_HATCHLING_START = 1

/** The glasses' setting for Meta's Muse, which firmware from 129 on wants for a custom wake phrase. */
const val MUSE_KEY = "hatch_enabled"

/** MobileConfig, off from the factory: whether Live AI still starts while Muse is on. */
const val LIVE_AI_WITH_MUSE = "wearables_hatch.live_ai_enabled_when_hatch_is_selected"

private const val HATCHLING = "hatchling_enabled"

/** The pairs on which Visor turned Hatchling off, to turn it back on when it stops being their assistant. */
private const val TURNED_OFF = "hatchling_off"

/**
 * Keeps Hey Meta coming to Visor. Firmware 131 gives it, the touch gesture and custom phrases to Hatchling while
 * hatch_enabled, hatchling_enabled and wearables_project_hatchling.enabled are all on (HatchlingInputRouter), and the
 * assistant's channel never hears of the question (#197). hatchling_enabled is the one to turn off: custom phrases
 * need hatch_enabled. [flag] reads a MobileConfig value, for the log.
 */
fun keepHeyMeta(
    scope: CoroutineScope,
    connection: GlassesConnection,
    settings: GlassesSettings,
    store: AssistantConfigStore,
    prefs: Prefs,
    flag: (String) -> Any?,
    note: (String) -> Unit,
) {
    fun marked(): Set<String> = prefs.getStringSet(TURNED_OFF, null).orEmpty().toSet()

    fun turn(on: Boolean): Boolean {
        val serial = settings.state.value.pair ?: return false
        if (!settings.writeQuietly(HATCHLING, on.toString())) return false
        prefs.edit().putStringSet(TURNED_OFF, if (on) marked() - serial else marked() + serial).apply()
        return true
    }

    scope.launch {
        combine(settings.state.map { it.readAt }.distinctUntilChanged(), store.config.map { it.enabled }.distinctUntilChanged(), ::Pair)
            .collect { (readAt, enabled) ->
                val state = settings.state.value
                if (readAt == null || HATCHLING in state.pending || HATCHLING in state.kept) return@collect
                val on = asBool(settings.value(HATCHLING))
                if (enabled) {
                    if (on && asBool(settings.value(MUSE_KEY)) && turn(false)) note("Muse is on: turning off its hold on Hey Meta, so questions come to Visor")
                } else if (state.pair in marked()) {
                    if (on) prefs.edit().putStringSet(TURNED_OFF, marked() - state.pair.orEmpty()).apply()
                    else if (turn(true)) note("Visor is no longer the assistant: Muse gets Hey Meta back")
                }
            }
    }
    scope.launch {
        connection.serviceData.collect { data ->
            if (data.serviceId != SVC_HATCHLING_CONTROL || data.messageType != MT_HATCHLING_START || !store.config.value.enabled) return@collect
            note(
                "the glasses gave the question to Muse, where Visor cannot answer it ($MUSE_KEY ${settings.value(MUSE_KEY)}, $HATCHLING ${settings.value(HATCHLING)}, " +
                    "wearables_project_hatchling.enabled ${flag("wearables_project_hatchling.enabled") ?: "not read"})",
            )
            val state = settings.state.value
            if (state.readAt != null && HATCHLING !in state.pending && HATCHLING !in state.kept && asBool(settings.value(HATCHLING))) turn(false)
        }
    }
}
