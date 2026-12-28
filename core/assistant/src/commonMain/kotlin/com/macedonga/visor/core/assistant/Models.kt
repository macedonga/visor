package com.macedonga.visor.core.assistant

import com.macedonga.visor.core.assistant.muse.MuseAccount
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext

internal const val ANTHROPIC_API = "https://api.anthropic.com/v1"

internal fun anthropicHeaders(key: String) = mapOf("x-api-key" to key, "anthropic-version" to "2023-06-01")

internal fun bearerHeaders(key: String) = if (key.isBlank()) emptyMap() else mapOf("Authorization" to "Bearer $key")

/** A model the provider offers: its id, the name it gives it, and when it came out (epoch seconds, 0 unknown). */
data class ModelInfo(val id: String, val name: String, val created: Long)

/** Why a list could not be had: the key was refused, or anything else, with the provider's words. */
class ModelsError(val refused: Boolean, message: String, val why: Refusal? = null) : Exception(message)

/** The person's ChatGPT plan, which pays for answers in place of a key. The app signs in to it. */
interface ChatGptAccount {
    /** The models the plan offers. */
    suspend fun models(): List<ModelInfo>

    /**
     * One Responses API call paid by the plan: the final response object, or an error worded as the other providers' are.
     * [heard] gets the response as it is so far, each time more of it comes.
     */
    suspend fun respond(body: JSONObject, heard: (JSONObject) -> Unit = {}): JSONObject
}

/**
 * The models the configured provider offers, newest first. Asking also proves the key: a refused key throws
 * [ModelsError] with [ModelsError.refused] set. The ChatGPT plan lists its own, through [plan].
 */
suspend fun listModels(config: AssistantConfig, plan: ChatGptAccount? = null, muse: MuseAccount? = null): List<ModelInfo> = withContext(Dispatchers.IO) {
    when (config.provider) {
        Provider.CHATGPT -> checkNotNull(plan) { "no ChatGPT sign-in" }.models()
        // A Muse has no list: it is only asked whether it still knows this phone.
        Provider.MUSE -> emptyList<ModelInfo>().also { checkNotNull(muse) { "no Muse" }.check() }
        // The agents' own page says how one is.
        Provider.AGENT, Provider.PHONE -> emptyList()
        Provider.CLAUDE -> {
            val headers = anthropicHeaders(config.apiKey)
            val all = mutableListOf<ModelInfo>()
            var after: String? = null
            do {
                val page = get("$ANTHROPIC_API/models?limit=1000" + (after?.let { "&after_id=" + urlEncode(it) } ?: ""), headers)
                val data = page.optJSONArray("data") ?: JSONArray()
                for (m in data.objects()) {
                    all += ModelInfo(m.getString("id"), m.optString("display_name").ifEmpty { m.getString("id") }, created(m.optString("created_at")))
                }
                after = if (page.optBoolean("has_more")) page.optString("last_id").ifEmpty { null } else null
            } while (after != null)
            all
        }
        else -> {
            val page = get(config.api.trimEnd('/') + "/models", bearerHeaders(config.apiKey))
            val data = page.optJSONArray("data") ?: JSONArray()
            data.objects().map { m -> ModelInfo(m.getString("id"), m.getString("id"), m.optLong("created")) }
        }
    }.sortedByDescending { it.created }
}

private fun created(iso: String): Long = runCatching { epochSecondsOf(iso) }.getOrDefault(0L)

private suspend fun get(url: String, headers: Map<String, String>): JSONObject {
    val answer = http(url, headers, null, connectMs = 5_000, readMs = 15_000)
    val code = answer.code
    val text = answer.text
    if (code !in 200..299) {
        val message = runCatching { JSONObject(text).getJSONObject("error").getString("message") }.getOrDefault(text.take(200))
        throw ModelsError(refused = code == 401 || code == 403, message = message.ifEmpty { "HTTP $code" }, why = refusalOf(code, text))
    }
    return JSONObject(text)
}

// As java.net.URLEncoder writes a form's value in UTF-8.
internal fun urlEncode(text: String): String = buildString {
    for (byte in text.encodeToByteArray()) {
        val b = byte.toInt() and 0xFF
        val c = b.toChar()
        when {
            c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c in ".-*_" -> append(c)
            c == ' ' -> append('+')
            else -> append('%').append("0123456789ABCDEF"[b shr 4]).append("0123456789ABCDEF"[b and 0x0F])
        }
    }
}
