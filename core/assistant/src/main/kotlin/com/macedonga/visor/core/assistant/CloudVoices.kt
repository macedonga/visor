package com.macedonga.visor.core.assistant

import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

data class SpeechVoice(val id: String, val name: String)

/** Optional voice catalog on OpenAI-compatible speech services. */
suspend fun listSpeechVoices(config: AssistantConfig): List<SpeechVoice> = withContext(Dispatchers.IO) {
    val base = config.ttsBaseUrl.trim().trimEnd('/')
    val model = URLEncoder.encode(config.ttsModel, "UTF-8")
    val http = URL("$base/audio/voices?model=$model").openConnection() as HttpURLConnection
    try {
        http.connectTimeout = 5_000
        http.readTimeout = 5_000
        http.instanceFollowRedirects = false
        bearerHeaders(config.ttsApiKey.trim()).forEach(http::setRequestProperty)
        if (http.responseCode !in 200..299) return@withContext emptyList()
        val body = http.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        parseSpeechVoices(JSONObject(body), config.ttsModel)
    } finally {
        http.disconnect()
    }
}

internal fun parseSpeechVoices(body: JSONObject, model: String): List<SpeechVoice> {
    // LocalAI groups the voice arrays by model. audio.cpp and Kokoro put voices at the top level.
    val groups = body.optJSONArray("data")
    val entries = body.optJSONArray("voices") ?: groups?.let {
        (0 until it.length()).asSequence().mapNotNull(it::optJSONObject)
            .firstOrNull { group -> group.opt("model") == model }?.optJSONArray("voices")
    } ?: return emptyList()
    return (0 until entries.length()).mapNotNull { index ->
        when (val entry = entries.opt(index)) {
            is String -> entry.takeIf { it.isNotBlank() }?.let { SpeechVoice(it, it) }
            is JSONObject -> {
                val name = (entry.opt("name") as? String).orEmpty()
                val id = (entry.opt("id") as? String).orEmpty().ifBlank { name }
                id.takeIf { it.isNotBlank() }?.let { SpeechVoice(it, name.ifBlank { it }) }
            }
            else -> null
        }
    }.distinctBy { it.id }
}
