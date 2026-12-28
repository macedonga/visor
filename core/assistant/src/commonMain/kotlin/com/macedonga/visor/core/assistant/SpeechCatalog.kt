package com.macedonga.visor.core.assistant

import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext

/** A speech model the catalog has proved for one [mode]. */
data class SpeechModel(val id: String, val mode: AnswerSpeechMode, val experimental: Boolean = false)

/** A voice documented or listed for one speech model. */
data class SpeechVoice(val id: String)

/** What a catalog request is tied to, so a late answer cannot replace another pair. */
data class SpeechCatalogKey(val mode: AnswerSpeechMode, val modelId: String, val baseUrl: String)

fun AssistantConfig.speechCatalogKey(): SpeechCatalogKey =
    SpeechCatalogKey(answerSpeechMode, answerSpeechModel, ttsBaseUrl.trim().trimEnd('/'))

fun AssistantConfig.speechConfig(): SpeechConfig = SpeechConfig(
    baseUrl = ttsBaseUrl.trim().trimEnd('/').ifEmpty { OPENAI_SPEECH_API },
    apiKey = speechKeyFor(ttsBaseUrl.ifBlank { OPENAI_SPEECH_API }),
    mode = speechModeOf(answerSpeechModel) ?: answerSpeechMode,
    model = answerSpeechModel,
    voice = answerSpeechVoice,
)

/** Host, key and the chosen pair for one speech adapter. */
data class SpeechConfig(
    val baseUrl: String,
    val apiKey: String,
    val mode: AnswerSpeechMode,
    val model: String,
    val voice: String,
)

private val OPENAI_SPEECH_MODELS = listOf(
    SpeechModel("tts-1", AnswerSpeechMode.SPEECH),
    SpeechModel("tts-1-hd", AnswerSpeechMode.SPEECH),
    SpeechModel("gpt-4o-mini-tts", AnswerSpeechMode.SPEECH),
)

private val OPENAI_REALTIME_MODELS = listOf(
    SpeechModel("gpt-realtime-2.1-mini", AnswerSpeechMode.REALTIME),
)

private val TTS1_VOICES = listOf("alloy", "ash", "coral", "echo", "fable", "onyx", "nova", "sage", "shimmer")
private val MINI_TTS_VOICES = listOf("alloy", "ash", "ballad", "coral", "echo", "fable", "nova", "onyx", "sage", "shimmer", "verse", "marin", "cedar")
private val REALTIME_VOICES = listOf("alloy", "ash", "ballad", "coral", "echo", "sage", "shimmer", "verse", "marin", "cedar")
private val LIVE_VOICES = listOf("marin", "gleam", "meridian", "halo", "vesper", "willow", "stone", "pearl", "quartz", "ripple")

/** Documented Live AI voices for [model], without changing Live AI settings. */
fun liveVoicesFor(model: String): List<String> {
    val id = model.trim().lowercase()
    return when {
        id.startsWith("gpt-live") -> LIVE_VOICES
        "realtime" in id -> REALTIME_VOICES
        else -> emptyList()
    }
}

fun speechModeOf(modelId: String): AnswerSpeechMode? {
    val id = modelId.trim().lowercase()
    return when {
        id.startsWith("gpt-live") -> AnswerSpeechMode.GPT_LIVE
        id == "gpt-realtime-2.1-mini" -> AnswerSpeechMode.REALTIME
        id == "tts-1" || id == "tts-1-hd" || id == "gpt-4o-mini-tts" -> AnswerSpeechMode.SPEECH
        else -> null
    }
}

/** Models the catalog can show for [config]. Absence of a list is not compatibility. */
suspend fun speechModels(config: SpeechConfig): List<SpeechModel> = withContext(Dispatchers.IO) {
    val base = config.baseUrl.trim().trimEnd('/')
    if (base.isEmpty()) return@withContext emptyList()
    if (isOpenAiSpeechUrl(base)) {
        // One list: known Speech models and the separate Realtime model. GPT-Live is not offered for answers.
        return@withContext OPENAI_SPEECH_MODELS + OPENAI_REALTIME_MODELS
    }
    emptyList()
}

/** Voices allowed for [model] on [config]. OpenAI voices are documented, not guessed from a live catalog. */
suspend fun speechVoices(config: SpeechConfig, model: SpeechModel): List<SpeechVoice> = withContext(Dispatchers.IO) {
    val base = config.baseUrl.trim().trimEnd('/')
    if (isOpenAiSpeechUrl(base)) {
        val ids = when (model.mode) {
            AnswerSpeechMode.SPEECH -> if (model.id == "gpt-4o-mini-tts") MINI_TTS_VOICES else TTS1_VOICES
            AnswerSpeechMode.REALTIME -> REALTIME_VOICES
            AnswerSpeechMode.GPT_LIVE -> emptyList()
        }
        return@withContext ids.map(::SpeechVoice)
    }
    if (model.mode != AnswerSpeechMode.SPEECH) return@withContext emptyList()
    thirdPartySpeechVoices(config, model.id)
}

internal fun knownSpeechModel(config: SpeechConfig): SpeechModel? {
    val id = config.model.trim()
    if (id.isEmpty() || !isOpenAiSpeechUrl(config.baseUrl)) return null
    return (OPENAI_SPEECH_MODELS + OPENAI_REALTIME_MODELS).firstOrNull { it.id.equals(id, ignoreCase = true) }
}

private suspend fun thirdPartySpeechVoices(config: SpeechConfig, model: String): List<SpeechVoice> {
    val voices = speechVoices(AssistantConfig(ttsBaseUrl = config.baseUrl, ttsApiKey = config.apiKey, ttsModel = model))
    return voices.map(::SpeechVoice)
}

/** Known OpenAI voices for [modelId], or empty when the service is not OpenAI. */
fun openAiSpeechVoices(modelId: String): List<String> = when (speechModeOf(modelId)) {
    AnswerSpeechMode.REALTIME -> REALTIME_VOICES
    AnswerSpeechMode.SPEECH -> if (modelId == "gpt-4o-mini-tts") MINI_TTS_VOICES else TTS1_VOICES
    else -> emptyList()
}

suspend fun probeSpeechService(config: AssistantConfig): List<ModelInfo> = withContext(Dispatchers.IO) {
    val base = normalizeSpeechUrl(config.ttsBaseUrl)
    if (base.isEmpty()) throw AnswerSpeechError("no speech service is set")
    val key = config.speechKeyFor(base)
    if (key.isBlank() && (isOpenAiSpeechUrl(base) || config.ttsApiKey.isNotBlank())) throw AnswerSpeechError(SPEECH_NO_KEY)
    val headers = if (key.isNotBlank()) mapOf("Authorization" to "Bearer ${key.trim()}") else emptyMap()
    val reply = http("$base/models", headers, null, connectMs = 8_000, readMs = 10_000, followRedirects = false)
    if (reply.code in 300..399) throw AnswerSpeechError("speech redirect refused")
    if (reply.code == 401 || reply.code == 403) throw AnswerSpeechError(SPEECH_NO_KEY)
    if (reply.code !in 200..299) throw AnswerSpeechError("speech HTTP ${reply.code}")
    val data = JSONObject(reply.text).optJSONArray("data") ?: JSONArray()
    val listed = data.objects().mapNotNull { item ->
        val id = item.optString("id").trim()
        if (id.isEmpty()) null else ModelInfo(id, item.optString("name").ifBlank { id }, 0L)
    }
    if (isOpenAiSpeechUrl(base)) {
        val allowed = (OPENAI_SPEECH_MODELS + OPENAI_REALTIME_MODELS).map { it.id }.toSet()
        listed.filter { it.id in allowed }
    } else {
        listed
    }
}

fun speechPairAllowed(config: AssistantConfig, modelId: String, voiceId: String): Boolean {
    if (modelId.isBlank() || voiceId.isBlank()) return false
    if (!isOpenAiSpeechUrl(config.ttsBaseUrl)) return false
    if (speechModeOf(modelId) == AnswerSpeechMode.GPT_LIVE) return false
    val speech = config.speechConfig().copy(model = modelId, voice = voiceId, mode = speechModeOf(modelId) ?: AnswerSpeechMode.SPEECH)
    val known = knownSpeechModel(speech) ?: return false
    return voiceId in openAiSpeechVoices(known.id)
}
