package com.macedonga.visor.phone

import android.content.Context
import android.net.Uri
import dagger.hilt.android.qualifiers.ApplicationContext
import java.net.HttpURLConnection
import java.net.URL
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** A YouTube Music track: the watch link that opens it, and its title. */
data class YouTubeTrack(val uri: String, val name: String)

/** Finds a track through YouTube's Data API v3 with the wearer's own Google Cloud API key; no user login. */
@Singleton
class YouTubeMusicSearch @Inject constructor(@ApplicationContext context: Context) {
    private val prefs = context.getSharedPreferences("youtube_music", Context.MODE_PRIVATE)

    var apiKey: String
        get() = prefs.getString(KEY, "").orEmpty()
        set(value) = prefs.edit().putString(KEY, value.trim()).apply()

    val ready: Boolean get() = apiKey.isNotEmpty()

    /** The first video for [query], preferring the Music category, or null; why not goes to [note]. */
    suspend fun trackFor(query: String, note: (String) -> Unit): YouTubeTrack? = withContext(Dispatchers.IO) {
        val key = apiKey
        if (key.isEmpty()) return@withContext null
        runCatching {
            val encoded = Uri.encode(query)
            // Try YouTube's Music category first; fall back to an unfiltered video search for podcasts or uncategorised tracks.
            val track = search("$SEARCH?part=snippet&type=video&videoCategoryId=10&maxResults=1&q=$encoded", key, query)
                ?: search("$SEARCH?part=snippet&type=video&maxResults=1&q=$encoded", key, query)
            if (track == null) note("YouTube Music has no track for a search of ${query.length} characters")
            track
        }.onFailure { note("YouTube Music search failed: ${it.message}") }.getOrNull()
    }

    private fun search(url: String, key: String, fallbackName: String): YouTubeTrack? {
        val items = request(url, key).optJSONArray("items") ?: return null
        val item = items.optJSONObject(0) ?: return null
        val videoId = item.optJSONObject("id")?.optString("videoId").orEmpty()
        if (videoId.isEmpty()) return null
        val title = unescapeHtml(item.optJSONObject("snippet")?.optString("title").orEmpty()).ifEmpty { fallbackName }
        return YouTubeTrack("$WATCH$videoId", title)
    }

    private fun request(url: String, key: String): JSONObject {
        val http = URL(url).openConnection() as HttpURLConnection
        try {
            http.requestMethod = "GET"
            http.connectTimeout = TIMEOUT_MS
            http.readTimeout = TIMEOUT_MS
            // Header keeps the API key out of URLs and error messages.
            http.setRequestProperty("X-Goog-Api-Key", key)
            http.setRequestProperty("Accept", "application/json")
            val code = http.responseCode
            val text = (if (code in 200..299) http.inputStream else http.errorStream)?.use { it.readBytes().decodeToString() }.orEmpty()
            if (code !in 200..299) {
                val reason = runCatching { JSONObject(text).optJSONObject("error")?.optString("message") }.getOrNull()?.takeIf { it.isNotBlank() }
                error("answered $code: ${reason ?: text.take(200)}")
            }
            return JSONObject(text)
        } finally {
            http.disconnect()
        }
    }

    private companion object {
        const val SEARCH = "https://youtube.googleapis.com/youtube/v3/search"
        const val WATCH = "https://music.youtube.com/watch?v="
        const val KEY = "api_key"
        const val TIMEOUT_MS = 8_000
        val ENTITY = Regex("&(#x[0-9a-fA-F]+|#[0-9]+|amp|lt|gt|quot|apos);")

        // YouTube Data API v3 returns HTML-escaped titles in snippet.title.
        fun unescapeHtml(text: String): String = ENTITY.replace(text) { m ->
            when (val code = m.groupValues[1]) {
                "amp" -> "&"
                "lt" -> "<"
                "gt" -> ">"
                "quot" -> "\""
                "apos" -> "'"
                else -> {
                    val cp = if (code.startsWith("#x", ignoreCase = true)) code.drop(2).toIntOrNull(16) else code.drop(1).toIntOrNull()
                    if (cp != null && cp in 0x20..0x10FFFF && cp !in 0xD800..0xDFFF) String(Character.toChars(cp)) else m.value
                }
            }
        }
    }
}
