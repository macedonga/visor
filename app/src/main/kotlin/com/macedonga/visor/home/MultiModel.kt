package com.macedonga.visor.home

import android.util.Base64
import com.macedonga.visor.BuildConfig
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

/** Five model providers asked at once. Each gets 60 s; one that has not answered by then is cancelled and left out. */
object MultiModel {
    private const val TIMEOUT_MS = 60_000L
    const val DESCRIBE = "Describe what this photo shows in two or three sentences."

    /** The answers that came in time, by provider. Takes as long as the slowest call, and never more than 60 s. */
    suspend fun askAll(prompt: String, image: ByteArray? = null): Map<String, String> = coroutineScope {
        val calls: List<Pair<String, suspend () -> String>> = listOf(
            "Gemini" to { callGemini(prompt, image) },
            "provider2" to { callProvider2(prompt, image) },
            "provider3" to { callProvider3(prompt, image) },
            "provider4" to { callProvider4(prompt, image) },
            "provider5" to { callProvider5(prompt, image) },
        )
        // All five start together; each has its own timeout, so a slow one never holds up the others.
        calls.map { (name, call) ->
            async {
                val answer = try {
                    withTimeoutOrNull(TIMEOUT_MS) { call() }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    null // a failed call counts like a late one
                }
                answer?.takeIf { it.isNotBlank() }?.let { name to it }
            
        }.awaitAll().filterNotNull().toMap()
    }

    // runInterruptible: a blocking HTTP call inside is interrupted at the timeout, so its thread is not left waiting.

    private const val GEMINI_API = "https://generativelanguage.googleapis.com/v1beta"
    private const val GEMINI_MODEL = "gemini-flash-latest"

    /** Google's Gemini. The key is google.api.key in local.properties. */
    private suspend fun callGemini(prompt: String, image: ByteArray?): String = runInterruptible(Dispatchers.IO) {
        val key = BuildConfig.GOOGLE_API_KEY
        check(key.isNotBlank()) { "No Google API key: add google.api.key to local.properties and build again." }
        val parts = JSONArray()
        if (image != null) {
            parts.put(JSONObject().put("inlineData", JSONObject().put("mimeType", "image/jpeg").put("data", Base64.encodeToString(image, Base64.NO_WRAP))))
        }
        parts.put(JSONObject().put("text", prompt))
        val body = JSONObject().put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", parts)))
        val http = URL("$GEMINI_API/models/$GEMINI_MODEL:generateContent").openConnection() as HttpURLConnection
        try {
            http.requestMethod = "POST"
            http.connectTimeout = 15_000
            http.readTimeout = TIMEOUT_MS.toInt()
            http.doOutput = true
            http.setRequestProperty("Content-Type", "application/json")
            http.setRequestProperty("x-goog-api-key", key)
            http.outputStream.use { it.write(body.toString().toByteArray()) }
            val ok = http.responseCode in 200..299
            val text = (if (ok) http.inputStream else http.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            check(ok) {
                val why = runCatching { JSONObject(text).getJSONObject("error").getString("message") }.getOrNull() ?: text.take(200)
                "Google answered ${http.responseCode}: $why"
            }
            val answer = JSONObject(text).getJSONArray("candidates").getJSONObject(0).getJSONObject("content").getJSONArray("parts")
            (0 until answer.length()).joinToString("") { answer.getJSONObject(it).optString("text") }.trim()
        } finally {
            http.disconnect()
        }
    }

    private suspend fun callProvider2(prompt: String, image: ByteArray?): String = runInterruptible(Dispatchers.IO) {
        // ur code here
        ""
    }

    private suspend fun callProvider3(prompt: String, image: ByteArray?): String = runInterruptible(Dispatchers.IO) {
        // ur code here
        ""
    }

    private suspend fun callProvider4(prompt: String, image: ByteArray?): String = runInterruptible(Dispatchers.IO) {
        // ur code here
        ""
    }

    private suspend fun callProvider5(prompt: String, image: ByteArray?): String = runInterruptible(Dispatchers.IO) {
        // ur code here
        ""
    }
}
