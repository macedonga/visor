package com.macedonga.visor.shared

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.UIKitView
import com.macedonga.visor.core.assistant.JSONObject
import com.macedonga.visor.core.assistant.agents.ChatGptPage
import com.macedonga.visor.core.assistant.agents.DotPage
import com.macedonga.visor.login.LoginFrame
import kotlin.coroutines.resume
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.readValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import platform.CoreGraphics.CGRectZero
import platform.Foundation.NSDate
import platform.Foundation.NSURL
import platform.Foundation.NSURLRequest
import platform.Foundation.NSUUID
import platform.Foundation.dateWithTimeIntervalSince1970
import platform.WebKit.WKContentWorld
import platform.WebKit.WKWebView
import platform.WebKit.WKWebViewConfiguration
import platform.WebKit.WKWebsiteDataStore

/** ChatGPT's page out of sight, for the messages to a dot. It shares its cookies with the sign-in's page, and goes when unused. */
internal class ChatGptWeb : DotPage {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    // Used on the main thread only.
    private var page: WKWebView? = null
    private var release: Job? = null

    override suspend fun run(script: String): String = withContext(Dispatchers.Main) {
        release?.cancel()
        try {
            withTimeout(RUN_MS) {
                val view = page ?: chatGptView().also { page = it }
                while (view.loading) delay(100)
                view.async(script)
            }
        } catch (e: IllegalStateException) {
            // A page whose process is gone is no use for the next message.
            page = null
            throw e
        } finally {
            release = scope.launch {
                delay(KEEP_MS)
                page = null
            }
        }
    }

    override fun forget() {
        scope.launch {
            page = null
            chatGptData().removeDataOfTypes(WKWebsiteDataStore.allWebsiteDataTypes(), NSDate.dateWithTimeIntervalSince1970(0.0)) {}
        }
    }

    private companion object {
        const val RUN_MS = 60_000L
        const val KEEP_MS = 3 * 60_000L
    }
}

// Apart from Meta's page, whose cookies are emptied with its login.
private fun chatGptData(): WKWebsiteDataStore = WKWebsiteDataStore.dataStoreForIdentifier(NSUUID(uUIDString = "6B1F3B3E-6C55-4E0E-9C0B-5D0C6F2B7A41"))

@OptIn(ExperimentalForeignApi::class)
private fun chatGptView(at: String = ChatGptPage.HOME) = WKWebView(frame = CGRectZero.readValue(), configuration = WKWebViewConfiguration().apply { websiteDataStore = chatGptData() }).apply {
    NSURL.URLWithString(at)?.let { loadRequest(NSURLRequest.requestWithURL(it)) }
}

/** Runs [body] as an async function on the page, in a world of its own that the page's scripts cannot see. */
private suspend fun WKWebView.async(body: String): String {
    val answer = suspendCancellableCoroutine { k ->
        callAsyncJavaScript("return JSON.stringify(await (async () => { $body })());", null, null, WKContentWorld.defaultClientWorld) { result, error ->
            k.resume(result as? String to error?.localizedDescription)
        }
    }
    return answer.first ?: error(answer.second ?: "the page went away")
}

/** ChatGPT's page in sight, until somebody is signed in on it. */
@OptIn(ExperimentalForeignApi::class)
@Composable
internal fun ChatGptWebSheet(onSignedIn: () -> Unit, onClose: () -> Unit) {
    val done by rememberUpdatedState(onSignedIn)
    val view = remember { chatGptView(ChatGptPage.LOGIN) }
    LaunchedEffect(view) {
        while (true) {
            delay(1_500)
            val yes = view.URL?.absoluteString?.startsWith(ChatGptPage.HOME) == true && runCatching { JSONObject(view.async(ChatGptPage.SIGNED_IN)).optBoolean("yes") }.getOrDefault(false)
            if (yes) break
        }
        done()
    }
    LoginFrame(onBack = { if (view.canGoBack) view.goBack() else onClose() }) {
        UIKitView(factory = { view }, modifier = Modifier.fillMaxSize())
    }
}
