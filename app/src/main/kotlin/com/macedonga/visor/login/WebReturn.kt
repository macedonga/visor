package com.macedonga.visor.login

import com.macedonga.visor.core.identity.token.AuthorizeRequest
import com.macedonga.visor.core.identity.token.META_REDIRECT_URI
import java.net.URI
import java.net.URLDecoder

internal sealed interface WebResult {
    class Authorized(val code: String) : WebResult
    data object Cancelled : WebResult
    enum class Failure : WebResult { BLOCKED, REFUSED, INVALID_RETURN, STATE_MISMATCH, NETWORK, TLS, HTTP, NO_WEBVIEW, CLEAR_TIMEOUT, NO_COMMIT, RENDERER_GONE }
}

/** Only an exact Meta callback for this request can complete sign-in. */
internal class WebReturn(request: AuthorizeRequest) {
    private val state = requireNotNull(parameters(URI(request.url)).singleOrNull { it.first == "state" }?.second?.ifBlank { null })
    private val callback = URI(META_REDIRECT_URI)

    /** Null means an intermediate page on an allowed origin. */
    fun check(url: String): WebResult? {
        // Meta can leave braces and pipes unescaped in intermediate query strings.
        val uri = runCatching { URI(url.substringBefore('#').substringBefore('?')) }.getOrNull()
            ?: return WebResult.Failure.BLOCKED
        if (uri.scheme != "https" || uri.rawAuthority !in setOf("accounts.meta.com", "auth.meta.com", "www.meta.com")) {
            return WebResult.Failure.BLOCKED
        }
        if (uri.host != callback.host || uri.path != callback.path) return null
        if (uri.rawPath != callback.rawPath || '#' in url) return WebResult.Failure.INVALID_RETURN
        val params = runCatching { parameters(URI(url)) }.getOrNull() ?: return WebResult.Failure.INVALID_RETURN
        if (params.any { it.first == "error" }) return WebResult.Failure.REFUSED
        if (params.singleOrNull { it.first == "state" }?.second != state) return WebResult.Failure.STATE_MISMATCH
        val code = params.singleOrNull { it.first == "code" }?.second ?: return WebResult.Failure.INVALID_RETURN
        if (code.isBlank()) return WebResult.Failure.INVALID_RETURN
        return WebResult.Authorized(code)
    }

    private fun parameters(uri: URI) = uri.rawQuery.orEmpty().split('&').map {
        URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('=', ""), "UTF-8")
    }
}
