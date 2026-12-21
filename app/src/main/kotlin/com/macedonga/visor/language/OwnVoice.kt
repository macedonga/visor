package com.macedonga.visor.language

import android.content.Context
import com.macedonga.visor.core.assistant.AssistantConfigStore
import com.macedonga.visor.core.assistant.TtsPath
import com.macedonga.visor.core.connection.GlassesConnection
import com.macedonga.visor.core.media.GlassesConfig
import com.macedonga.visor.core.session.LinkState
import com.macedonga.visor.core.settings.GlassesSettings
import com.macedonga.visor.log.EventLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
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

private const val CAPTION_VOICE = "live_caption_voice_id"

/**
 * Where firmware 131 takes a question once the session path is off: type 1 opens a turn here and the microphone
 * follows on svc55081, and the assistant's channel never hears of it (#197). Visor serves neither.
 */
private const val SVC_UNSERVED_TURN = 55080
private const val MT_TURN_OPENS = 1
private const val KEEP_SESSION = "keep_session"

/**
 * Keeps the answer timeout chosen in the app and, for answers in the glasses' own voice, Meta's session flag off.
 * On glasses that answer that with a turn Visor cannot serve, the flag goes back on and stays on.
 */
fun keepAssistantConfig(
    context: Context,
    scope: CoroutineScope,
    connection: GlassesConnection,
    config: GlassesConfig,
    settings: GlassesSettings,
    store: AssistantConfigStore,
    log: EventLog,
) {
    val prefs = context.getSharedPreferences("own_voice", Context.MODE_PRIVATE)
    // The serials of the pairs that need the session path.
    val keepSession = MutableStateFlow(prefs.getStringSet(KEEP_SESSION, null).orEmpty().toSet())
    scope.launch {
        connection.serviceData.collect { data ->
            if (data.serviceId != SVC_UNSERVED_TURN || data.messageType != MT_TURN_OPENS) return@collect
            val serial = connection.state.value.target?.serial ?: return@collect
            // Only where the flag reads off: on any other pair this service says nothing about it.
            if (serial in keepSession.value || config.state.value.values[SESSION_PATH_FLAG] != false) return@collect
            log.add("Own voice: the glasses took the question where Visor cannot answer it, so Meta's session path goes back on")
            keepSession.value += serial
            prefs.edit().putStringSet(KEEP_SESSION, keepSession.value).apply()
        }
    }
    scope.launch {
        combine(
            connection.state.map { it.link == LinkState.READY }.distinctUntilChanged(),
            store.config.map { Triple(it.enabled, it.tts == TtsPath.GLASSES, it.answerWaitSeconds.toLong()) }.distinctUntilChanged(),
            // A phone language has no glasses voice to keep. Settings come in on connect, well inside the settle below.
            settings.state.map { isPhoneVoice(settings.value(VOICE_KEY)) }.distinctUntilChanged(),
            keepSession,
        ) { ready, wanted, partner, keeping ->
            (Triple(wanted.first, wanted.second && !partner, wanted.third) to keeping).takeIf { ready }
        }.collectLatest { now ->
            val (wanted, keeping) = now ?: return@collectLatest
            val (enabled, own, wait) = wanted
            val keep = connection.state.value.target?.serial in keeping
            if (!(enabled || own || keep)) return@collectLatest
            // Let the link settle first.
            delay(SETTLE_MS)
            if (!config.readOnce(READ_MS) { log.add("Assistant: reading the glasses' configuration once") }) return@collectLatest
            val state = config.state.first { it.busy == null }
            val changes = buildMap<String, Any> {
                if (enabled && PROCESSING_TIMEOUT in state.params && (state.values[PROCESSING_TIMEOUT] as? Number)?.toLong() != wait) put(PROCESSING_TIMEOUT, wait)
                if (own && !keep && SESSION_PATH_FLAG in state.params && state.values[SESSION_PATH_FLAG] == true) put(SESSION_PATH_FLAG, false)
                if (keep && SESSION_PATH_FLAG in state.params && state.values[SESSION_PATH_FLAG] == false) put(SESSION_PATH_FLAG, true)
            }
            if (changes.isEmpty()) return@collectLatest
            if (PROCESSING_TIMEOUT in changes) log.add("Assistant: letting the glasses wait $wait s for an answer, not ${state.values[PROCESSING_TIMEOUT]}")
            when (changes[SESSION_PATH_FLAG]) {
                false -> log.add("Own voice: turning Meta's session path off, so the glasses speak answers in every language")
                true -> log.add("Own voice: turning Meta's session path back on")
                else -> Unit
            }
            config.apply(changes)
            val written = withTimeoutOrNull(WRITE_MS) {
                config.state.first { s -> s.busy == null && changes.all { (key, value) -> s.values[key] == value } }
            }
            if (written == null) return@collectLatest log.add("Assistant: the glasses did not take the change: ${config.state.value.note?.why.orEmpty()}")
            if (SESSION_PATH_FLAG !in changes) return@collectLatest
            log.add(if (restartGlassesAssistant(settings)) "Own voice: restarting the glasses' assistant to apply it" else "Own voice: restart the glasses to apply it")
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
