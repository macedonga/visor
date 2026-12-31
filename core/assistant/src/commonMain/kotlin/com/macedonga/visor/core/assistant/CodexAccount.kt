package com.macedonga.visor.core.assistant

import com.macedonga.visor.core.assistant.ChatGptPlan.SignIn
import com.macedonga.visor.core.assistant.ChatGptPlan.Why
import com.macedonga.visor.core.assistant.mcp.OAuth
import com.macedonga.visor.core.protocol.currentTimeMillis
import kotlin.io.encoding.Base64
import kotlin.uuid.Uuid
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** The phone keeps this sign-in locally, separate from the API key and the ordinary ChatGPT plan. */
interface CodexPlatform {
    fun read(): ByteArray?
    fun write(data: ByteArray?)
    fun peer(receive: (String) -> Unit): CodexPeer
}

val CODEX_VOICE = AiService("codex_voice", "ChatGPT (Codex)")
internal const val CODEX_MODEL = "gpt-live-1.2-codex"

internal fun codexSignInPrompt(language: String): String = when (language) {
    "it" -> "Apri Live AI in Visor e accedi a Codex."
    "ru" -> "Откройте Live AI в Visor и войдите в Codex."
    "de" -> "Öffne Live AI in Visor und melde dich bei Codex an."
    else -> "Open Live AI in Visor and sign in to Codex."
}

/** Experimental voice access. Only the session description, never credentials, goes to the WebRTC peer. */
class CodexAccount internal constructor(private val store: AssistantConfigStore, internal val platform: CodexPlatform) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val renewal = Mutex()
    private val _signIn = MutableStateFlow<SignIn>(SignIn.Idle)
    val signIn = _signIn.asStateFlow()
    private var flow: Job? = null
    private var opened = ""

    fun start() = synchronized(this) {
        cancel()
        flow = scope.launch {
            val result = try {
                authorize()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // A failed exchange or parser can quote credentials in its exception.
                SignIn.Failed(Why.OTHER, "Codex")
            }
            show(result)
        }
    }

    private suspend fun show(state: SignIn) {
        val context = currentCoroutineContext()
        synchronized(this) {
            context.ensureActive()
            _signIn.value = state
        }
    }

    fun pageOpened(url: String) = synchronized(this) { opened = url }

    fun leftBrowser() = synchronized(this) {
        if ((_signIn.value as? SignIn.Waiting)?.url == opened) _signIn.value = SignIn.Idle
    }

    fun cancel() = synchronized(this) {
        flow?.cancel()
        flow = null
        opened = ""
        _signIn.value = SignIn.Idle
    }

    fun signOut(): Unit = synchronized(this) {
        cancel()
        val login = store.config.value.codexLogin
        store.codexLogin("")
        scope.launch {
            // Forget locally even when offline. A new sign-in must never be deleted by an old logout.
            val token = renewal.withLock {
                if (store.config.value.codexLogin.isNotEmpty()) return@launch
                val old = runCatching { read(login) }.getOrNull()
                runCatching { platform.write(null) }
                old?.optString("refresh")
            }
            if (!token.isNullOrBlank() && !offline) runCatching {
                oauth("revoke", encode("token" to token, "token_type_hint" to "refresh_token", "client_id" to CLIENT))
            }
        }
    }

    private suspend fun authorize(): SignIn {
        checkOnline()
        val socket = runCatching { loopback(1455) }.getOrElse { loopback(1457) }
        try {
            val redirect = "http://127.0.0.1:${socket.port}/auth/callback"
            val state = OAuth.secret(32)
            val verifier = OAuth.secret()
            val query = encode(
                "response_type" to "code", "client_id" to CLIENT, "redirect_uri" to redirect,
                "scope" to "openid profile email offline_access", "originator" to "Visor",
                "code_challenge" to OAuth.challengeOf(verifier), "code_challenge_method" to "S256", "state" to state,
                "id_token_add_organizations" to "true", "codex_cli_simplified_flow" to "true",
            )
            show(SignIn.Waiting("$OAUTH/authorize?$query"))
            val back = withTimeoutOrNull(600_000) { socket.await("/auth/callback?") } ?: return SignIn.Idle
            val params = encodedQuery(back).orEmpty().split('&').associate {
                uriDecode(it.substringBefore('=')) to uriDecode(it.substringAfter('=', ""))
            }
            check(params["state"] == state)
            show(SignIn.Finishing)
            if ("error" in params) {
                val missing = params["error_description"].orEmpty().contains("missing_codex_entitlement")
                return SignIn.Failed(if (missing) Why.NOT_ELIGIBLE else Why.DECLINED)
            }
            val form = encode(
                "grant_type" to "authorization_code", "client_id" to CLIENT, "code" to params.getValue("code"),
                "code_verifier" to verifier, "redirect_uri" to redirect,
            )
            val reply = oauth("token", form)
            check(reply.code in 200..299)
            val id = Uuid.random().toString()
            val record = tokens(JSONObject(reply.text), id, null)
            renewal.withLock {
                val context = currentCoroutineContext()
                synchronized(this) {
                    context.ensureActive()
                    platform.write(record.toString().encodeToByteArray())
                    store.codexLogin(id)
                }
            }
            return SignIn.Idle
        } finally {
            socket.close()
        }
    }

    private suspend fun oauth(path: String, form: String) = http(
        "$OAUTH/$path", mapOf("Content-Type" to "application/x-www-form-urlencoded", "Accept" to "application/json"),
        form.encodeToByteArray(), 8_000, 15_000, followRedirects = false,
    )

    private fun read(id: String): JSONObject? = platform.read()?.let {
        JSONObject(it.decodeToString()).takeIf { saved -> saved.optString("id") == id }
    }

    private fun tokens(reply: JSONObject, id: String, previous: JSONObject?): JSONObject {
        val access = reply.getString("access_token")
        val refresh = reply.optString("refresh_token").ifBlank { previous?.getString("refresh").orEmpty() }
        check(access.isNotBlank() && refresh.isNotBlank())
        // The account hint is for routing, not authorization. Only read it from the token endpoint.
        val claims = runCatching {
            val payload = access.split('.').getOrNull(1) ?: return@runCatching null
            JSONObject(Base64.UrlSafe.withPadding(Base64.PaddingOption.PRESENT_OPTIONAL).decode(payload).decodeToString())
        }.getOrNull()
        val account = claims?.optJSONObject("https://api.openai.com/auth")?.optString("chatgpt_account_id")
            ?.takeIf { it.isNotBlank() } ?: previous?.optString("account")
        val expires = reply.optLong("expires_in").takeIf { it > 0 }?.let { currentTimeMillis() + it * 1000 }
            ?: claims?.optLong("exp")?.takeIf { it > 0 }?.times(1000) ?: (currentTimeMillis() + 3_600_000)
        return JSONObject().put("id", id).put("access", access).put("refresh", refresh).put("expires", expires).put("account", account)
    }

    private fun allowed(c: AssistantConfig, consent: Map<String, Boolean>, id: String) =
        id.isNotEmpty() && c.codexLogin == id && c.enabled && c.useCodex && consent[CODEX_VOICE.id] == true

    internal fun current(id: String) = allowed(store.config.value, store.consent.value, id)

    internal suspend fun awaitRevocation(id: String) {
        combine(store.config, store.consent) { c, consent -> allowed(c, consent, id) }.first { !it }
    }

    private fun expired(id: String): Nothing {
        synchronized(this) {
            if (store.config.value.codexLogin == id) {
                store.codexLogin("")
                _signIn.value = SignIn.Failed(Why.EXPIRED)
            }
        }
        error("Sign in to Codex again")
    }

    private suspend fun credentials(id: String, rejected: String? = null): JSONObject = renewal.withLock {
        check(current(id))
        val old = read(id) ?: expired(id)
        val valid = if (rejected == null) currentTimeMillis() < old.optLong("expires") - 120_000
            else rejected != old.optString("access")
        if (valid) return@withLock old
        // A refresh consumes the previous token. Preserve its replacement if a call ends meanwhile.
        withContext(NonCancellable) {
            val result = oauth("token", encode("grant_type" to "refresh_token", "client_id" to CLIENT, "refresh_token" to old.getString("refresh")))
            val reply = runCatching { JSONObject(result.text) }.getOrNull()
            val reason = reply?.optJSONObject("error")?.optString("code") ?: reply?.optString("error")
            if (result.code == 401 || reason == "invalid_grant" || reason?.startsWith("refresh_token_") == true) expired(id)
            check(result.code in 200..299 && reply != null) { "Codex refresh failed (HTTP ${result.code})" }
            tokens(reply, id, old).also { platform.write(it.toString().encodeToByteArray()) }
        }
    }

    internal suspend fun connect(id: String, instructions: String, offer: String): String = withContext(Dispatchers.IO) {
        val session = JSONObject().put("model", CODEX_MODEL).put("instructions", instructions)
            .put("delegation", JSONObject().put("type", "client"))
        val body = JSONObject().put("sdp", offer).put("session", session).toString().encodeToByteArray()
        val call = Uuid.random().toString()
        suspend fun send(login: JSONObject): HttpAnswer {
            currentCoroutineContext().ensureActive()
            check(current(id))
            val headers = buildMap {
                put("Authorization", "Bearer ${login.getString("access")}")
                login.optString("account").takeIf { it.isNotBlank() }?.let { put("ChatGPT-Account-Id", it) }
                put("Content-Type", "application/json")
                put("originator", "Visor")
                put("User-Agent", "Visor")
                put("OpenAI-Alpha", "quicksilver=v2")
                put("x-session-id", Uuid.random().toString())
                put("voice-session-id", Uuid.random().toString())
                put("session_id", call)
                put("thread_id", call)
            }
            return http(CALLS, headers, body, 8_000, 15_000, followRedirects = false)
        }
        val login = credentials(id)
        val first = send(login)
        val reply = if (first.code == 401) send(credentials(id, login.getString("access"))) else first
        check(current(id))
        if (reply.code == 401) expired(id)
        if (reply.code !in 200..299) throw ModelRefused(reply.code, "Codex voice", refusalOf(reply.code, ""))
        reply.text.also { check(it.startsWith("v=0")) { "Missing Codex session description" } }
    }

    private companion object {
        const val OAUTH = "https://auth.openai.com/oauth"
        // Experimental Codex public client, not the registration used by Visor's ChatGPT plan.
        const val CLIENT = "app_EMoamEEZ73f0CkXaXp7hrann"
        const val CALLS = "https://chatgpt.com/backend-api/codex/realtime/calls?intent=quicksilver&architecture=avas"
        fun encode(vararg fields: Pair<String, String>) = fields.joinToString("&") { (key, value) -> "$key=${uriEncode(value)}" }
    }
}
