package com.macedonga.visor.language

import com.macedonga.visor.core.assistant.AssistantConfigStore
import com.macedonga.visor.core.assistant.TtsPath
import com.macedonga.visor.core.connection.GlassesConnection
import com.macedonga.visor.core.media.GlassesConfig
import com.macedonga.visor.core.session.LinkState
import com.macedonga.visor.core.settings.GlassesSettings
import com.macedonga.visor.core.settings.asBool
import com.macedonga.visor.log.EventLog
import com.macedonga.visor.outside.HoldIntent
import com.macedonga.visor.settings.LIVE_AI_WITH_MUSE
import com.macedonga.visor.settings.MUSE_KEY
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Meta's switch for its session ("SCI") assistant path, on for English. There the glasses never speak Visor's text. */
const val SESSION_PATH_FLAG = "wearables_ai_phone_call.session_centric_air_infra"

/** How long the glasses wait for an answer before they speak their own error; 20 s from the factory. */
const val PROCESSING_TIMEOUT = "assistant_on_sn.default_processing_timeout_s"

/**
 * With both off, as they are from the factory, the glasses try Amazon Music's touch and hold themselves and the phone
 * hears nothing of it (#185): the first sends it to the phone, the second keeps them from trying first.
 */
private val HOLD_FLAGS = listOf(
    "sg_partner_ecosystem.sn_amazon_android_execute_tap_and_hold_on_phone",
    "sg_partner_ecosystem.sn_amazon_android_stop_rfcomm_usage",
)

private const val CAPTION_VOICE = "live_caption_voice_id"

private class Wanted(val enabled: Boolean, val ownVoice: Boolean, val wait: Long, val muse: Boolean, val hold: Boolean)

/**
 * Keeps the answer timeout chosen in the app, Live AI allowed while Muse is on, as custom wake phrases have it, for
 * answers in the glasses' own voice, Meta's session flag off, and touch and hold sent to the phone while [hold] is on.
 */
fun keepAssistantConfig(
    scope: CoroutineScope,
    connection: GlassesConnection,
    config: GlassesConfig,
    settings: GlassesSettings,
    store: AssistantConfigStore,
    hold: HoldIntent,
    log: EventLog,
) {
    scope.launch {
        combine(
            connection.state.map { it.link == LinkState.READY }.distinctUntilChanged(),
            store.config.map { Triple(it.enabled, it.tts == TtsPath.GLASSES, it.answerWaitSeconds.toLong()) }.distinctUntilChanged(),
            // A phone language has no glasses voice to keep. Settings come in on connect, well inside the settle below.
            settings.state.map { isPhoneVoice(settings.value(VOICE_KEY)) }.distinctUntilChanged(),
            settings.state.map { asBool(settings.value(MUSE_KEY)) }.distinctUntilChanged(),
            combine(settings.state, hold.pairs) { _, _ -> hold.on }.distinctUntilChanged(),
        ) { ready, (enabled, own, wait), partner, muse, held ->
            Wanted(enabled, own && !partner, wait, enabled && muse, held).takeIf { ready }
        }.collectLatest { now ->
            now ?: return@collectLatest
            if (!(now.enabled || now.ownVoice || now.hold || hold.flagged)) return@collectLatest
            // Let the link settle first.
            delay(SETTLE_MS)
            if (!config.readOnce(READ_MS) { log.add("Assistant: reading the glasses' configuration once") }) {
                if (now.hold) log.add("Touch and hold: the glasses' configuration cannot be read, so they may keep it to themselves")
                return@collectLatest
            }
            val state = config.state.first { it.busy == null }
            val changes = buildMap<String, Any> {
                if (now.enabled && PROCESSING_TIMEOUT in state.params && (state.values[PROCESSING_TIMEOUT] as? Number)?.toLong() != now.wait) put(PROCESSING_TIMEOUT, now.wait)
                if (now.muse && LIVE_AI_WITH_MUSE in state.params && state.values[LIVE_AI_WITH_MUSE] != true) put(LIVE_AI_WITH_MUSE, true)
                if (now.ownVoice && SESSION_PATH_FLAG in state.params && state.values[SESSION_PATH_FLAG] == true) put(SESSION_PATH_FLAG, false)
                if (now.hold || hold.flagged) HOLD_FLAGS.forEach { if (it in state.params && (state.values[it] == true) != now.hold) put(it, now.hold) }
            }
            val holdChanges = HOLD_FLAGS.any { it in changes }
            if (changes.isEmpty()) return@collectLatest
            if (PROCESSING_TIMEOUT in changes) log.add("Assistant: letting the glasses wait ${now.wait} s for an answer, not ${state.values[PROCESSING_TIMEOUT]}")
            if (LIVE_AI_WITH_MUSE in changes) log.add("Assistant: keeping Live AI allowed while Muse is on")
            if (SESSION_PATH_FLAG in changes) log.add("Own voice: turning Meta's session path off, so the glasses speak answers in every language")
            if (holdChanges) log.add(if (now.hold) "Touch and hold: having the glasses send it to the phone" else "Touch and hold: giving Amazon Music back to the glasses")
            config.apply(changes)
            val written = withTimeoutOrNull(WRITE_MS) {
                config.state.first { s -> s.busy == null && changes.all { (key, value) -> s.values[key] == value } }
            }
            if (written == null) return@collectLatest log.add("Assistant: the glasses did not take the change: ${config.state.value.note?.why.orEmpty()}")
            if (holdChanges) hold.flagged = now.hold
            if (SESSION_PATH_FLAG !in changes && LIVE_AI_WITH_MUSE !in changes && !holdChanges) return@collectLatest
            log.add(if (restartGlassesAssistant(settings)) "Assistant: restarting the glasses' assistant to apply it" else "Assistant: restart the glasses to apply it")
        }
    }
}

/**
 * Restart only the glasses' assistant, which reads MobileConfig afresh when it starts. It exits on any change of
 * live_caption_voice_id, so that voice goes to another value and straight back.
 */
suspend fun restartGlassesAssistant(settings: GlassesSettings): Boolean {
    // The value to put back must be the glasses' own, so read them first if this run has not.
    if (CAPTION_VOICE !in settings.state.value.stored) {
        settings.read()
        withTimeoutOrNull(SETTINGS_MS) { settings.state.first { CAPTION_VOICE in it.stored } } ?: return false
    }
    val was = settings.state.value.stored[CAPTION_VOICE].orEmpty()
    val other = if (was == "en_US.mai_03") "en_US.mai_01" else "en_US.mai_03"
    if (!settings.writeQuietly(CAPTION_VOICE, other)) return false
    delay(1_500)
    return settings.writeQuietly(CAPTION_VOICE, was)
}

private const val SETTLE_MS = 20_000L
private const val READ_MS = 5 * 60_000L
private const val WRITE_MS = 2 * 60_000L
private const val SETTINGS_MS = 20_000L
