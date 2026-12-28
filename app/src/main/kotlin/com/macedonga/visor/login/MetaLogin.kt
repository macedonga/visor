package com.macedonga.visor.login

import android.content.Context
import android.os.Build
import com.macedonga.visor.BuildConfig
import com.macedonga.visor.core.identity.HttpPost
import com.macedonga.visor.core.identity.KeystoreSealer
import com.macedonga.visor.core.identity.UrlConnectionPost
import com.macedonga.visor.core.identity.bloks.BloksClient
import com.macedonga.visor.core.identity.bloks.BloksHost
import com.macedonga.visor.core.identity.bloks.BloksSession
import com.macedonga.visor.core.identity.pyUrlencode
import com.macedonga.visor.core.identity.token.AuthorizeRequest
import com.macedonga.visor.core.identity.token.SessionEnded
import com.macedonga.visor.core.identity.token.Token
import com.macedonga.visor.core.identity.token.TokenError
import com.macedonga.visor.core.identity.token.withToken
import com.macedonga.visor.core.identity.token.WebLoginSource
import com.macedonga.visor.log.EventLog
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.Locale
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject

/** The Meta login, sealed on disk. */
@Singleton
class MetaLogin @Inject constructor(
    @ApplicationContext private val context: Context,
    private val log: EventLog,
) {
    val source = WebLoginSource(
        cacheFile = File(context.filesDir, "meta_login.sealed"),
        sealer = KeystoreSealer(alias = "visor.meta.login"),
    )

    sealed interface Status {
        data object LoggedOut : Status
        data object Working : Status
        data object LoggedIn : Status
        data object Failed : Status
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _status = MutableStateFlow<Status>(Status.LoggedOut)
    val status: StateFlow<Status> = _status.asStateFlow()

    /** The request the login page is showing, or null when no login is under way. */
    var pending: AuthorizeRequest? = null
        private set

    init {
        refresh()
    }

    /** Reads the sealed login off the main thread; a login under way is left as it is. */
    fun refresh() {
        scope.launch {
            val current = _status.value
            if (current !is Status.Working) _status.compareAndSet(current, if (source.hasCachedLogin) Status.LoggedIn else Status.LoggedOut)
        }
    }

    fun begin(): AuthorizeRequest = source.begin().also {
        pending = it
        log.add("Login: opening Meta's login page")
    }

    /** One query on Meta's ar GraphQL as the user, its answer as text. A token Meta has dropped is replaced, once. */
    fun graphql(name: String, doc: String, variables: String): String {
        val body = pyUrlencode(
            linkedMapOf(
                "fb_api_req_friendly_name" to name, "client_doc_id" to doc, "variables" to variables,
                "method" to "post", "locale" to "en_US", "pretty" to "false", "format" to "json",
            ),
        ).toByteArray()
        return source.withToken { token ->
            post(token, body).also { answer ->
                // OAuthException 190: the session behind the token has ended.
                if (runCatching { JSONObject(answer).optJSONObject("error")?.optInt("code") }.getOrNull() == 190) throw SessionEnded()
            }
        }
    }

    private fun post(token: Token, body: ByteArray): String =
        String(UrlConnectionPost.post(GRAPH_URL, mapOf("Authorization" to "OAuth ${token.value}", "Content-Type" to "application/x-www-form-urlencoded"), body).body)

    /** A native login session (Meta's Bloks screens) for the request [begin] made. */
    fun nativeSession(darkMode: Boolean, host: BloksHost): BloksSession {
        // Debug builds keep every answer, so a screen that misbehaves on a phone can be read afterwards.
        val dump = File(context.filesDir, "bloks").takeIf { BuildConfig.DEBUG }?.apply {
            deleteRecursively()
            mkdirs()
        }
        var answers = 0
        val http = HttpPost { url, headers, body ->
            UrlConnectionPost.post(url, headers, body).also { reply ->
                dump?.let { File(it, "%02d-%s.json".format(++answers, headers["X-FB-Friendly-Name"].orEmpty().substringAfterLast('.'))).writeBytes(reply.body) }
            }
        }
        val client = BloksClient(
            token = com.macedonga.visor.core.identity.BuildConfig.META_FRL_TOKEN,
            locale = Locale.getDefault().toString(),
            androidRelease = Build.VERSION.RELEASE,
            apiLevel = Build.VERSION.SDK_INT,
            http = http,
        )
        val trace = traceFile(context).apply {
            parentFile?.mkdirs()
            writeText("")
        }
        val started = System.currentTimeMillis()
        return BloksSession(
            client,
            deviceId,
            darkMode,
            log = { line -> log.add("Login: $line") },
            trace = { line ->
                // A login is a few thousand lines; past a few megabytes something is looping and the rest says nothing new.
                if (trace.length() < TRACE_LIMIT) {
                    runCatching { trace.appendText("%7.3f  %s\n".format((System.currentTimeMillis() - started) / 1000.0, line)) }
                }
            },
            host = host,
        )
    }

    internal fun finishWeb(request: AuthorizeRequest, result: WebResult, httpStatus: Int? = null): Boolean {
        if (pending !== request) return false
        pending = null
        when (result) {
            WebResult.Cancelled -> refresh()
            is WebResult.Failure -> {
                log.add("Web login failed: $result" + (httpStatus?.let { " $it" } ?: ""))
                _status.value = Status.Failed
            }
            is WebResult.Authorized -> complete("Login: exchanging the web code") { source.finishCode(result.code) }
        }
        return true
    }

    /** How the native login ended: a code is exchanged for the FRLA, a token is the FRLA. */
    fun finishNative(outcome: BloksSession.Outcome) {
        pending = null
        when (outcome) {
            is BloksSession.Outcome.Cancelled -> {
                log.add("Login: closed before the end")
                refresh()
            }
            is BloksSession.Outcome.Failed -> {
                log.add("Login failed: ${outcome.reason}")
                _status.value = Status.Failed
            }
            is BloksSession.Outcome.Code -> complete("Login: Meta handed a code; exchanging it") { source.finishCode(outcome.code) }
            is BloksSession.Outcome.Token -> complete("Login: Meta handed the account token") { source.finishToken(outcome.accessToken) }
        }
    }

    private fun complete(note: String, work: () -> Unit) {
        _status.value = Status.Working
        scope.launch {
            _status.value = try {
                log.add(note)
                work()
                log.add("Login: logged in to Meta")
                Status.LoggedIn
            } catch (error: TokenError) {
                // Server messages can include sensitive values.
                val reason = when {
                    error.unreachable -> "Meta unreachable"
                    error.httpStatus != null -> "code exchange failed (HTTP ${error.httpStatus})"
                    else -> "code exchange failed"
                }
                log.add("Login failed: $reason")
                Status.Failed
            } catch (error: Exception) {
                log.add("Login failed: could not save the session (${error.javaClass.simpleName})")
                Status.Failed
            }
        }
    }

    companion object {
        private const val TRACE_LIMIT = 4L * 1024 * 1024
        private const val GRAPH_URL = "https://ar-genai.graph.meta.com/graphql"

        /** Every Bloks call of the last native login, shared with the event log. */
        fun traceFile(context: Context): File = File(context.filesDir, "bloks-trace.log")
    }

    @Volatile
    private var cachedDeviceId: String? = null

    /** One id per install, as the Meta app keeps its `device_id`: the login's server state is tied to it. */
    val deviceId: String
        get() = cachedDeviceId ?: synchronized(this) {
            cachedDeviceId ?: run {
                val prefs = context.getSharedPreferences("meta_login", Context.MODE_PRIVATE)
                (prefs.getString("device_id", null) ?: UUID.randomUUID().toString().also { prefs.edit().putString("device_id", it).apply() })
                    .also { cachedDeviceId = it }
            }
        }

    /** The cached FRLA and its device id for an encrypted backup, or null when logged out. */
    fun exportLogin(): Pair<String, String>? {
        val frla = source.cachedToken() ?: return null
        return frla to deviceId
    }

    /** Restores a cached Meta login from an encrypted backup, resealing it under this phone's keystore. */
    fun restoreLogin(frla: String, deviceId: String?) {
        if (!deviceId.isNullOrBlank()) {
            synchronized(this) {
                context.getSharedPreferences("meta_login", Context.MODE_PRIVATE).edit().putString("device_id", deviceId).apply()
                cachedDeviceId = deviceId
            }
        }
        source.finishToken(frla)
        _status.value = Status.LoggedIn
        log.add("Login: restored Meta login from backup")
    }

    /** Forget the cached login. */
    fun logOut() {
        source.logOut()
        _status.value = Status.LoggedOut
        log.add("Login: logged out of Meta")
    }
}
