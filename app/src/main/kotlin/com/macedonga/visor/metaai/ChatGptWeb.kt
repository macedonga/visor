package com.macedonga.visor.metaai

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import com.macedonga.visor.core.assistant.agents.ChatGptPage
import com.macedonga.visor.core.assistant.agents.DotPage
import com.macedonga.visor.core.design.Visor
import com.macedonga.visor.login.LoginFrame
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.json.JSONTokener

/** ChatGPT's page out of sight, for the messages to a dot. It shares its cookies with the sign-in's page, and goes when unused. */
@Singleton
class ChatGptWeb @Inject constructor(@ApplicationContext private val context: Context) : DotPage {
    private val main = Handler(Looper.getMainLooper())

    // Used on the main thread only.
    private var page: WebView? = null
    private var loaded = CompletableDeferred<Unit>()
    private val release = Runnable {
        page?.destroy()
        page = null
    }

    override suspend fun run(script: String): String = withContext(Dispatchers.Main) {
        main.removeCallbacks(release)
        try {
            withTimeout(RUN_MS) {
                val view = page ?: webView(context) { loaded.complete(Unit) }.also {
                    loaded = CompletableDeferred()
                    page = it
                    it.loadUrl(ChatGptPage.HOME)
                }
                loaded.await()
                view.async(script)
            }
        } catch (e: IllegalStateException) {
            // A page that ended up elsewhere, or whose process is gone, is no use for the next message.
            release.run()
            throw e
        } finally {
            main.postDelayed(release, KEEP_MS)
        }
    }

    override fun forget() {
        main.post {
            release.run()
            CookieManager.getInstance().removeAllCookies(null)
            WebStorage.getInstance().deleteAllData()
        }
    }

    private companion object {
        const val RUN_MS = 60_000L
        const val KEEP_MS = 3 * 60_000L
    }
}

@SuppressLint("SetJavaScriptEnabled")
private fun webView(context: Context, onLoaded: () -> Unit) = WebView(context).apply {
    // Left to wrap its content, a web view tells the page that 100vh is 0, and ChatGPT's login page draws blank.
    layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    settings.javaScriptEnabled = true
    settings.domStorageEnabled = true
    settings.allowFileAccess = false
    settings.allowContentAccess = false
    webViewClient = object : WebViewClient() {
        override fun onPageFinished(view: WebView, url: String) = onLoaded()

        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = request.url.scheme != "https"
    }
}

private var runs = 0

/** Runs [body] as an async function on the page. The page gets no way to call back into Visor: its result is looked for. */
private suspend fun WebView.async(body: String): String {
    val at = "__visor${runs++}"
    evaluate(
        "window.$at = null; (async () => { $body })().then(r => { window.$at = JSON.stringify(r); }, () => { window.$at = '{\"error\":\"network\"}'; }); 0",
    )
    while (true) {
        val found = JSONTokener(evaluate("window.$at === undefined ? '' : window.$at")).nextValue()
        // Another page came in the place of the one that ran it.
        check(found != "") { "the page went away" }
        if (found is String) {
            evaluate("delete window.$at; 0")
            return found
        }
        delay(120)
    }
}

private suspend fun WebView.evaluate(script: String): String = suspendCancellableCoroutine { k -> evaluateJavascript(script) { k.resume(it ?: "null") } }

/** ChatGPT's page in sight, until somebody is signed in on it. */
@Composable
fun ChatGptWebSheet(onSignedIn: () -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    val done by rememberUpdatedState(onSignedIn)
    val canvas = Visor.colors.canvas.toArgb()
    val view = remember {
        webView(context) {}.apply {
            setBackgroundColor(canvas)
            loadUrl(ChatGptPage.LOGIN)
        }
    }
    LaunchedEffect(view) {
        while (true) {
            delay(1_500)
            val yes = view.url?.startsWith(ChatGptPage.HOME) == true && runCatching { JSONObject(view.async(ChatGptPage.SIGNED_IN)).optBoolean("yes") }.getOrDefault(false)
            if (yes) break
        }
        CookieManager.getInstance().flush()
        done()
    }
    LoginFrame(onBack = { if (view.canGoBack()) view.goBack() else onClose() }) {
        AndroidView({ view }, Modifier.fillMaxSize(), onRelease = { it.destroy() })
    }
}
