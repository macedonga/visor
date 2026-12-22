package com.macedonga.visor.core.assistant.mcp

import com.macedonga.visor.core.assistant.JSONArray
import com.macedonga.visor.core.assistant.JSONObject
import com.macedonga.visor.core.assistant.loopback
import com.macedonga.visor.core.assistant.strings
import com.macedonga.visor.core.assistant.urlEncode
import com.macedonga.visor.core.protocol.currentTimeMillis
import com.macedonga.visor.core.protocol.secureRandomBytes
import com.macedonga.visor.core.protocol.sha256
import com.macedonga.visor.core.transport.IOException
import kotlin.io.encoding.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext

/** Where a server sends people to sign in, read from its own metadata. */
internal data class AuthServer(
    val issuer: String,
    val authorizationEndpoint: String,
    val tokenEndpoint: String,
    val registrationEndpoint: String,
    val scope: String,
    val resource: String,
)

/** Where a sign-in sends the browser back. */
object OAuthRedirects {
    /** The app's own redirect, a private-use scheme (RFC 8252). */
    const val APP = "com.macedonga.visor:/oauth"

    /** For servers that only take loopback redirects; the port is fixed so a client registered by hand keeps working. */
    const val LOOPBACK_PORT = 47219
    const val LOOPBACK = "http://127.0.0.1:$LOOPBACK_PORT/callback"
}

/** The authorization server would not register this redirect. */
internal class RedirectRefused(message: String) : IOException(message, null)

/**
 * OAuth 2.1 the way MCP asks for it: protected resource metadata (RFC 9728), authorization server metadata (RFC 8414,
 * or OpenID discovery), dynamic client registration (RFC 7591), PKCE with S256, and the resource indicator (RFC 8707).
 */
internal class OAuth(private val http: Web) {

    /** How [server] signs people in, from its 401 [challenge] and the well-known documents; null when it does not. */
    suspend fun discover(server: HttpUrl, challenge: String?): AuthServer? {
        val asked = challengeParams(challenge)
        val resourceDoc = (listOfNotNull(asked["resource_metadata"]) + wellKnown(server, "oauth-protected-resource"))
            .firstNotNullOfOrNull { getJson(it)?.takeIf { j -> j.has("authorization_servers") } }
        val issuer = resourceDoc?.optJSONArray("authorization_servers")?.optString(0)?.takeIf { it.startsWith("http") }
            ?: origin(server)
        val meta = issuerDocuments(issuer).firstNotNullOfOrNull { url ->
            getJson(url)?.takeIf { it.str("authorization_endpoint").isNotEmpty() && it.str("token_endpoint").isNotEmpty() }
        } ?: return null
        val scopes = resourceDoc?.optJSONArray("scopes_supported")?.strings()?.joinToString(" ")
        return AuthServer(
            issuer = meta.str("issuer").ifEmpty { issuer },
            authorizationEndpoint = meta.str("authorization_endpoint"),
            tokenEndpoint = meta.str("token_endpoint"),
            registrationEndpoint = meta.str("registration_endpoint"),
            scope = asked["scope"] ?: scopes.orEmpty(),
            resource = resourceDoc?.str("resource")?.takeIf { it.isNotEmpty() } ?: canonical(server),
        )
    }

    /** Registers this app as a public client for [redirect]. */
    suspend fun register(a: AuthServer, redirect: String): OAuthGrant {
        fun body(strict: Boolean) = JSONObject()
            .put("client_name", "Visor")
            .put("client_uri", "https://github.com/macedonga/visor")
            .put("redirect_uris", JSONArray().put(redirect))
            .put("grant_types", JSONArray().put("authorization_code").put("refresh_token"))
            .put("response_types", JSONArray().put("code"))
            .apply {
                if (strict) put("token_endpoint_auth_method", "none").put("application_type", "native")
                if (a.scope.isNotBlank()) put("scope", a.scope)
            }
        var answer: JSONObject? = null
        for (strict in listOf(true, false)) {
            val to = a.registrationEndpoint.toHttpUrlOrNull() ?: throw McpException(McpException.Kind.PROTOCOL, "bad registration endpoint")
            val request = WebRequest("POST", to, listOf("Accept" to "application/json"), json = body(strict).toString())
            val (code, text) = http.fetch(request) { it.code to it.string() }
            val o = runCatching { JSONObject(text) }.getOrNull()
            if (code in 200..299 && o != null && o.str("client_id").isNotEmpty()) {
                answer = o
                break
            }
            val error = o?.str("error").orEmpty()
            if (error == "invalid_redirect_uri") throw RedirectRefused(o?.str("error_description").orEmpty().ifEmpty { "redirect refused" })
            if (!strict) throw McpException(McpException.Kind.UNAUTHORIZED, "the server would not register Visor: " + (o?.str("error_description")?.ifEmpty { null } ?: error.ifEmpty { "HTTP $code" }))
        }
        val o = answer!!
        val secret = o.str("client_secret")
        return OAuthGrant(
            issuer = a.issuer,
            authorizationEndpoint = a.authorizationEndpoint,
            tokenEndpoint = a.tokenEndpoint,
            registrationEndpoint = a.registrationEndpoint,
            clientId = o.str("client_id"),
            clientSecret = secret,
            tokenAuth = o.str("token_endpoint_auth_method").ifEmpty { if (secret.isEmpty()) "none" else "client_secret_basic" },
            redirectUri = redirect,
            scope = a.scope,
            resource = a.resource,
        )
    }

    /** Where the browser goes to sign in. */
    fun authorizeUrl(g: OAuthGrant, state: String, verifier: String): String {
        val url = g.authorizationEndpoint.toHttpUrlOrNull() ?: throw McpException(McpException.Kind.PROTOCOL, "bad authorization endpoint")
        return url.newBuilder()
            .addQueryParameter("response_type", "code")
            .addQueryParameter("client_id", g.clientId)
            .addQueryParameter("redirect_uri", g.redirectUri)
            .addQueryParameter("code_challenge", challengeOf(verifier))
            .addQueryParameter("code_challenge_method", "S256")
            .addQueryParameter("state", state)
            .apply {
                if (g.scope.isNotBlank()) addQueryParameter("scope", g.scope)
                if (g.resource.isNotBlank()) addQueryParameter("resource", g.resource)
            }
            .build().toString()
    }

    suspend fun exchange(g: OAuthGrant, code: String, verifier: String): OAuthGrant = token(
        g,
        "grant_type" to "authorization_code", "code" to code, "redirect_uri" to g.redirectUri, "code_verifier" to verifier,
    )

    suspend fun refresh(g: OAuthGrant): OAuthGrant = token(g, "grant_type" to "refresh_token", "refresh_token" to g.refreshToken)

    private suspend fun token(g: OAuthGrant, vararg fields: Pair<String, String>): OAuthGrant {
        val form = fields.toMutableList()
        if (g.resource.isNotBlank()) form += "resource" to g.resource
        val headers = mutableListOf("Accept" to "application/json")
        when (g.tokenAuth) {
            "client_secret_basic" -> headers += "Authorization" to "Basic " + Base64.encode("${enc(g.clientId)}:${enc(g.clientSecret)}".encodeToByteArray())
            "client_secret_post" -> form += listOf("client_id" to g.clientId, "client_secret" to g.clientSecret)
            else -> form += "client_id" to g.clientId
        }
        val to = g.tokenEndpoint.toHttpUrlOrNull() ?: throw McpException(McpException.Kind.PROTOCOL, "bad token endpoint")
        val (code, text) = http.fetch(WebRequest("POST", to, headers, form = form)) { it.code to it.string() }
        val o = runCatching { JSONObject(text) }.getOrNull()
        val access = o?.str("access_token").orEmpty()
        if (code !in 200..299 || o == null || access.isEmpty()) {
            val why = o?.str("error_description")?.ifEmpty { null } ?: o?.str("error")?.ifEmpty { null } ?: "HTTP $code"
            throw McpException(McpException.Kind.UNAUTHORIZED, "sign-in refused: $why")
        }
        val life = o.optLong("expires_in", 0)
        return g.copy(
            accessToken = access,
            // A server that does not rotate refresh tokens leaves the old one good.
            refreshToken = o.str("refresh_token").ifEmpty { g.refreshToken },
            expiresAt = if (life > 0) currentTimeMillis() + life * 1000 else 0,
            lifeMs = life * 1000,
        )
    }

    private suspend fun getJson(url: String): JSONObject? = runCatching {
        val at = url.toHttpUrlOrNull() ?: return null
        val request = WebRequest("GET", at, listOf("Accept" to "application/json", "MCP-Protocol-Version" to McpConnection.LATEST))
        http.fetch(request) { r -> if (r.isSuccessful) JSONObject(r.string()) else null }
    }.getOrNull()

    companion object {
        private const val UNRESERVED = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~"

        /** [length] characters drawn evenly from the unreserved ones, from the phone's secure random source. */
        fun secret(length: Int = 64): String = buildString {
            // 66 letters: bytes from 198 up would favour the first few.
            val limit = 256 - 256 % UNRESERVED.length
            while (this.length < length) {
                for (b in secureRandomBytes(length)) {
                    val v = b.toInt() and 0xFF
                    if (v < limit && this.length < length) append(UNRESERVED[v % UNRESERVED.length])
                }
            }
        }

        fun challengeOf(verifier: String): String =
            Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT).encode(sha256(verifier.encodeToByteArray()))

        private fun enc(s: String) = urlEncode(s)

        /** The parameters of a WWW-Authenticate header, quoted or not. */
        fun challengeParams(header: String?): Map<String, String> {
            header ?: return emptyMap()
            return Regex("""([A-Za-z_]+)=(?:"([^"]*)"|([^\s,]+))""").findAll(header).associate { m ->
                m.groupValues[1] to m.groupValues[2].ifEmpty { m.groupValues[3] }
            }
        }

        private fun origin(url: HttpUrl) = "${url.scheme}://${url.host}" + if (url.port != HttpUrl.defaultPort(url.scheme)) ":${url.port}" else ""

        /** The server's URL as the resource it is: no fragment, no trailing slash. */
        fun canonical(url: HttpUrl): String = url.newBuilder().fragment(null).build().toString().trimEnd('/')

        /** RFC 9728's places for [name]: under the endpoint's path first, then at the root. */
        private fun wellKnown(url: HttpUrl, name: String): List<String> {
            val path = url.encodedPath.trimEnd('/')
            return listOfNotNull(
                if (path.isNotEmpty()) "${origin(url)}/.well-known/$name$path" else null,
                "${origin(url)}/.well-known/$name",
            )
        }

        /** The places an issuer's metadata can be, in the order MCP gives. */
        private fun issuerDocuments(issuer: String): List<String> {
            val url = issuer.toHttpUrlOrNull() ?: return emptyList()
            val path = url.encodedPath.trimEnd('/')
            val o = origin(url)
            return if (path.isEmpty()) {
                listOf("$o/.well-known/oauth-authorization-server", "$o/.well-known/openid-configuration")
            } else {
                listOf(
                    "$o/.well-known/oauth-authorization-server$path",
                    "$o/.well-known/openid-configuration$path",
                    "${issuer.trimEnd('/')}/.well-known/openid-configuration",
                )
            }
        }
    }
}

/**
 * The loopback redirect: one request to 127.0.0.1, answered with a page that sends the person back to the app.
 * Returns the full redirect URL; cancelling closes the socket.
 */
internal suspend fun awaitLoopback(port: Int): String = withContext(Dispatchers.IO) { loopback(port) }.await("/callback")
