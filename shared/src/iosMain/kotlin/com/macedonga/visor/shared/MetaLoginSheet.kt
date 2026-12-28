package com.macedonga.visor.shared

import platform.WebKit.WKWebsiteDataStore
import platform.Foundation.dateWithTimeIntervalSince1970
import platform.Foundation.NSDate
import kotlin.coroutines.resume
import kotlinx.coroutines.withContext
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.Dispatchers
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.UIKitView
import com.macedonga.visor.core.design.Visor
import com.macedonga.visor.login.LoginFrame
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.readValue
import platform.CoreGraphics.CGRectZero
import platform.Foundation.NSURL
import platform.Foundation.NSURLComponents
import platform.Foundation.NSURLQueryItem
import platform.Foundation.NSURLRequest
import platform.UIKit.UIColor
import platform.WebKit.WKNavigation
import platform.WebKit.WKNavigationAction
import platform.WebKit.WKNavigationActionPolicy
import platform.WebKit.WKNavigationDelegateProtocol
import platform.WebKit.WKWebView
import platform.WebKit.WKWebViewConfiguration
import platform.darwin.NSObject

/**
 * Meta's login page in the login's frame, the iPhone's answer to the steps Android draws. The page ends on Meta's own
 * https address, so it runs in a web view of Visor's and the code is read off that redirect. It ends with the code, or
 * with null when it is closed.
 */
@OptIn(ExperimentalForeignApi::class)
@Composable
fun MetaLoginSheet(page: String, redirect: String, onCode: (String?) -> Unit) {
    // The web view holds its delegate weakly.
    val watcher = remember { RedirectWatcher(redirect) { onCode(it) } }
    val canvas = Visor.colors.canvas
    LoginFrame(onBack = { onCode(null) }) {
        UIKitView(
            factory = {
                WKWebView(frame = CGRectZero.readValue(), configuration = WKWebViewConfiguration()).apply {
                    // The app's canvas until Meta's page has drawn: a clear view showed the white under Compose.
                    val color = UIColor.colorWithRed(canvas.red.toDouble(), canvas.green.toDouble(), canvas.blue.toDouble(), 1.0)
                    setOpaque(false)
                    backgroundColor = color
                    scrollView.backgroundColor = color
                    underPageBackgroundColor = color
                    navigationDelegate = watcher
                    NSURL.URLWithString(page)?.let { loadRequest(NSURLRequest.requestWithURL(it)) }
                }
            },
            modifier = Modifier.fillMaxSize(),
        )
    }
}

/** Empties the cookies and storage of Meta's page, the only page Visor shows: the next login asks for the account. */
internal suspend fun forgetMetaPage() = withContext(Dispatchers.Main) {
    suspendCancellableCoroutine { emptied ->
        WKWebsiteDataStore.defaultDataStore().removeDataOfTypes(WKWebsiteDataStore.allWebsiteDataTypes(), NSDate.dateWithTimeIntervalSince1970(0.0)) { emptied.resume(Unit) }
    }
}

private class RedirectWatcher(private val redirect: String, private val onCode: (String) -> Unit) : NSObject(), WKNavigationDelegateProtocol {
    private var finished = false

    override fun webView(webView: WKWebView, decidePolicyForNavigationAction: WKNavigationAction, decisionHandler: (WKNavigationActionPolicy) -> Unit) {
        val code = decidePolicyForNavigationAction.request.URL?.let(::codeIn)
        if (code == null) return decisionHandler(WKNavigationActionPolicy.WKNavigationActionPolicyAllow)
        finished = true
        decisionHandler(WKNavigationActionPolicy.WKNavigationActionPolicyCancel)
        onCode(code)
    }

    override fun webView(webView: WKWebView, didFinishNavigation: WKNavigation?) {
        // Its "Invalid Uri" error draws black text and no background of its own (#236).
        if (webView.URL?.host != "auth.meta.com") return
        webView.backgroundColor = UIColor.whiteColor
        webView.scrollView.backgroundColor = UIColor.whiteColor
        webView.underPageBackgroundColor = UIColor.whiteColor
    }

    private fun codeIn(url: NSURL): String? {
        if (finished || url.absoluteString?.startsWith(redirect) != true) return null
        val items = NSURLComponents(uRL = url, resolvingAgainstBaseURL = false).queryItems.orEmpty()
        return items.filterIsInstance<NSURLQueryItem>().firstOrNull { it.name == "code" }?.value?.takeIf { it.isNotEmpty() }
    }
}
