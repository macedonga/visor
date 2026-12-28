package com.macedonga.visor.login

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.Color
import android.net.http.SslError
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.webkit.*
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.core.view.WindowCompat
import com.macedonga.visor.R
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/** Use a light window so the Meta page stays readable in dark mode. No OAuth data travels in intents. */
@AndroidEntryPoint
class WebLoginActivity : ComponentActivity() {
    @Inject lateinit var login: MetaLogin
    private val main = Handler(Looper.getMainLooper())
    private lateinit var root: LinearLayout
    private lateinit var host: TextView
    private lateinit var status: TextView
    private lateinit var attempt: WebAttempt
    private var browser: WebView? = null
    private var cookies: CookieManager? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null || login.pending != null || login.status.value == MetaLogin.Status.Working) return finish()
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
            setOnApplyWindowInsetsListener { view, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                insets
            }
        }
        val pad = (12 * resources.displayMetrics.density).toInt()
        host = TextView(this).apply { setTextColor(Color.BLACK); textSize = 15f }
        status = TextView(this).apply {
            setTextColor(Color.DKGRAY)
            textSize = 13f
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        root.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, 0, pad, 0)
            addView(host)
            addView(status)
            addView(LinearLayout(context).apply {
                addView(Button(context).apply {
                    setText(R.string.web_retry)
                    isAllCaps = false
                    setOnClickListener {
                        if (isFinishing || login.status.value == MetaLogin.Status.Working) return@setOnClickListener
                        if (login.pending !== attempt.request && login.pending != null) return@setOnClickListener
                        releaseBrowser()
                        start(WebAttempt(login.begin()))
                    }
                }, LinearLayout.LayoutParams(0, -2, 1f))
                addView(Button(context).apply {
                    setText(android.R.string.cancel)
                    isAllCaps = false
                    setOnClickListener { cancelLogin() }
                }, LinearLayout.LayoutParams(0, -2, 1f))
            })
        })
        setContentView(root)
        val darkIcons = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
            WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
        window.insetsController?.setSystemBarsAppearance(darkIcons, darkIcons)
        onBackPressedDispatcher.addCallback(this) { cancelLogin() }
        start(WebAttempt(login.begin()))
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun start(current: WebAttempt) {
        attempt = current
        host.text = "Meta"
        status.setText(R.string.web_preparing)
        val web = try {
            WebView(this)
        } catch (_: RuntimeException) {
            return showError(WebResult.Failure.NO_WEBVIEW)
        }
        browser = web
        root.addView(web, LinearLayout.LayoutParams(-1, 0, 1f))
        web.setBackgroundColor(Color.WHITE)
        web.isSaveEnabled = false
        web.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowContentAccess = false
            allowFileAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            cacheMode = WebSettings.LOAD_NO_CACHE
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(message: ConsoleMessage) = true
        }
        web.webViewClient = LoginClient(current)
        web.clearCache(true)
        WebStorage.getInstance().deleteAllData()
        val cookies = CookieManager.getInstance().also { this.cookies = it }
        cookies.setAcceptThirdPartyCookies(web, false)
        val timeout = Runnable {
            val stage = current.expire() ?: return@Runnable
            showError(if (stage == WebAttempt.Stage.CLEARING) WebResult.Failure.CLEAR_TIMEOUT else WebResult.Failure.NO_COMMIT)
        }
        main.postDelayed(timeout, 5_000)
        cookies.removeAllCookies {
            if (current !== attempt || current.stage != WebAttempt.Stage.CLEARING) return@removeAllCookies
            val url = current.cleared(login.pending) ?: return@removeAllCookies finish()
            main.removeCallbacks(timeout)
            main.postDelayed(timeout, 25_000)
            status.setText(R.string.web_loading)
            web.loadUrl(url)
        }
    }

    private fun cancelLogin() {
        login.finishWeb(attempt.request, WebResult.Cancelled)
        releaseBrowser()
        finish()
    }

    private fun showError(failure: WebResult.Failure, httpStatus: Int? = null) {
        releaseBrowser(rendererGone = failure == WebResult.Failure.RENDERER_GONE)
        if (!login.finishWeb(attempt.request, failure, httpStatus)) return finish()
        host.text = "Meta"
        status.text = ""
        root.addView(TextView(this).apply {
            text = getString(R.string.web_failed, httpStatus?.let { "HTTP $it" } ?: failure.name)
            gravity = Gravity.CENTER
            setTextColor(Color.DKGRAY)
            textSize = 17f
        }, LinearLayout.LayoutParams(-1, 0, 1f))
    }

    private fun releaseBrowser(rendererGone: Boolean = false) {
        attempt.close()
        main.removeCallbacksAndMessages(null)
        val web = browser
        browser = null
        if (root.childCount > 1) root.removeViewAt(1)
        if (web != null) {
            if (!rendererGone) {
                web.stopLoading()
                web.clearCache(true)
            }
            web.destroy()
        }
    }

    override fun onDestroy() {
        if (::attempt.isInitialized) {
            releaseBrowser()
            login.finishWeb(attempt.request, WebResult.Cancelled)
            cookies?.let { jar ->
                WebStorage.getInstance().deleteAllData()
                jar.removeAllCookies { jar.flush() }
            }
        }
        super.onDestroy()
    }

    private inner class LoginClient(private val current: WebAttempt) : WebViewClient() {
        private val redirect = WebReturn(current.request)

        // Interception may be off the UI thread. Only the current browser can deliver a result.
        private fun deliver(result: WebResult) {
            main.post {
                if (!current.close()) return@post
                if (result is WebResult.Failure) {
                    showError(result)
                } else {
                    login.finishWeb(current.request, result)
                    releaseBrowser()
                    finish()
                }
            }
        }

        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            if (!request.isForMainFrame) return false
            val result = redirect.check(request.url.toString()) ?: return false
            // Keep the form intact when the user taps an external help or policy link.
            if (result == WebResult.Failure.BLOCKED && request.hasGesture() && !request.isRedirect) return true
            deliver(result)
            return true
        }

        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
            if (!request.isForMainFrame) return null
            val result = redirect.check(request.url.toString()) ?: return null
            deliver(result)
            return WebResourceResponse("text/plain", "UTF-8", null)
        }

        override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
            if (browser !== view) return
            val result = redirect.check(url)
            if (result != null) {
                view.stopLoading()
                deliver(result)
            } else {
                host.text = android.net.Uri.parse(url).host
            }
        }

        override fun onPageCommitVisible(view: WebView, url: String) {
            if (browser === view && current.committed()) status.setText(R.string.web_loaded)
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            if (request.isForMainFrame) deliver(WebResult.Failure.NETWORK)
        }

        override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, errorResponse: WebResourceResponse) {
            if (request.isForMainFrame) {
                val statusCode = errorResponse.statusCode
                main.post { if (current.close()) showError(WebResult.Failure.HTTP, statusCode) }
            }
        }

        override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
            handler.cancel()
            deliver(WebResult.Failure.TLS)
        }

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            if (browser === view) showError(WebResult.Failure.RENDERER_GONE)
            return true
        }
    }
}
