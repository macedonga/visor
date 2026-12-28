package com.macedonga.visor.core.assistant

import com.macedonga.visor.core.assistant.mcp.AuthKind
import com.macedonga.visor.core.assistant.mcp.McpServer
import com.macedonga.visor.core.assistant.mcp.McpStore
import com.macedonga.visor.core.assistant.mcp.OAuthGrant
import com.macedonga.visor.core.assistant.mcp.Transport
import kotlin.uuid.Uuid

// The assistant's part of Visor's backup file, written and read the same way on both phones.

/** The backup's "assistant" section. The keys, the slots and the ChatGPT sign-in go in only with [includeKeys]. */
fun AssistantConfigStore.toBackup(includeKeys: Boolean): JSONObject {
    val a = config.value
    val assistantJson = JSONObject()
        .put("enabled", a.enabled).put("provider", a.provider.name).put("model", a.model).put("linesModel", a.linesModel)
        .put("baseUrl", a.baseUrl).put("webSearch", a.webSearch).put("audioInput", a.audioInput).put("vision", a.vision)
        .put("alwaysPhoto", a.alwaysPhoto).put("voicePhotos", a.voicePhotos).put("glassesVoice", a.tts == TtsPath.GLASSES)
        .put("quietAfterActions", a.quietAfterActions).put("lowVision", a.lowVision).put("speechLanguage", a.speechLanguage)
        .put("instructions", a.instructions).put("withheld", JSONArray(a.withheld.map { it.name })).put("memoryMinutes", a.memoryMinutes)
        .put("answerWaitSeconds", a.answerWaitSeconds)
        // The speech service's and Live AI's keys stay out unless explicitly encrypted, like the model's.
        .put("tts", a.tts.name).put("ttsBaseUrl", a.ttsBaseUrl).put("ttsModel", a.ttsModel).put("ttsVoice", a.ttsVoice)
        .put("answerSpeech", a.answerSpeech).put("answerSpeechMode", a.answerSpeechMode.name)
        .put("answerSpeechModel", a.answerSpeechModel).put("answerSpeechVoice", a.answerSpeechVoice)
        .put("answerSpeechReserveModel", a.answerSpeechReserveModel).put("answerSpeechReserveVoice", a.answerSpeechReserveVoice)
        .put("answerSpeechPhone", a.answerSpeechPhone).put("answerSpeechGptLive", a.answerSpeechGptLive)
        .put("liveProvider", a.liveProvider?.name.orEmpty()).put("liveBaseUrl", a.liveBaseUrl)
        .put("liveModel", a.liveModel).put("liveVoice", a.liveVoice).put("liveWebSearch", a.liveWebSearch)
        .put("phraseBaseUrl", a.phraseBaseUrl).put("phraseModel", a.phraseModel)
    if (includeKeys) {
        assistantJson
            .put("apiKey", a.apiKey)
            .also { json -> speechBackupKey(a)?.let { key -> json.put("ttsApiKey", key).put("ttsKeyUrl", a.ttsKeyUrl.ifBlank { normalizeSpeechUrl(a.ttsBaseUrl) }) } }
            .put("phraseApiKey", a.phraseApiKey)
            .put("chatGpt", a.chatGpt)
            .put("slots", exportSlots())
            .put("liveApiKey", a.liveApiKey)
            .put("liveSlots", exportLiveSlots())
    }
    return assistantJson
}

/** Puts the backup's "assistant" section [o] back. Its keys come back only from an [encrypted] backup. */
fun AssistantConfigStore.restoreBackup(o: JSONObject, encrypted: Boolean) {
    update {
        it.copy(
            enabled = o.optBoolean("enabled", it.enabled),
            // An agent answers only once it is connected on this phone, a model of the phone's once it is on it.
            provider = runCatching { Provider.valueOf(o.getString("provider")) }.getOrNull()?.takeIf { p -> p != Provider.AGENT && p != Provider.PHONE } ?: it.provider,
            apiKey = if (encrypted && o.has("apiKey")) o.optString("apiKey", it.apiKey) else it.apiKey,
            model = o.optString("model", it.model),
            linesModel = o.optString("linesModel", it.linesModel),
            baseUrl = o.optString("baseUrl", it.baseUrl),
            webSearch = o.optBoolean("webSearch", it.webSearch),
            liveWebSearch = o.optBoolean("liveWebSearch", o.optBoolean("webSearch", it.liveWebSearch)),
            audioInput = o.optBoolean("audioInput", it.audioInput),
            vision = o.optBoolean("vision", it.vision),
            alwaysPhoto = o.optBoolean("alwaysPhoto", it.alwaysPhoto),
            voicePhotos = o.optBoolean("voicePhotos", it.voicePhotos),
            // Older backups carry only the glassesVoice boolean.
            tts = TtsPath.entries.firstOrNull { p -> p.name == o.optString("tts") }
                ?: if (!o.has("glassesVoice")) it.tts else if (o.getBoolean("glassesVoice")) TtsPath.GLASSES else TtsPath.PHONE,
            ttsBaseUrl = o.optString("ttsBaseUrl", it.ttsBaseUrl),
            ttsApiKey = if (encrypted && o.has("ttsApiKey")) o.optString("ttsApiKey", it.ttsApiKey) else it.ttsApiKey,
            ttsKeyUrl = if (encrypted && o.has("ttsApiKey")) restoredSpeechKeyUrl(o.optString("ttsBaseUrl", it.ttsBaseUrl), o.optString("ttsKeyUrl"), true) else it.ttsKeyUrl,
            ttsModel = o.optString("ttsModel", it.ttsModel),
            ttsVoice = o.optString("ttsVoice", it.ttsVoice),
            answerSpeech = if (o.has("answerSpeech")) o.optBoolean("answerSpeech", it.answerSpeech) else it.answerSpeech,
            answerSpeechMode = if (o.has("answerSpeechMode")) {
                runCatching { AnswerSpeechMode.valueOf(o.optString("answerSpeechMode")) }.getOrDefault(it.answerSpeechMode)
            } else it.answerSpeechMode,
            answerSpeechModel = if (o.has("answerSpeechModel")) o.optString("answerSpeechModel", it.answerSpeechModel) else it.answerSpeechModel,
            answerSpeechVoice = if (o.has("answerSpeechVoice")) o.optString("answerSpeechVoice", it.answerSpeechVoice) else it.answerSpeechVoice,
            answerSpeechReserveModel = if (o.has("answerSpeechReserveModel")) o.optString("answerSpeechReserveModel", it.answerSpeechReserveModel) else it.answerSpeechReserveModel,
            answerSpeechReserveVoice = if (o.has("answerSpeechReserveVoice")) o.optString("answerSpeechReserveVoice", it.answerSpeechReserveVoice) else it.answerSpeechReserveVoice,
            answerSpeechPhone = if (o.has("answerSpeechPhone")) o.optBoolean("answerSpeechPhone", it.answerSpeechPhone) else it.answerSpeechPhone,
            answerSpeechGptLive = if (o.has("answerSpeechGptLive")) o.optBoolean("answerSpeechGptLive", it.answerSpeechGptLive) else it.answerSpeechGptLive,
            phraseBaseUrl = o.optString("phraseBaseUrl", it.phraseBaseUrl),
            phraseApiKey = if (encrypted && o.has("phraseApiKey")) o.optString("phraseApiKey", it.phraseApiKey) else it.phraseApiKey,
            phraseModel = o.optString("phraseModel", it.phraseModel),
            quietAfterActions = o.optBoolean("quietAfterActions", it.quietAfterActions),
            lowVision = o.optBoolean("lowVision", it.lowVision),
            speechLanguage = o.optString("speechLanguage", it.speechLanguage),
            instructions = o.optString("instructions", it.instructions),
            withheld = o.optJSONArray("withheld")?.let { a -> phoneDataOf(a.strings()) } ?: it.withheld,
            memoryMinutes = o.optInt("memoryMinutes", it.memoryMinutes),
            answerWaitSeconds = o.optInt("answerWaitSeconds", it.answerWaitSeconds),
            chatGpt = if (encrypted && o.has("chatGpt")) o.optString("chatGpt", it.chatGpt) else it.chatGpt,
            liveProvider = if (o.has("liveProvider")) {
                o.optString("liveProvider").takeIf { s -> s.isNotEmpty() }
                    ?.let { s -> runCatching { Provider.valueOf(s) }.getOrNull() }
                    ?.takeIf { p -> p.live }
            } else it.liveProvider,
            liveApiKey = if (encrypted && o.has("liveApiKey")) o.optString("liveApiKey", it.liveApiKey) else it.liveApiKey,
            liveBaseUrl = o.optString("liveBaseUrl", it.liveBaseUrl),
            liveModel = o.optString("liveModel", it.liveModel),
            liveVoice = o.optString("liveVoice", it.liveVoice),
        )
    }
    if (encrypted) {
        o.optJSONObject("slots")?.let { importSlots(it) }
        o.optJSONObject("liveSlots")?.let { importLiveSlots(it) }
    }
}

/** The backup's "integrations" section. The servers' keys and sign-ins go in only with [includeKeys]. */
fun McpStore.toBackup(includeKeys: Boolean): JSONArray = JSONArray(
    servers.value.map {
        if (includeKeys) {
            it.toJson()
        } else {
            // The servers without their keys and sign-ins, which stay on this phone.
            JSONObject().put("name", it.name).put("url", it.url).put("enabled", it.enabled).put("auth", it.auth.name)
                .put("header", it.header).put("off", JSONArray(it.off.sorted())).put("clientId", it.clientId).put("redirect", it.redirect)
        }
    },
)

/** Puts the backup's "integrations" section [a] back. A server already here changes only from an [encrypted] backup. */
fun McpStore.restoreBackup(a: JSONArray, encrypted: Boolean) {
    for (i in 0 until a.length()) {
        val o = a.optJSONObject(i) ?: continue
        val url = o.optString("url").takeIf { it.isNotBlank() } ?: continue
        val existing = servers.value.firstOrNull { it.url == url }
        if (existing != null && !encrypted) continue
        val name = o.optString("name").ifBlank { url }
        val enabled = o.optBoolean("enabled", true)
        val auth = runCatching { AuthKind.valueOf(o.optString("auth")) }.getOrDefault(AuthKind.NONE)
        val header = o.optString("header")
        val off = o.optJSONArray("off")?.strings()?.toSet().orEmpty()
        val clientId = o.optString("clientId")
        val redirect = o.optString("redirect")
        if (!encrypted) {
            add(McpServer(name = name, url = url, enabled = enabled, auth = auth, header = header, off = off, clientId = clientId, redirect = redirect))
        } else {
            val secret = o.optString("secret")
            val transport = runCatching { Transport.valueOf(o.optString("transport")) }.getOrDefault(Transport.AUTO)
            val clientSecret = o.optString("clientSecret")
            val oauth = o.optJSONObject("oauth")?.let(OAuthGrant::from)
            if (existing != null) {
                update(existing.id) { cur ->
                    cur.copy(
                        name = name, enabled = enabled, auth = auth, secret = secret, header = header, off = off,
                        transport = transport, clientId = clientId, clientSecret = clientSecret, redirect = redirect,
                        oauth = if (auth == AuthKind.OAUTH) (oauth ?: cur.oauth) else oauth,
                    )
                }
            } else {
                add(
                    McpServer(
                        id = o.optString("id").ifBlank { Uuid.random().toString() },
                        name = name, url = url, enabled = enabled, auth = auth, secret = secret, header = header, off = off,
                        transport = transport, clientId = clientId, clientSecret = clientSecret, redirect = redirect, oauth = oauth,
                    ),
                )
            }
        }
    }
}
