package com.macedonga.visor.core.identity.token

import com.macedonga.visor.core.identity.httpPost
import com.macedonga.visor.core.identity.text
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/** A Meta AI token of the saved login; null when there is no login, or Meta no longer takes it. */
fun WebLoginSource.metaAiToken(): String? = try {
    cachedToken()?.let { exchangeMetaAiToken(it).value }
} catch (_: LoginRefused) {
    null
}

/** The person's Meta login traded for a Meta AI one, which Muse's servers take. A secret: never log it. */
private fun exchangeMetaAiToken(frla: String): Token {
    val body = JsonObject(mapOf("frl_access_token" to JsonPrimitive(frla))).toString()
    val headers = mapOf("Authorization" to "Bearer $frla", "Content-Type" to "application/json", "Accept" to "application/json", "User-Agent" to "Visor")
    val reply = try {
        httpPost("https://api.meta.ai/proton/login", headers, body.encodeToByteArray())
    } catch (error: Exception) {
        throw TokenError("Meta could not be reached: ${error.message}", unreachable = true)
    }
    if (reply.status == 401) throw LoginRefused("Meta AI login: HTTP 401")
    val json = runCatching { Json.parseToJsonElement(reply.body.decodeToString()).jsonObject }.getOrNull()
        ?: throw TokenError("Meta AI login: HTTP ${reply.status}, not JSON")
    val token = json.text("access_token")
    if (token.isNullOrEmpty()) throw TokenError("Meta AI login: HTTP ${reply.status}, ${json.errorMessage()?.take(200) ?: "keys ${json.sortedKeys()}"}")
    return Token(token)
}
