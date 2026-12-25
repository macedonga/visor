package com.macedonga.visor.core.assistant

import com.macedonga.visor.core.assistant.mcp.OAuth
import com.macedonga.visor.core.protocol.currentTimeMillis
import com.macedonga.visor.core.transport.IOException
import kotlin.concurrent.Volatile
import kotlin.io.encoding.Base64
import kotlin.uuid.Uuid
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Sign in with ChatGPT: the person's Plus or Pro plan pays for the answers instead of an API key. OpenAI's flow for
 * open-source apps: a public client registered on first sign-in, PKCE, a loopback redirect on 127.0.0.1, then the
 * Responses API with the access token, streamed and stored nowhere. Its tokens are kept in [prefs].
 */
class ChatGptPlan(private val prefs: Prefs, private val store: AssistantConfigStore) : ChatGptAccount {

    /** Where a sign-in stands. [Waiting.url] is the page to open in the browser. */
    sealed interface SignIn {
        data object Idle : SignIn
        data class Waiting(val url: String) : SignIn
        data object Finishing : SignIn
        data class Failed(val why: Why, val words: String = "") : SignIn
    }

    enum class Why { DECLINED, NOT_ELIGIBLE, EXPIRED, OTHER }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val tokens = Mutex()
    private var flow: Job? = null

    private val _notes = MutableSharedFlow<String>(extraBufferCapacity = 32)
    /** What the sign-in and the plan did, for the event log. */
    val notes: SharedFlow<String> = _notes.asSharedFlow()

    private fun note(text: String) {
        _notes.tryEmit(text)
    }

    private val _signIn = MutableStateFlow<SignIn>(SignIn.Idle)
    val signIn: StateFlow<SignIn> = _signIn.asStateFlow()

    private val _registered = MutableStateFlow(prefs.getString(CLIENT, null) != null)

    /** A sign-in would go out as the app id an earlier one registered. */
    val registered: StateFlow<Boolean> = _registered.asStateFlow()

    private val _limited = MutableStateFlow(false)
    private val _notShared = MutableStateFlow(false)

    /**
     * ChatGPT answered that it does not share the plan with Visor (subscription_sharing_user_not_eligible): in #103 the
     * app's usage setting in ChatGPT, switched off and on again, made it share. OpenAI asks apps to say so, not to sign
     * in again; the sign-in and its registration stay, since the usage setting belongs to the registration.
     */
    val notShared: StateFlow<Boolean> = _notShared.asStateFlow()
    /** The plan's limit, or this app's, was reached; it clears with the next answer that goes through. */
    val limited: StateFlow<Boolean> = _limited.asStateFlow()

    private val _noteShown = MutableStateFlow(prefs.getBoolean(NOTE, false))
    /** The person has seen once that answers now use their plan. */
    val noteShown: StateFlow<Boolean> = _noteShown.asStateFlow()

    fun noteSeen() {
        _noteShown.value = true
        prefs.edit().putBoolean(NOTE, true).apply()
    }

    /**
     * Starts a sign-in: the listener first, then [SignIn.Waiting] with the page to open. A code the token endpoint
     * refuses is dropped and the page asked once more, now with the app id the first pass registered, as OpenAI's
     * guide says to.
     */
    fun start() {
        flow?.cancel()
        flow = scope.launch {
            try {
                try {
                    authorize()
                } catch (refused: TokenRefused) {
                    note("the code was refused (${refused.message}); asking again with the registered app id")
                    authorize()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val words = e.message ?: e::class.simpleName.orEmpty()
                note("sign-in failed: $words")
                _signIn.value = SignIn.Failed(Why.OTHER, words)
            }
        }
    }

    /**
     * Signs in as a new app, with no account suggested. The registration belongs to the account and workspace it was
     * made in, and OpenAI's page refuses it for others without telling Visor (#220).
     */
    fun startAnew() {
        signOut()
        prefs.edit().remove(CLIENT).remove(EMAIL).apply()
        _registered.value = false
        note("forgot the app id, to sign in with another account")
        start()
    }

    /** One pass through the browser and the token endpoint. */
    private suspend fun authorize() {
        val socket = runCatching { loopback(PORT) }.getOrElse { loopback(0) }
        try {
            val redirect = "http://127.0.0.1:${socket.port}$CALLBACK"
            val known = prefs.getString(CLIENT, null)
            val state = OAuth.secret(32)
            val nonce = OAuth.secret(32)
            val verifier = OAuth.secret(64)
            val asked = buildList {
                add("client_id" to (known ?: DYNAMIC_CLIENT))
                if (known == null) add("agent_name_hint" to "Visor")
                add("ext_agent_host_id" to hostId())
                add("response_type" to "code")
                add("redirect_uri" to redirect)
                add("scope" to SCOPES)
                add("resource" to OPENAI_API)
                add("state" to state)
                add("nonce" to nonce)
                add("code_challenge" to OAuth.challengeOf(verifier))
                add("code_challenge_method" to "S256")
                prefs.getString(EMAIL, null)?.let { add("login_hint" to it) }
            }
            val page = AUTHORIZE + "?" + asked.joinToString("&") { (k, v) -> uriEncode(k) + "=" + uriEncode(v) }
            note("signing in " + (if (known == null) "as a new app" else "as app $known") + ", back on port ${socket.port}")
            _signIn.value = SignIn.Waiting(page)
            val back = withTimeoutOrNull(SIGN_IN_MS) { socket.await(CALLBACK) }
            if (back == null) {
                note("no answer from the browser in ${SIGN_IN_MS / 60_000} minutes")
                _signIn.value = SignIn.Idle
                return
            }
            _signIn.value = SignIn.Finishing
            val uri = back
            check(param(uri, "state") == state) { "the answer was not for this sign-in" }
            when (val error = param(uri, "error")) {
                null -> Unit
                "access_denied" -> {
                    note("consent declined")
                    _signIn.value = SignIn.Failed(Why.DECLINED)
                    return
                }
                else -> error(listOfNotNull(error, param(uri, "error_description")).joinToString(": "))
            }
            val issued = param(uri, "client_id")
            note("the browser came back" + (issued?.let { ", app id $it" } ?: ", no app id"))
            check(known == null || issued == null || issued == known) { "the answer came for another app ($issued)" }
            val client = known ?: issued ?: error("no app id came back")
            prefs.edit().putString(CLIENT, client).apply()
            _registered.value = true
            val code = param(uri, "code") ?: error("no code came back")
            val t = form(
                "grant_type" to "authorization_code", "client_id" to client, "code" to code, "code_verifier" to verifier,
                "redirect_uri" to redirect, "resource" to OPENAI_API,
            )
            val granted = t.optString("scope").ifEmpty { queryParameter(uri, "scope").orEmpty() }
            if (USE_SCOPE !in granted.split(' ', '+')) {
                note("signed in, but the plan was not granted (scope: $granted)")
                _signIn.value = SignIn.Failed(Why.NOT_ELIGIBLE)
                return
            }
            val claims = idClaims(t.optString("id_token"))
            // Straight from the token endpoint over TLS (OIDC Core 3.1.3.7): the claims are checked, not the signature.
            check(claims.optString("nonce") == nonce) { "the sign-in was not this one" }
            check(audience(claims).contains(client)) { "the sign-in was for another app" }
            check(claims.optString("iss").startsWith(ISSUER)) { "the sign-in came from ${claims.optString("iss")}" }
            keep(t)
            val email = claims.optString("email").ifEmpty { claims.optString("name") }.ifEmpty { "ChatGPT" }
            prefs.edit().putString(EMAIL, email).putString(ID_TOKEN, t.optString("id_token")).apply()
            note("signed in")
            _limited.value = false
            _notShared.value = false
            store.update { it.copy(chatGpt = email) }
            _signIn.value = SignIn.Idle
        } finally {
            runCatching { socket.close() }
        }
    }

    /**
     * Back in Visor while the page was still waiting: the person left it, so nothing waits on screen. The listener
     * stays, so a sign-in finished in the browser after all still counts.
     */
    fun leftBrowser() {
        val s = _signIn.value
        if (s is SignIn.Waiting && s.url == shown) _signIn.value = SignIn.Idle
    }

    // The page the screen opened; one not opened yet, such as the second pass's, is still to be shown.
    @Volatile private var shown = ""

    fun pageOpened(url: String) {
        shown = url
    }

    /** Stops a sign-in in progress, or clears how the last one went. */
    fun cancel() {
        flow?.cancel()
        flow = null
        _signIn.value = SignIn.Idle
    }

    /** Forgets the tokens; the app's registration stays, so signing in again is one consent. */
    fun signOut() {
        cancel()
        prefs.edit().remove(ACCESS).remove(REFRESH).remove(EXPIRES).remove(ID_TOKEN).apply()
        _limited.value = false
        _notShared.value = false
        store.update { it.copy(chatGpt = "") }
    }

    /** The ChatGPT plan registration and tokens for an encrypted backup, or null when never set up. */
    fun exportState(): JSONObject? {
        val client = prefs.getString(CLIENT, null).orEmpty()
        val access = prefs.getString(ACCESS, null).orEmpty()
        val refresh = prefs.getString(REFRESH, null).orEmpty()
        if (client.isEmpty() && access.isEmpty() && refresh.isEmpty()) return null
        return JSONObject()
            .put(HOST, prefs.getString(HOST, null).orEmpty())
            .put(CLIENT, client)
            .put(ACCESS, access)
            .put(REFRESH, refresh)
            .put(EXPIRES, prefs.getLong(EXPIRES, 0L))
            .put(ID_TOKEN, prefs.getString(ID_TOKEN, null).orEmpty())
            .put(EMAIL, prefs.getString(EMAIL, null).orEmpty())
            .put(NOTE, prefs.getBoolean(NOTE, false))
    }

    /** Restores ChatGPT plan registration and tokens from an encrypted backup. */
    fun importState(o: JSONObject) {
        cancel()
        val editor = prefs.edit()
        fun keepStr(key: String) {
            val v = o.optString(key)
            if (v.isNotEmpty()) editor.putString(key, v)
        }
        keepStr(HOST)
        keepStr(CLIENT)
        keepStr(ACCESS)
        keepStr(REFRESH)
        keepStr(ID_TOKEN)
        keepStr(EMAIL)
        if (o.has(EXPIRES)) editor.putLong(EXPIRES, o.optLong(EXPIRES, 0L))
        if (o.has(NOTE)) {
            val shown = o.optBoolean(NOTE, false)
            editor.putBoolean(NOTE, shown)
            _noteShown.value = shown
        }
        editor.apply()
        _registered.value = prefs.getString(CLIENT, null) != null
        _limited.value = false
        _notShared.value = false
        val email = o.optString(EMAIL)
        if (o.optString(ACCESS).isNotEmpty() && email.isNotEmpty()) {
            store.update { it.copy(chatGpt = email) }
        }
    }

    /** The models the plan offers to this account, in the plan's order. */
    override suspend fun models(): List<ModelInfo> = withContext(Dispatchers.IO) {
        val answer = http("$OPENAI_API/models", mapOf("Authorization" to "Bearer ${token()}"), null, 5_000, 15_000)
        val code = answer.code
        val text = answer.text
        if (code !in 200..299) {
            note("the model list answered $code: ${text.take(200)}")
            throw ModelsError(refused = code == 401 || code == 403, message = problem(code, text))
        }
        // {"models": [{slug, display_name, visibility}]}: the ones to show are "list", in the server's order.
        val models = JSONObject(text).optJSONArray("models")?.objects().orEmpty()
            .filter { it.optString("visibility") == "list" && it.optString("slug").isNotBlank() }
            .map { ModelInfo(it.getString("slug"), it.optString("display_name").ifBlank { it.getString("slug") }, 0) }
        if (models.isEmpty()) note("the model list named no models: ${text.take(300)}")
        models
    }

    /**
     * One Responses API call paid by the plan: streamed, as the plan requires, and read to its last event. The final
     * response object, or an error worded as the other providers' are.
     */
    override suspend fun respond(body: JSONObject): JSONObject {
        val request = JSONObject(body.toString()).put("stream", true).put("store", false)
        var refreshed = false
        while (true) {
            val (code, answer) = stream(request, token())
            if (code == 401) {
                if (refreshed) throw ModelRefused(401, "the ChatGPT sign-in was refused", null)
                refreshed = true
                tokens.withLock { refresh() }
                continue
            }
            return answer
        }
    }

    /** The access token, renewed when it is about to run out. */
    private suspend fun token(): String = tokens.withLock {
        val access = prefs.getString(ACCESS, null)
        if (store.config.value.chatGpt.isEmpty() || access == null) error("not signed in to ChatGPT")
        if (currentTimeMillis() < prefs.getLong(EXPIRES, 0) - RENEW_EARLY_MS) access else refresh()
    }

    /** A new access token and its replacement refresh token; a refused refresh means signing in again. */
    private suspend fun refresh(): String {
        val client = prefs.getString(CLIENT, null)
        val refresh = prefs.getString(REFRESH, null)
        if (client == null || refresh == null) expired()
        // OpenAI rotates the refresh token once it answers: a turn cancelled meanwhile must not drop the new one,
        // or the next renewal reuses the old token and is refused (#103).
        val t = withContext(NonCancellable) {
            try {
                form("grant_type" to "refresh_token", "client_id" to client, "refresh_token" to refresh, "resource" to OPENAI_API)
            } catch (e: TokenRefused) {
                note("the session could not be renewed (${e.message}); signed out")
                expired()
            }.also(::keep)
        }
        return t.getString("access_token")
    }

    private fun expired(): Nothing {
        prefs.edit().remove(ACCESS).remove(REFRESH).remove(EXPIRES).apply()
        store.update { it.copy(chatGpt = "") }
        _signIn.value = SignIn.Failed(Why.EXPIRED)
        error("the ChatGPT sign-in expired; sign in again in Meta AI settings")
    }

    private fun keep(t: JSONObject) {
        prefs.edit()
            .putString(ACCESS, t.getString("access_token"))
            .apply { t.optString("refresh_token").takeIf { it.isNotEmpty() }?.let { putString(REFRESH, it) } }
            .putLong(EXPIRES, currentTimeMillis() + t.optLong("expires_in", 3600) * 1000)
            .commit()
    }

    private fun hostId(): String = prefs.getString(HOST, null) ?: ("urn:uuid:" + Uuid.random()).also { prefs.edit().putString(HOST, it).commit() }

    /** A form post to the token endpoint. */
    private suspend fun form(vararg fields: Pair<String, String>): JSONObject = withContext(Dispatchers.IO) {
        val body = fields.joinToString("&") { (k, v) -> k + "=" + urlEncode(v) }.encodeToByteArray()
        val answer = http(TOKEN, mapOf("content-type" to "application/x-www-form-urlencoded", "accept" to "application/json"), body, 10_000, 20_000)
        val code = answer.code
        val text = answer.text
        val json = runCatching { JSONObject(text) }.getOrDefault(JSONObject())
        if (code !in 200..299) {
            val err = json.optString("error")
            val words = listOf(err, json.optString("error_description")).filter { it.isNotEmpty() }.joinToString(": ")
            if (err in REFUSED_GRANTS) throw TokenRefused(words)
            error(words.ifEmpty { "the sign-in answered $code" })
        }
        json
    }

    /** The streamed call: the HTTP status and the final response; a stream that fails throws its error. */
    private suspend fun stream(body: JSONObject, token: String): Pair<Int, JSONObject> = httpLines(
        "$OPENAI_API/responses",
        mapOf("content-type" to "application/json", "accept" to "text/event-stream", "Authorization" to "Bearer $token"),
        body.toString().encodeToByteArray(), 5_000, 45_000,
    ) { code, next ->
        if (code == 401) return@httpLines 401 to JSONObject()
        if (code !in 200..299) {
            val text = buildString { while (true) append(next() ?: break).append('\n') }
            failed(code, runCatching { JSONObject(text) }.getOrNull())
        }
        var done: JSONObject? = null
        val items = JSONArray()
        val deltas = StringBuilder()
        val seen = linkedMapOf<String, Int>()
        run lines@{
            while (true) {
                val line = next() ?: break
                if (!line.startsWith("data:")) continue
                val event = runCatching { JSONObject(line.removePrefix("data:").trim()) }.getOrNull() ?: continue
                val type = event.optString("type")
                seen[type] = (seen[type] ?: 0) + 1
                when (type) {
                    "response.output_item.done" -> event.optJSONObject("item")?.let(items::put)
                    "response.output_text.delta" -> deltas.append(event.optString("delta"))
                    "response.completed", "response.incomplete" -> {
                        done = event.getJSONObject("response")
                        return@lines
                    }
                    // Mid-stream there is no status: a failure counts as the server's, unless failed() knows better.
                    "response.failed" -> failed(502, event.optJSONObject("response"))
                    "error" -> failed(502, event)
                }
            }
        }
        val answer = done ?: throw IOException("the answer stopped before it was complete", null)
        // OpenAI's own client reads the answer from the stream, not from the last event: the items, else the text.
        if ((answer.optJSONArray("output")?.length() ?: 0) == 0) {
            when {
                items.length() > 0 -> answer.put("output", items)
                deltas.isNotEmpty() -> answer.put(
                    "output",
                    JSONArray().put(
                        JSONObject().put("type", "message").put("role", "assistant")
                            .put("content", JSONArray().put(JSONObject().put("type", "output_text").put("text", deltas.toString()))),
                    ),
                )
                else -> note("an answer came back with no output (${answer.optString("status")}; events ${seen.entries.joinToString { "${it.key} x${it.value}" }})")
            }
        }
        _limited.value = false
        _notShared.value = false
        code to answer
    }

    /** An error from the plan, worded as the other providers' are; a reached limit is kept for the settings to show. */
    private fun failed(status: Int, json: JSONObject?): Nothing {
        // A response carries its error; a stream's error event is one.
        val err = json?.optJSONObject("error") ?: json
        val code = err?.optString("code").orEmpty()
        if (code == LIMIT) {
            if (!_limited.value) note("usage limit reached")
            _limited.value = true
            throw ModelRefused(429, "ChatGPT usage limit reached", Refusal.LIMIT)
        }
        if (code == NOT_ELIGIBLE) {
            if (!_notShared.value) note("ChatGPT does not share the plan with Visor; its usage setting for Visor decides")
            _notShared.value = true
            throw ModelRefused(403, "ChatGPT does not share this account's plan with Visor", Refusal.PLAN)
        }
        val words = err?.optString("message").orEmpty().ifEmpty { json?.optString("detail").orEmpty() }.ifEmpty { code }
        // A capability the plan does not offer, such as a tool, is refused as a server refuses a field.
        val shown = if (code == UNSUPPORTED) 400 else status
        throw ModelRefused(shown, words.ifEmpty { "no reason given" }, refusalOf(shown, "$code $words"))
    }

    private fun problem(code: Int, text: String): String {
        val json = runCatching { JSONObject(text) }.getOrNull()
        return json?.optJSONObject("error")?.optString("message")?.takeIf { it.isNotEmpty() }
            ?: json?.optString("detail")?.takeIf { it.isNotEmpty() } ?: "HTTP $code"
    }

    private class TokenRefused(code: String) : IOException(code, null)

    private companion object {
        const val AUTHORIZE = "https://auth.openai.com/api/accounts/authorize"
        const val TOKEN = "https://auth.openai.com/api/accounts/oauth/token"
        const val ISSUER = "https://auth.openai.com"
        const val DYNAMIC_CLIENT = "dynamic_agent_client"
        const val USE_SCOPE = "chatgpt.tokens.use.direct"
        const val SCOPES = "openid profile email offline_access resource.invoke $USE_SCOPE"
        const val CALLBACK = "/auth/callback"
        const val PORT = 1455
        const val SIGN_IN_MS = 10 * 60_000L
        const val RENEW_EARLY_MS = 2 * 60_000L
        const val LIMIT = "subscription_sharing_usage_limit_exceeded"
        const val NOT_ELIGIBLE = "subscription_sharing_user_not_eligible"
        const val UNSUPPORTED = "subscription_sharing_unsupported_capability"
        val REFUSED_GRANTS = setOf("invalid_grant", "refresh_token_reused", "refresh_token_expired", "refresh_token_invalidated")

        const val HOST = "host_id"
        const val CLIENT = "client_id"
        const val ACCESS = "access"
        const val REFRESH = "refresh"
        const val EXPIRES = "expires_at"
        const val ID_TOKEN = "id_token"
        const val EMAIL = "email"
        const val NOTE = "plan_note_shown"

        /** A callback parameter as it came: only %-escapes decoded, so nothing in a code can turn into a space. */
        fun param(uri: String, name: String): String? = encodedQuery(uri)?.split('&')?.firstNotNullOfOrNull { pair ->
            if (uriDecode(pair.substringBefore('=')) == name) uriDecode(pair.substringAfter('=', "")) else null
        }

        fun idClaims(jwt: String): JSONObject {
            val payload = jwt.split('.').getOrNull(1) ?: error("no identity came back")
            return JSONObject(Base64.UrlSafe.withPadding(Base64.PaddingOption.PRESENT_OPTIONAL).decode(payload).decodeToString())
        }

        fun audience(claims: JSONObject): List<String> =
            claims.optJSONArray("aud")?.let { a -> (0 until a.length()).map { a.optString(it) } } ?: listOf(claims.optString("aud"))
    }
}
