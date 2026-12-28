package com.macedonga.visor.core.assistant

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** How the assistant answers. The key stays in this app's private storage. */
data class AssistantConfig(
    val enabled: Boolean = true,
    val provider: Provider = Provider.CLAUDE,
    val apiKey: String = "",
    val model: String = "",
    // The model that writes each day's lines in the diary; empty, the answers' model.
    val linesModel: String = "",
    val baseUrl: String = "https://api.openai.com/v1",
    val webSearch: Boolean = false,
    // Send the glasses' microphone audio straight to the model instead of a transcript.
    val audioInput: Boolean = false,
    // Let a visual question use the glasses' camera.
    val vision: Boolean = true,
    // Include a photo from the glasses' camera with every question while vision is on.
    val alwaysPhoto: Boolean = false,
    // Let a partner-language voice command take a photo; it turns on the glasses' Robusta switch, not Developer mode.
    val voicePhotos: Boolean = false,
    // Who says the answers: the glasses' own voice, the phone's engine streamed to them, or a cloud service.
    val tts: TtsPath = TtsPath.GLASSES,
    // The cloud speech service, OpenAI compatible; the key stays out of backups like the model's.
    val ttsBaseUrl: String = "https://api.openai.com/v1",
    val ttsApiKey: String = "",
    // Normalized speech URL the current [ttsApiKey] was saved for. Empty when no key is bound.
    val ttsKeyUrl: String = "",
    val ttsModel: String = "",
    val ttsVoice: String = "",
    // Separate answer speech for ordinary Hey Meta replies; off until the wearer turns it on.
    val answerSpeech: Boolean = false,
    val answerSpeechMode: AnswerSpeechMode = AnswerSpeechMode.SPEECH,
    val answerSpeechModel: String = "",
    val answerSpeechVoice: String = "",
    val answerSpeechReserveModel: String = "",
    val answerSpeechReserveVoice: String = "",
    // Owner: hear the answer even if the chosen cloud voice fails; the wearer can turn this off.
    val answerSpeechPhone: Boolean = true,
    // GPT-Live stays experimental and off until the wearer opts in.
    val answerSpeechGptLive: Boolean = false,
    // No spoken answer when every tool the model used did what was asked, such as music that now plays.
    val quietAfterActions: Boolean = false,
    // Answers for a wearer who is blind or sees little.
    val lowVision: Boolean = false,
    // The language the wearer speaks, as a BCP 47 tag, when the glasses have no pack for it; empty, the glasses' own.
    // The phone then hears every question, the model answers in it, and the phone's voice speaks.
    val speechLanguage: String = "",
    val instructions: String = "",
    // What the wearer keeps from the assistant on the phone.
    val withheld: Set<PhoneData> = emptySet(),
    // How long a conversation is remembered after its last question.
    val memoryMinutes: Int = 10,
    // How long the glasses wait for an answer before they give up, written to them on connect.
    val answerWaitSeconds: Int = 45,
    // The ChatGPT account signed in for the ChatGPT provider, by its email; empty when signed out.
    val chatGpt: String = "",
    // The Muse this phone is paired with, by its name; empty when none.
    val muse: String = "",
    // The agent that answers everything for the AGENT provider, by its id, and its name.
    val agent: String = "",
    val agentName: String = "",
    // Who answered before it, for when it stops.
    val beforeAgent: Provider? = null,
    // The model on the phone, by its id, once one is there; and whether it answers when the provider cannot be reached.
    val onPhone: String = "",
    val withoutInternet: Boolean = false,
    // Live AI: null answers with speech recognition and the model above; a live provider connects over audio.
    val liveProvider: Provider? = null,
    val liveApiKey: String = "",
    val liveBaseUrl: String = "https://api.openai.com/v1",
    val liveModel: String = "",
    val liveVoice: String = "",
    // Apart from [webSearch]: a live model can refuse the search its service sells apart, and the session with it (#242).
    val liveWebSearch: Boolean = false,
    // Questions the wearer's own wake phrase starts go to this OpenAI-compatible server instead (#100); off while empty.
    val phraseBaseUrl: String = "",
    val phraseApiKey: String = "",
    val phraseModel: String = "",
) {
    /** The model for a question the custom wake phrase started, or null when that phrase uses the main one. */
    val phraseConfig: AssistantConfig? get() = if (phraseBaseUrl.isBlank()) null
        else copy(provider = Provider.OPENAI_COMPATIBLE, baseUrl = phraseBaseUrl, apiKey = phraseApiKey, model = phraseModel, linesModel = "")

    /** A model can answer: a service needs its key or sign-in, an OpenAI-compatible server may need neither. */
    val hasModel: Boolean get() = when (provider) {
        Provider.OPENAI_COMPATIBLE -> true
        Provider.CHATGPT -> chatGpt.isNotEmpty()
        Provider.MUSE -> muse.isNotEmpty()
        Provider.AGENT -> agent.isNotEmpty()
        Provider.PHONE -> onPhone.isNotEmpty()
        else -> apiKey.isNotBlank()
    }

    /** The API address: the service's own, or the one typed in for an OpenAI-compatible server. */
    val api: String get() = if (provider == Provider.OPENAI_COMPATIBLE) baseUrl else provider.api

    /** The model asked: the one chosen, or the provider's own default. */
    val answerModel: String get() = model.ifBlank { provider.defaultModel }

    /** Live AI uses the same provider as the main model, so its key and server address are shared. */
    val liveSameProvider: Boolean get() = liveProvider != null && liveProvider == provider

    val effectiveLiveKey: String get() = if (liveSameProvider) apiKey else liveApiKey

    val effectiveLiveApi: String get() = when (val p = liveProvider) {
        null -> ""
        Provider.OPENAI_COMPATIBLE -> if (liveSameProvider) baseUrl else liveBaseUrl
        else -> p.api
    }

    val effectiveLiveModel: String get() = liveModel.ifBlank { liveProvider?.liveDefaultModel.orEmpty() }

    val effectiveLiveVoice: String get() = liveVoice.ifBlank { liveProvider?.liveDefaultVoice.orEmpty() }

    /** A live audio-to-audio model is chosen and ready to open a session. */
    val hasLiveModel: Boolean get() = when (liveProvider) {
        null -> false
        Provider.OPENAI_COMPATIBLE -> effectiveLiveApi.isNotBlank() && effectiveLiveModel.isNotBlank()
        else -> effectiveLiveKey.isNotBlank() && effectiveLiveModel.isNotBlank()
    }
}

/** A service the assistant sends questions to: the person's leave is kept under [id], and [name] is what they read. */
data class AiService(val id: String, val name: String)

/** The person has not allowed [service] to get questions, so nothing went to it. */
class NotAllowed(val service: AiService) : IllegalStateException("${service.name} is not allowed to get questions")

private fun serviceAt(provider: Provider, url: String): AiService =
    if (provider != Provider.OPENAI_COMPATIBLE) AiService(provider.name, provider.title)
    else url.substringAfter("://").substringBefore('/').let { AiService("server $it", it) }

/** Where the questions go. */
val AssistantConfig.service: AiService get() = if (provider == Provider.AGENT) AiService("agent $agent", agentName) else serviceAt(provider, baseUrl)

/** Where Live AI's audio and camera go, when it has a provider of its own. */
val AssistantConfig.liveService: AiService? get() = liveProvider?.let { serviceAt(it, effectiveLiveApi) }

/** Every service set up to get questions, each once. What stays on the phone is none. */
val AssistantConfig.services: List<AiService> get() = listOfNotNull(
    service.takeIf { hasModel && provider != Provider.PHONE },
    liveService.takeIf { hasLiveModel },
    phraseConfig?.service,
).distinct()

/** The [PhoneData] these names stand for, without the ones this Visor does not know. */
internal fun phoneDataOf(names: Collection<String>): Set<PhoneData> = PhoneData.entries.filter { it.name in names }.toSet()

/** Who says the answer out loud. */
enum class TtsPath { GLASSES, PHONE, CLOUD }

/** How a chosen answer-speech model is spoken: HTTP speech, Realtime, or experimental GPT-Live. */
enum class AnswerSpeechMode { SPEECH, REALTIME, GPT_LIVE }

internal const val OPENAI_SPEECH_API = "https://api.openai.com/v1"

/** True when [url] is OpenAI's speech API. Scheme and host ignore case; the path does not. */
fun isOpenAiSpeechUrl(url: String): Boolean = sameSpeechUrl(url, OPENAI_SPEECH_API)

fun normalizeSpeechUrl(url: String): String = url.trim().trimEnd('/')

private data class SpeechUrlParts(val scheme: String, val host: String, val rest: String)

private fun speechUrlParts(url: String): SpeechUrlParts? {
    val raw = normalizeSpeechUrl(url)
    val split = raw.indexOf("://")
    if (split <= 0) return null
    val scheme = raw.substring(0, split)
    val after = raw.substring(split + 3)
    val slash = after.indexOf('/')
    val host = if (slash < 0) after else after.substring(0, slash)
    val rest = if (slash < 0) "" else after.substring(slash)
    if (host.isEmpty()) return null
    return SpeechUrlParts(scheme, host, rest)
}

/** Same speech service: scheme and host ignore case, path and the rest do not. */
fun sameSpeechUrl(a: String, b: String): Boolean {
    val left = speechUrlParts(a) ?: return false
    val right = speechUrlParts(b) ?: return false
    return left.scheme.equals(right.scheme, ignoreCase = true) &&
        left.host.equals(right.host, ignoreCase = true) &&
        left.rest == right.rest
}

/** The speech key may go to [url] only when it was saved for that same speech service. */
fun AssistantConfig.speechKeyFor(url: String): String {
    if (ttsApiKey.isBlank()) return ""
    if (!sameSpeechUrl(url, ttsBaseUrl)) return ""
    val bound = ttsKeyUrl.ifBlank { ttsBaseUrl }
    if (!sameSpeechUrl(url, bound)) return ""
    return ttsApiKey
}

/**
 * Keep the speech key bound to the address it was saved for. A new address does not receive it.
 * Returning to the old address can use it again. Saving a key binds it to the current address.
 */
internal fun bindSpeechKey(before: AssistantConfig, next: AssistantConfig): AssistantConfig {
    val url = normalizeSpeechUrl(next.ttsBaseUrl)
    val key = next.ttsApiKey.trim()
    if (key.isEmpty()) return next.copy(ttsApiKey = "", ttsKeyUrl = "")
    val keyChanged = key != before.ttsApiKey.trim()
    val explicit = normalizeSpeechUrl(next.ttsKeyUrl)
    val previousBound = normalizeSpeechUrl(before.ttsKeyUrl)
    if (keyChanged && (explicit.isEmpty() || explicit == previousBound || sameSpeechUrl(explicit, url))) {
        return next.copy(ttsApiKey = key, ttsKeyUrl = url)
    }
    val bound = explicit.ifBlank { previousBound }.ifBlank { normalizeSpeechUrl(before.ttsBaseUrl) }
    return next.copy(ttsApiKey = key, ttsKeyUrl = bound)
}

/** Encrypted backup may carry the speech key only when it belongs to the address being saved. */
fun speechBackupKey(config: AssistantConfig): String? {
    val key = config.speechKeyFor(config.ttsBaseUrl)
    return key.takeIf { it.isNotBlank() }
}

/** Binding restored with a speech key: the saved binding, or the backup address for an older file. */
fun restoredSpeechKeyUrl(backupUrl: String, backupKeyUrl: String, keyPresent: Boolean): String {
    if (!keyPresent) return ""
    return normalizeSpeechUrl(backupKeyUrl).ifBlank { normalizeSpeechUrl(backupUrl) }
}

/** New answer speech runs only for the exact OpenAI speech address. Otherwise the previous TTS path stays. */
fun answerSpeechActive(config: AssistantConfig): Boolean =
    config.answerSpeech && isOpenAiSpeechUrl(config.ttsBaseUrl)

/** Languages the wearer can speak that the glasses have no pack for, heard and spoken by the phone. */
val SPEECH_LANGUAGES = listOf(
    "ru-RU", "uk-UA", "pl-PL", "cs-CZ", "ro-RO", "hu-HU", "el-GR", "sv-SE", "da-DK", "nb-NO", "fi-FI",
    "he-IL", "ar-SA", "vi-VN", "id-ID", "th-TH",
)

/** The waits offered: 20 is the glasses' own; their watchdog ends a turn still processing at 60. */
val ANSWER_WAITS = listOf(20, 30, 45, 55)

class AssistantConfigStore(private val prefs: Prefs) {

    private val _config = MutableStateFlow(load())
    val config: StateFlow<AssistantConfig> = _config.asStateFlow()

    private val _sessionVoices = MutableStateFlow(prefs.getStringSet(SESSION_VOICES, null).orEmpty().toSet())
    /** Voices the glasses spoke session turns in, where the phone speaks. */
    val sessionVoices: StateFlow<Set<String>> = _sessionVoices.asStateFlow()

    fun markSessionVoice(voice: String) = setSessionVoices { it + voice }

    /** A plain turn in [voice]: the glasses speak it again, as after Visor turned their session path off. */
    fun forgetSessionVoice(voice: String) = setSessionVoices { it - voice }

    private fun setSessionVoices(change: (Set<String>) -> Set<String>) {
        _sessionVoices.update(change)
        prefs.edit().putStringSet(SESSION_VOICES, _sessionVoices.value).apply()
    }

    /** The [Fields] found for an address and model, kept until either changes. */
    fun fields(key: String): Fields? = runCatching {
        JSONObject(prefs.getString(FIELDS, null) ?: return null).optJSONObject(key)
            ?.let { Fields(it.getBoolean("reasoning_off"), it.getBoolean("completion_tokens"), it.optBoolean("thinks")) }
    }.getOrNull()

    fun keep(key: String, fields: Fields) {
        val all = runCatching { JSONObject(prefs.getString(FIELDS, null) ?: "{}") }.getOrDefault(JSONObject())
        all.put(key, JSONObject().put("reasoning_off", fields.reasoningOff).put("completion_tokens", fields.completionTokens).put("thinks", fields.thinks))
        prefs.edit().putString(FIELDS, all.toString()).apply()
    }

    private val _consent = MutableStateFlow(
        prefs.getStringSet(ALLOWED, null).orEmpty().associateWith { true } + prefs.getStringSet(REFUSED, null).orEmpty().associateWith { false },
    )
    /** The person's answer for each service by its id: true to send it questions, false for not now. */
    val consent: StateFlow<Map<String, Boolean>> = _consent.asStateFlow()

    fun allows(service: AiService): Boolean = service.id == Provider.PHONE.name || _consent.value[service.id] == true

    fun answer(service: AiService, allowed: Boolean) {
        _consent.update { it + (service.id to allowed) }
        val all = _consent.value
        prefs.edit()
            .putStringSet(ALLOWED, all.filterValues { it }.keys)
            .putStringSet(REFUSED, all.filterValues { !it }.keys)
            .apply()
    }

    private val _noSearch = MutableStateFlow(prefs.getStringSet(NO_SEARCH, null).orEmpty().toSet())
    /** The provider and model pairs that refused a web search, so their answers go without it. */
    val noSearch: StateFlow<Set<String>> = _noSearch.asStateFlow()

    fun cannotSearch(c: AssistantConfig): Boolean = modelKey(c) in _noSearch.value

    fun markCannotSearch(c: AssistantConfig) = setNoSearch(_noSearch.value + modelKey(c))

    private fun setNoSearch(keys: Set<String>) {
        _noSearch.value = keys
        prefs.edit().putStringSet(NO_SEARCH, keys).apply()
    }

    private val _noAudio = MutableStateFlow(prefs.getStringSet(NO_AUDIO, null).orEmpty().toSet())
    /** The provider and model pairs that refused audio input, so their answers go from the transcript. */
    val noAudio: StateFlow<Set<String>> = _noAudio.asStateFlow()

    fun cannotHear(c: AssistantConfig): Boolean = modelKey(c) in _noAudio.value

    fun markCannotHear(c: AssistantConfig) = setNoAudio(_noAudio.value + modelKey(c))

    private fun setNoAudio(keys: Set<String>) {
        _noAudio.value = keys
        prefs.edit().putStringSet(NO_AUDIO, keys).apply()
    }

    /**
     * Another provider, with the key and models it had last time; the ones left keep theirs for the way back. A
     * ChatGPT sign-in stays with ChatGPT.
     */
    fun switchProvider(to: Provider) {
        val c = _config.value
        if (c.provider == to) return
        val slots = runCatching { JSONObject(prefs.getString(SLOTS, null) ?: "{}") }.getOrDefault(JSONObject())
        slots.put(c.provider.name, JSONObject().put("key", c.apiKey).put("model", c.model).put("lines", c.linesModel))
        prefs.edit().putString(SLOTS, slots.toString()).apply()
        val slot = slots.optJSONObject(to.name)
        // If Live AI was sharing the old provider's key, keep that key on Live AI now that the main provider moved.
        val carriedLiveKey = if (c.liveProvider == c.provider && c.liveApiKey.isBlank()) c.apiKey else c.liveApiKey
        val carriedLiveUrl = if (c.liveProvider == Provider.OPENAI_COMPATIBLE && c.provider == Provider.OPENAI_COMPATIBLE) c.baseUrl else c.liveBaseUrl
        update {
            it.copy(
                provider = to,
                apiKey = slot?.optString("key").orEmpty(),
                model = slot?.optString("model").orEmpty(),
                linesModel = slot?.optString("lines").orEmpty(),
                liveApiKey = carriedLiveKey,
                liveBaseUrl = carriedLiveUrl,
            )
        }
    }

    /** Has the agent [id] answer every question, or with none the provider from before it. */
    fun answerWith(id: String?, name: String = "") {
        val c = _config.value
        if (id != null) {
            val before = if (c.provider == Provider.AGENT) c.beforeAgent else c.provider
            switchProvider(Provider.AGENT)
            update { it.copy(agent = id, agentName = name, beforeAgent = before) }
        } else if (c.provider == Provider.AGENT) {
            switchProvider(c.beforeAgent ?: Provider.CLAUDE)
            update { it.copy(agent = "", agentName = "", beforeAgent = null) }
        }
    }

    /** Another Live AI provider (or null for the main text model), keeping each provider's key, model and voice. */
    fun switchLiveProvider(to: Provider?) {
        val c = _config.value
        if (c.liveProvider == to) return
        val liveSlots = runCatching { JSONObject(prefs.getString(LIVE_SLOTS, null) ?: "{}") }.getOrDefault(JSONObject())
        c.liveProvider?.let { prev ->
            liveSlots.put(
                prev.name,
                JSONObject().put("key", c.effectiveLiveKey).put("model", c.liveModel).put("voice", c.liveVoice).put("url", c.effectiveLiveApi),
            )
            prefs.edit().putString(LIVE_SLOTS, liveSlots.toString()).apply()
        }
        if (to == null) {
            update { it.copy(liveProvider = null) }
            return
        }
        val slot = liveSlots.optJSONObject(to.name)
        val mainSlots = runCatching { JSONObject(prefs.getString(SLOTS, null) ?: "{}") }.getOrDefault(JSONObject())
        val key = slot?.optString("key").orEmpty().ifBlank { mainSlots.optJSONObject(to.name)?.optString("key").orEmpty() }
        update {
            it.copy(
                liveProvider = to,
                liveApiKey = key,
                liveModel = slot?.optString("model").orEmpty(),
                liveVoice = slot?.optString("voice").orEmpty(),
                liveBaseUrl = if (to == Provider.OPENAI_COMPATIBLE) slot?.optString("url")?.takeIf { u -> u.isNotBlank() } ?: it.liveBaseUrl else it.liveBaseUrl,
            )
        }
    }

    /** Every provider's saved key and models, including the active one, for an encrypted backup. */
    fun exportSlots(): JSONObject {
        val slots = runCatching { JSONObject(prefs.getString(SLOTS, null) ?: "{}") }.getOrDefault(JSONObject())
        val c = _config.value
        slots.put(c.provider.name, JSONObject().put("key", c.apiKey).put("model", c.model).put("lines", c.linesModel))
        return slots
    }

    /** Merges saved provider slots from an encrypted backup. */
    fun importSlots(incoming: JSONObject) {
        val slots = runCatching { JSONObject(prefs.getString(SLOTS, null) ?: "{}") }.getOrDefault(JSONObject())
        for (name in incoming.keys()) {
            val o = incoming.optJSONObject(name) ?: continue
            if (Provider.entries.none { it.name == name }) continue
            slots.put(
                name,
                JSONObject()
                    .put("key", o.optString("key"))
                    .put("model", o.optString("model"))
                    .put("lines", o.optString("lines")),
            )
        }
        prefs.edit().putString(SLOTS, slots.toString()).apply()
    }

    /** Every Live AI provider's saved key, model, voice and URL, including the active one, for an encrypted backup. */
    fun exportLiveSlots(): JSONObject {
        val slots = runCatching { JSONObject(prefs.getString(LIVE_SLOTS, null) ?: "{}") }.getOrDefault(JSONObject())
        val c = _config.value
        c.liveProvider?.let { p ->
            slots.put(
                p.name,
                JSONObject().put("key", c.effectiveLiveKey).put("model", c.liveModel).put("voice", c.liveVoice).put("url", c.effectiveLiveApi),
            )
        }
        return slots
    }

    /** Merges saved Live AI provider slots from an encrypted backup. */
    fun importLiveSlots(incoming: JSONObject) {
        val slots = runCatching { JSONObject(prefs.getString(LIVE_SLOTS, null) ?: "{}") }.getOrDefault(JSONObject())
        for (name in incoming.keys()) {
            val o = incoming.optJSONObject(name) ?: continue
            if (Provider.entries.none { it.name == name && it.live }) continue
            slots.put(
                name,
                JSONObject()
                    .put("key", o.optString("key"))
                    .put("model", o.optString("model"))
                    .put("voice", o.optString("voice"))
                    .put("url", o.optString("url")),
            )
        }
        prefs.edit().putString(LIVE_SLOTS, slots.toString()).apply()
    }

    fun update(change: (AssistantConfig) -> AssistantConfig) {
        val before = _config.value
        val next = bindSpeechKey(before, change(before))
        // Turned on again, search and audio are tried again with every model.
        if (next.webSearch && !before.webSearch && _noSearch.value.isNotEmpty()) setNoSearch(emptySet())
        if (next.audioInput && !before.audioInput && _noAudio.value.isNotEmpty()) setNoAudio(emptySet())
        // What a server took holds for the address and models it was found with.
        val moved = next.provider != before.provider || next.baseUrl != before.baseUrl || next.model != before.model ||
            next.linesModel != before.linesModel
        prefs.edit()
            .apply { if (moved) remove(FIELDS) }
            .putBoolean("enabled", next.enabled)
            .putString("provider", next.provider.name)
            .putString("api_key", next.apiKey)
            .putString("model", next.model)
            .putString("lines_model", next.linesModel)
            .putString("base_url", next.baseUrl)
            .putBoolean("web_search", next.webSearch)
            .putBoolean("audio_input", next.audioInput)
            .putBoolean("vision", next.vision)
            .putBoolean("always_photo", next.alwaysPhoto)
            .putBoolean("voice_photos", next.voicePhotos)
            .putString("tts", next.tts.name)
            .putString("tts_base_url", next.ttsBaseUrl)
            .putString("tts_api_key", next.ttsApiKey)
            .putString("tts_key_url", next.ttsKeyUrl)
            .putString("tts_model", next.ttsModel)
            .putString("tts_voice", next.ttsVoice)
            .putBoolean("answer_speech", next.answerSpeech)
            .putString("answer_speech_mode", next.answerSpeechMode.name)
            .putString("answer_speech_model", next.answerSpeechModel)
            .putString("answer_speech_voice", next.answerSpeechVoice)
            .putString("answer_speech_reserve_model", next.answerSpeechReserveModel)
            .putString("answer_speech_reserve_voice", next.answerSpeechReserveVoice)
            .putBoolean("answer_speech_phone", next.answerSpeechPhone)
            .putBoolean("answer_speech_gpt_live", next.answerSpeechGptLive)
            .putString("phrase_base_url", next.phraseBaseUrl)
            .putString("phrase_api_key", next.phraseApiKey)
            .putString("phrase_model", next.phraseModel)
            .putBoolean("quiet_after_actions", next.quietAfterActions)
            .putBoolean("low_vision", next.lowVision)
            .putString("speech_language", next.speechLanguage)
            .putString("instructions", next.instructions)
            .putStringSet("withheld", next.withheld.map { it.name }.toSet())
            .putInt("memory_minutes", next.memoryMinutes)
            .putInt("answer_wait_s", next.answerWaitSeconds)
            .putString("chatgpt", next.chatGpt)
            .putString("muse", next.muse)
            .putString("agent", next.agent).putString("agentName", next.agentName).putString("beforeAgent", next.beforeAgent?.name)
            .putString("onPhone", next.onPhone).putBoolean("withoutInternet", next.withoutInternet)
            .putString("live_provider", next.liveProvider?.name.orEmpty())
            .putString("live_api_key", next.liveApiKey)
            .putString("live_base_url", next.liveBaseUrl)
            .putString("live_model", next.liveModel)
            .putString("live_voice", next.liveVoice)
            .putBoolean("live_web_search", next.liveWebSearch)
            .apply()
        _config.value = next
    }

    private fun load(): AssistantConfig {
        val d = AssistantConfig()
        val baseUrl = prefs.getString("base_url", d.baseUrl).orEmpty()
        val provider = runCatching { Provider.valueOf(prefs.getString("provider", null).orEmpty()) }.getOrDefault(d.provider)
        val liveBaseUrl = prefs.getString("live_base_url", d.liveBaseUrl).orEmpty()
        val rawLiveProvider = prefs.getString("live_provider", "").orEmpty()
            .takeIf { it.isNotEmpty() }
            ?.let { runCatching { Provider.valueOf(it) }.getOrNull() }
            ?.takeIf { it.live }
        val liveProvider = if (rawLiveProvider == Provider.OPENAI_COMPATIBLE) Provider.at(liveBaseUrl)?.takeIf { it.live } ?: rawLiveProvider else rawLiveProvider
        return AssistantConfig(
            enabled = prefs.getBoolean("enabled", d.enabled),
            // A known service's address typed in by hand is that service's preset.
            provider = if (provider == Provider.OPENAI_COMPATIBLE) Provider.at(baseUrl) ?: provider else provider,
            apiKey = prefs.getString("api_key", d.apiKey).orEmpty(),
            model = prefs.getString("model", d.model).orEmpty(),
            linesModel = prefs.getString("lines_model", d.linesModel).orEmpty(),
            baseUrl = baseUrl,
            webSearch = prefs.getBoolean("web_search", d.webSearch),
            audioInput = prefs.getBoolean("audio_input", d.audioInput),
            vision = prefs.getBoolean("vision", d.vision),
            alwaysPhoto = prefs.getBoolean("always_photo", d.alwaysPhoto),
            voicePhotos = prefs.getBoolean("voice_photos", d.voicePhotos),
            // Before "tts", a boolean chose the glasses' voice or the phone's.
            tts = prefs.getString("tts", null)?.let { runCatching { TtsPath.valueOf(it) }.getOrNull() }
                ?: if (prefs.getBoolean("glasses_voice", true)) TtsPath.GLASSES else TtsPath.PHONE,
            ttsBaseUrl = prefs.getString("tts_base_url", d.ttsBaseUrl).orEmpty(),
            ttsApiKey = prefs.getString("tts_api_key", d.ttsApiKey).orEmpty(),
            ttsKeyUrl = prefs.getString("tts_key_url", null)?.let(::normalizeSpeechUrl)
                ?: prefs.getString("tts_base_url", d.ttsBaseUrl).orEmpty().let(::normalizeSpeechUrl)
                    .takeIf { prefs.getString("tts_api_key", d.ttsApiKey).orEmpty().isNotBlank() }.orEmpty(),
            ttsModel = prefs.getString("tts_model", d.ttsModel).orEmpty(),
            ttsVoice = prefs.getString("tts_voice", d.ttsVoice).orEmpty(),
            answerSpeech = prefs.getBoolean("answer_speech", d.answerSpeech),
            answerSpeechMode = prefs.getString("answer_speech_mode", null)?.let { runCatching { AnswerSpeechMode.valueOf(it) }.getOrNull() }
                ?: d.answerSpeechMode,
            answerSpeechModel = prefs.getString("answer_speech_model", d.answerSpeechModel).orEmpty(),
            answerSpeechVoice = prefs.getString("answer_speech_voice", d.answerSpeechVoice).orEmpty(),
            answerSpeechReserveModel = prefs.getString("answer_speech_reserve_model", d.answerSpeechReserveModel).orEmpty(),
            answerSpeechReserveVoice = prefs.getString("answer_speech_reserve_voice", d.answerSpeechReserveVoice).orEmpty(),
            answerSpeechPhone = prefs.getBoolean("answer_speech_phone", d.answerSpeechPhone),
            answerSpeechGptLive = prefs.getBoolean("answer_speech_gpt_live", d.answerSpeechGptLive),
            phraseBaseUrl = prefs.getString("phrase_base_url", d.phraseBaseUrl).orEmpty(),
            phraseApiKey = prefs.getString("phrase_api_key", d.phraseApiKey).orEmpty(),
            phraseModel = prefs.getString("phrase_model", d.phraseModel).orEmpty(),
            quietAfterActions = prefs.getBoolean("quiet_after_actions", d.quietAfterActions),
            lowVision = prefs.getBoolean("low_vision", d.lowVision),
            speechLanguage = prefs.getString("speech_language", d.speechLanguage).orEmpty(),
            instructions = prefs.getString("instructions", d.instructions).orEmpty(),
            withheld = phoneDataOf(prefs.getStringSet("withheld", null).orEmpty()),
            memoryMinutes = prefs.getInt("memory_minutes", d.memoryMinutes),
            answerWaitSeconds = prefs.getInt("answer_wait_s", d.answerWaitSeconds),
            chatGpt = prefs.getString("chatgpt", d.chatGpt).orEmpty(),
            muse = prefs.getString("muse", d.muse).orEmpty(),
            agent = prefs.getString("agent", d.agent).orEmpty(),
            agentName = prefs.getString("agentName", d.agentName).orEmpty(),
            beforeAgent = prefs.getString("beforeAgent", null)?.let { name -> Provider.entries.firstOrNull { it.name == name } },
            onPhone = prefs.getString("onPhone", d.onPhone).orEmpty(),
            withoutInternet = prefs.getBoolean("withoutInternet", d.withoutInternet),
            liveProvider = liveProvider,
            liveApiKey = prefs.getString("live_api_key", d.liveApiKey).orEmpty(),
            liveBaseUrl = liveBaseUrl,
            liveModel = prefs.getString("live_model", d.liveModel).orEmpty(),
            liveVoice = prefs.getString("live_voice", d.liveVoice).orEmpty(),
            // One switch was for both before.
            liveWebSearch = prefs.getBoolean("live_web_search", prefs.getBoolean("web_search", d.liveWebSearch)),
        )
    }

    private companion object {
        const val FIELDS = "server_fields"
        const val SESSION_VOICES = "session_voices"
        const val NO_SEARCH = "no_search"
        const val NO_AUDIO = "no_audio"
        const val SLOTS = "provider_slots"
        const val LIVE_SLOTS = "live_provider_slots"
        const val ALLOWED = "ai_allowed"
        const val REFUSED = "ai_refused"

        fun modelKey(c: AssistantConfig) = "${c.provider.name} ${c.answerModel}"
    }
}
