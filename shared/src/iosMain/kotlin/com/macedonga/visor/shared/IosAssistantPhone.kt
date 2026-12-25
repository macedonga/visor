package com.macedonga.visor.shared

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import com.macedonga.visor.core.assistant.mcp.McpHub
import com.macedonga.visor.core.assistant.mcp.OAuthRedirects
import com.macedonga.visor.core.assistant.mcp.SignIn
import com.macedonga.visor.core.assistant.queryParameter
import com.macedonga.visor.metaai.Access
import com.macedonga.visor.metaai.AssistantPhone
import com.macedonga.visor.metaai.HeldEars
import com.macedonga.visor.settings.rememberOnResume
import platform.AVFAudio.AVAudioSession
import platform.AVFAudio.AVAudioSessionRecordPermissionDenied
import platform.AVFAudio.AVAudioSessionRecordPermissionGranted
import platform.Foundation.NSBundle
import platform.Speech.SFSpeechRecognizer
import platform.Speech.SFSpeechRecognizerAuthorizationStatus
import platform.UIKit.UIActivityViewController
import platform.UIKit.UIApplication
import platform.UIKit.UIImage
import platform.UIKit.UIPasteboard
import platform.UIKit.popoverPresentationController
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue

/** The assistant's pages on an iPhone: the browser, the pasteboard, the share sheet and the microphone's permission. */
internal class IosAssistantPhone(private val hub: McpHub) : AssistantPhone {

    override fun browse(url: String) {
        // A server's sign-in page answers on the redirect it was given, Visor's own scheme unless one was typed in.
        val s = hub.signIn.value
        if (s is SignIn.InBrowser && s.url == url) {
            val scheme = queryParameter(url, "redirect_uri")?.substringBefore(':')?.lowercase()?.takeIf { it.isNotEmpty() && it != "http" && it != "https" }
            InAppBrowser.signIn(url, scheme ?: OAuthRedirects.APP.substringBefore(':')) { hub.complete(it) }
        } else {
            InAppBrowser.open(url)
        }
    }

    override fun copy(text: String, label: String) {
        UIPasteboard.generalPasteboard.string = text
    }

    override fun paste(): String? = pasteboardText()

    override fun share(text: String, photo: String?) {
        val top = topController() ?: return
        val items = listOfNotNull<Any>(text, photo?.let { UIImage.imageWithContentsOfFile(it) })
        val sheet = UIActivityViewController(activityItems = items, applicationActivities = null)
        // An iPad shows it as a popover, which needs a place to point at.
        sheet.popoverPresentationController?.sourceView = top.view
        top.presentViewController(sheet, animated = true, completion = null)
    }

    @Composable
    override fun language(): String = (NSBundle.mainBundle.preferredLocalizations.firstOrNull() as? String) ?: "en"

    @Composable
    override fun composerMic(onRefused: () -> Unit): Access = settingsMic()

    // The microphone and speech recognition, which iOS asks for apart and Android as one.
    @Composable
    override fun settingsMic(): Access {
        var allowed by rememberOnResume { micAllowed() && speechAllowed() }
        return Access(allowed) {
            // Asked once; after a no, only Settings can give it.
            if (AVAudioSession.sharedInstance().recordPermission == AVAudioSessionRecordPermissionDenied ||
                SFSpeechRecognizer.authorizationStatus() == SFSpeechRecognizerAuthorizationStatus.SFSpeechRecognizerAuthorizationStatusDenied
            ) openPhoneSettings()
            else askBoth { allowed = it }
        }
    }

    // iOS asks about Bluetooth by itself, and Visor has it for the glasses.
    @Composable
    override fun advertise() = Access(true) {}

    @Composable
    override fun KeepAwake() = DisposableEffect(Unit) {
        UIApplication.sharedApplication.idleTimerDisabled = true
        onDispose { UIApplication.sharedApplication.idleTimerDisabled = false }
    }

    @Composable
    override fun askMicThen(then: () -> Unit): () -> Unit {
        val next by rememberUpdatedState(then)
        return {
            if (micAllowed() && speechAllowed()) next() else askBoth { next() }
        }
    }

    private fun askBoth(then: (Boolean) -> Unit) {
        AVAudioSession.sharedInstance().requestRecordPermission { mic ->
            SFSpeechRecognizer.requestAuthorization { status ->
                dispatch_async(dispatch_get_main_queue()) { then(mic && status == SFSpeechRecognizerAuthorizationStatus.SFSpeechRecognizerAuthorizationStatusAuthorized) }
            }
        }
    }

    // iOS asks for the local network by itself, the first time an address there is reached.
    @Composable
    override fun localNetwork(onGranted: () -> Unit): Access = Access(true) {}

    override suspend fun reachesLocalNetwork(url: String): Boolean = false

    @Composable
    override fun rememberEars(listener: HeldEars.Listener): HeldEars? {
        val ears = remember(listener) { IosHeldEars(listener) }
        DisposableEffect(ears) { onDispose { ears.cancel() } }
        return ears
    }

    private fun micAllowed() = AVAudioSession.sharedInstance().recordPermission == AVAudioSessionRecordPermissionGranted

    private fun speechAllowed() = SFSpeechRecognizer.authorizationStatus() == SFSpeechRecognizerAuthorizationStatus.SFSpeechRecognizerAuthorizationStatusAuthorized
}
