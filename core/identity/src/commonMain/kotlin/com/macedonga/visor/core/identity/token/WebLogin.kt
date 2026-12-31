package com.macedonga.visor.core.identity.token

import com.macedonga.visor.core.identity.pyUrlencode
import com.macedonga.visor.core.identity.text
import com.macedonga.visor.core.protocol.Monitor
import com.macedonga.visor.core.protocol.secureRandomBytes
import kotlin.io.encoding.Base64

// One Meta login flow: these four values only work together.
private const val APP_ID = "934401142814369"
const val META_REDIRECT_URI = "https://accounts.meta.com/native/oidc/redirect/metaai"
private const val AUTHORIZE_URL = "https://accounts.meta.com/oidc/"
private const val EXCHANGE_URL = "https://api.accounts.meta.com/native/oidc/token-exchange/"

/** The URL to open. */
class AuthorizeRequest(val url: String)

/** Platform persistence for the cached FRLA token. */
interface TokenCache {
    fun read(): String?
    fun write(frla: String)
    fun clear()

    /** False when the last [read] could not look, as an iPhone's Keychain before its first unlock: no answer yet. */
    val readable: Boolean get() = true
}

private val urlBase64 = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)

/** [bytes] random bytes, base64url, no padding. */
private fun tokenUrlsafe(bytes: Int): String = urlBase64.encode(secureRandomBytes(bytes))

/** The auth code for an FRLA. Returns the token; throws [TokenError] otherwise. */
private fun exchangeCode(code: String): String {
    val payload = authPost(EXCHANGE_URL, linkedMapOf("mt_app_id" to APP_ID, "oidc_auth_code" to code, "redirect_uri" to META_REDIRECT_URI))
    val token = payload.text("access_token").orEmpty()
    val userId = payload.text("user_id").orEmpty()
    // The Meta app's own guard: it refuses the response unless both are present.
    if (token.isEmpty() || userId.isEmpty()) {
        // A refusal comes as a problem document: title, status, detail. Say what it said.
        val problem = listOf("title", "status", "detail").mapNotNull { key -> payload.text(key)?.let { "$key=$it" } }
        if (problem.isEmpty()) throw TokenError("token-exchange returned no access_token/user_id pair; keys: ${payload.sortedKeys()}")
        val refusal = "token-exchange refused the code: ${problem.joinToString(", ")}"
        throw if (payload.text("status") == "500") CodeRefused(refusal) else TokenError(refusal)
    }
    return token
}

/** Browser login to FRLA to ARAe, with the FRLA cached between runs. */
class WebLoginSource(private val cache: TokenCache) {

    private val monitor = Monitor()

    /** True when an FRLA is cached. Says nothing about whether Meta still accepts it. */
    val hasCachedLogin: Boolean
        get() = monitor.locked { loggedIn ?: (cache.read() != null).also { if (it || cache.readable) loggedIn = it } }

    private var loggedIn: Boolean? = null

    // One token for the run: each exchange opens a new Meta session, and Meta ends the older ones, with the
    // requests still in flight on them.
    private var token: Token? = null

    fun get(): Token = monitor.locked {
        token?.let { return@locked it }
        val cached = cache.read() ?: throw TokenError("not logged in to Meta")
        try {
            exchangeFrla(cached).also { token = it }
        } catch (error: TokenError) {
            // Only an FRLA Meta turned down means log in again.
            if (error is LoginRefused) throw TokenError("the saved Meta login no longer works (${error.message}); log in again")
            throw error
        }
    }

    /** Meta no longer takes [dropped]: the next [get] exchanges the login for a new token. */
    fun forget(dropped: Token) = monitor.locked {
        if (token == dropped) token = null
    }

    fun begin(): AuthorizeRequest {
        val state = tokenUrlsafe(16)
        val query = pyUrlencode(
            linkedMapOf(
                "app_id" to APP_ID,
                "scope" to "openid",
                "response_type" to "code",
                "redirect_uri" to META_REDIRECT_URI,
                "state" to state,
            ),
        )
        return AuthorizeRequest("$AUTHORIZE_URL?$query")
    }

    /** The native login was handed a code: exchange it and cache the FRLA. */
    fun finishCode(code: String) {
        val frla = exchangeCode(code)
        monitor.locked {
            token = null
            cache.write(frla)
            loggedIn = true
        }
    }

    /** The native login was handed the FRLA itself. */
    fun finishToken(frla: String) = monitor.locked {
        token = null
        cache.write(frla)
        loggedIn = true
    }

    /** The cached FRLA, or null when not logged in or unreadable. */
    fun cachedToken(): String? = monitor.locked { cache.read() }

    /** Forget the cached login. */
    fun logOut() = monitor.locked {
        token = null
        cache.clear()
        loggedIn = false
    }
}
