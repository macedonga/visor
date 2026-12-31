@file:OptIn(ExperimentalForeignApi::class)

package com.macedonga.visor.core.assistant

import com.macedonga.visor.core.identity.KeychainItem
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.readValue
import platform.CoreGraphics.CGRectZero
import platform.Foundation.NSURL
import platform.WebKit.WKAudiovisualMediaTypeNone
import platform.WebKit.WKNavigationDelegateProtocol
import platform.WebKit.WKScriptMessage
import platform.WebKit.WKScriptMessageHandlerProtocol
import platform.WebKit.WKUserContentController
import platform.WebKit.WKWebView
import platform.WebKit.WKWebViewConfiguration
import platform.WebKit.WKWebsiteDataStore
import platform.darwin.NSObject

object IosCodexPlatform : CodexPlatform {
    private val item = KeychainItem("com.macedonga.visor.codex.voice", "login")
    override fun read(): ByteArray? = item.read()
    override fun write(data: ByteArray?) = if (data == null) item.delete() else item.write(data)
    override fun peer(receive: (String) -> Unit): CodexPeer = IosCodexPeer(receive)
}

private class IosCodexPeer(receive: (String) -> Unit) : CodexPeer {
    private val listener = PeerListener(receive)
    private val page = WKWebView(frame = CGRectZero.readValue(), configuration = WKWebViewConfiguration().apply {
        websiteDataStore = WKWebsiteDataStore.nonPersistentDataStore()
        mediaTypesRequiringUserActionForPlayback = WKAudiovisualMediaTypeNone
        allowsInlineMediaPlayback = true
    })

    init {
        page.navigationDelegate = listener
        page.configuration.userContentController.addScriptMessageHandler(listener, name = "visor")
        page.loadHTMLString(codexPeerPage(), baseURL = NSURL.URLWithString("https://localhost/"))
    }

    override fun send(json: String) = page.evaluateJavaScript("receive($json)", completionHandler = null)

    override fun close() {
        page.configuration.userContentController.removeScriptMessageHandlerForName("visor")
        page.evaluateJavaScript("end()", completionHandler = null)
        page.navigationDelegate = null
    }
}

private class PeerListener(private val receive: (String) -> Unit) : NSObject(), WKScriptMessageHandlerProtocol, WKNavigationDelegateProtocol {
    override fun userContentController(userContentController: WKUserContentController, didReceiveScriptMessage: WKScriptMessage) {
        (didReceiveScriptMessage.body as? String)?.let(receive)
    }

    override fun webViewWebContentProcessDidTerminate(webView: WKWebView) = receive("failed")
}
