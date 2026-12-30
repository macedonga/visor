package com.macedonga.visor.core.assistant

import kotlin.coroutines.cancellation.CancellationException
import kotlin.io.encoding.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext

// The path is not on this service; the other request shape may be.
private class NotHere : Exception()

// "OpenAI compatible" speech has two shapes: POST audio/speech answers with the audio; some services (MiMo)
// only have chat completions with an audio object, answered base64 in the message.
private enum class SpeechShape { AUDIO_SPEECH, CHAT_AUDIO }

private val shapes = ConcurrentHashMap<String, SpeechShape>()

/** [text] spoken by the cloud speech service. The first call to an address finds out which shape it answers. */
suspend fun cloudSpeech(config: AssistantConfig, text: String): SpeechPcm = withContext(Dispatchers.IO) {
    val base = config.ttsBaseUrl.trim().trimEnd('/')
    if (base.isEmpty()) throw SpeechError("no speech service is set")
    if (config.ttsModel.isBlank()) throw SpeechError("no speech model is chosen")
    val known = shapes[base]
    for (shape in known?.let(::listOf) ?: SpeechShape.entries) {
        try {
            val wav = request(config, base, text, shape)
            shapes[base] = shape
            return@withContext parseWav(wav)
        } catch (_: NotHere) {
        }
    }
    throw SpeechError(if (known != null) "the service answered 404" else "the service has neither audio/speech nor audio in chat completions")
}

/** The voices of OpenAI's two tts-1 models. */
private val TTS1_VOICES = listOf("alloy", "ash", "coral", "echo", "fable", "onyx", "nova", "sage", "shimmer")

/** The voices OpenAI documents for its speech models and for the Realtime model that reads a text aloud; a model not here is typed in. */
private val OPENAI_VOICES = mapOf(
    "tts-1" to TTS1_VOICES,
    "tts-1-hd" to TTS1_VOICES,
    "gpt-4o-mini-tts" to listOf("alloy", "ash", "ballad", "coral", "echo", "fable", "nova", "onyx", "sage", "shimmer", "verse", "marin", "cedar"),
    "gpt-realtime-2.1-mini" to listOf("alloy", "ash", "ballad", "coral", "echo", "sage", "shimmer", "verse", "marin", "cedar"),
)

/**
 * The voices the speech service lists for its model on GET audio/voices, an extension some services have (#154):
 * `{"voices": ["alba", ...]}`, or LocalAI's `{"data": [{"model": ..., "voices": [...]}]}` (from #155). Empty when it
 * has no list, and the voice is then typed in. OpenAI lists none: the voices it documents for its own models stand in.
 */
suspend fun speechVoices(config: AssistantConfig): List<String> = withContext(Dispatchers.IO) {
    val base = config.ttsBaseUrl.trim().trimEnd('/')
    if (base.isEmpty()) return@withContext emptyList()
    if (base.equals(OPENAI_API, ignoreCase = true)) return@withContext OPENAI_VOICES[config.ttsModel.trim()].orEmpty()
    val model = config.ttsModel.takeIf { it.isNotBlank() }?.let { "?model=" + urlEncode(it) }.orEmpty()
    try {
        // The key goes to the service the wearer typed, never where a redirect points.
        val reply = http("$base/audio/voices$model", key(config), null, connectMs = 8_000, readMs = 10_000, followRedirects = false)
        if (reply.code !in 200..299) return@withContext emptyList()
        val answer = JSONObject(reply.text)
        val data = answer.optJSONArray("data")
        val groups = data?.let { d -> (0 until d.length()).mapNotNull { d.optJSONObject(it)?.takeIf { g -> g.has("voices") } } }.orEmpty()
        val list = answer.optJSONArray("voices")
            ?: (groups.firstOrNull { it.optString("model") == config.ttsModel.trim() } ?: groups.singleOrNull())?.optJSONArray("voices")
            ?: data?.takeIf { groups.isEmpty() }
            ?: return@withContext emptyList()
        (0 until list.length()).mapNotNull { i ->
            when (val v = list.opt(i)) {
                is String -> v
                is JSONObject -> v.optString("id").ifBlank { v.optString("voice_id") }.ifBlank { v.optString("name") }
                else -> null
            }?.takeIf { it.isNotBlank() }
        }.distinct()
    } catch (cancel: CancellationException) {
        throw cancel
    } catch (_: Exception) {
        emptyList()
    }
}

/** The bearer header of [config]'s key, to the service the wearer typed; none without a key. */
internal fun key(config: AssistantConfig): Map<String, String> =
    if (config.ttsApiKey.isNotBlank()) mapOf("Authorization" to "Bearer ${config.ttsApiKey.trim()}") else emptyMap()

// WAV, not raw PCM: its header carries the rate, whatever the service samples at.
private fun body(config: AssistantConfig, text: String, shape: SpeechShape): JSONObject = when (shape) {
    SpeechShape.AUDIO_SPEECH -> JSONObject().put("model", config.ttsModel).put("input", text)
        .put("voice", config.ttsVoice.ifBlank { "alloy" }).put("response_format", "wav")
    // The text to say goes in the assistant's message; the user's would be a style instruction.
    SpeechShape.CHAT_AUDIO -> JSONObject().put("model", config.ttsModel)
        .put("messages", JSONArray().put(JSONObject().put("role", "assistant").put("content", text)))
        .put("audio", JSONObject().put("format", "wav").apply { if (config.ttsVoice.isNotBlank()) put("voice", config.ttsVoice) })
}

/** Cancelled with its turn. */
private suspend fun request(config: AssistantConfig, base: String, text: String, shape: SpeechShape): ByteArray {
    val chat = shape == SpeechShape.CHAT_AUDIO
    val reply = http(
        if (chat) "$base/chat/completions" else "$base/audio/speech", mapOf("Content-Type" to "application/json") + key(config),
        body(config, text, shape).toString().encodeToByteArray(), connectMs = 8_000, readMs = 20_000,
    )
    if (reply.code !in 200..299) {
        val words = reply.text
        val message = runCatching { JSONObject(words).getJSONObject("error").getString("message") }.getOrNull()
        // A 404 with the API's own error is an answer (an unknown model); a bare one is a missing path.
        if (reply.code == 404 && message == null) throw NotHere()
        throw SpeechError(message ?: words.take(200).ifBlank { "HTTP ${reply.code}" })
    }
    if (!chat) return reply.bytes
    val data = runCatching {
        JSONObject(reply.text).getJSONArray("choices").getJSONObject(0)
            .getJSONObject("message").getJSONObject("audio").getString("data")
    }.getOrElse { throw SpeechError("the service sent no audio in its answer") }
    return Base64.Mime.withPadding(Base64.PaddingOption.PRESENT_OPTIONAL).decode(data)
}
