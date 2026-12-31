package com.macedonga.visor.core.assistant

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient

@SuppressLint("SetJavaScriptEnabled")
internal class AndroidCodexPeer(context: Context, receive: (String) -> Unit) : CodexPeer {
    private val page = WebView(context.applicationContext).apply {
        settings.javaScriptEnabled = true
        settings.mediaPlaybackRequiresUserGesture = false
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true
            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                receive("failed")
                return true
            }
        }
        addJavascriptInterface(object {
            @JavascriptInterface fun postMessage(message: String) = receive(message)
        }, "visor")
        loadDataWithBaseURL("https://localhost/", codexPeerPage(), "text/html", "UTF-8", null)
    }

    override fun send(json: String) = page.evaluateJavascript("receive($json)", null)

    override fun close() {
        page.removeJavascriptInterface("visor")
        page.destroy()
    }
}
