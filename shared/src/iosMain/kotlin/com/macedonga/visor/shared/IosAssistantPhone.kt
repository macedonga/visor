package com.macedonga.visor.shared

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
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
import com.macedonga.visor.res.Res
import com.macedonga.visor.res.agent_not_code
import com.macedonga.visor.res.agent_scan_hint
import com.macedonga.visor.settings.rememberOnResume
import com.macedonga.visor.ui.BackHandler
import kotlinx.cinterop.ExperimentalForeignApi
import platform.AVFAudio.AVAudioSession
import platform.AVFAudio.AVAudioSessionRecordPermissionDenied
import platform.AVFAudio.AVAudioSessionRecordPermissionGranted
import platform.Foundation.NSBundle
import platform.Foundation.NSFileManager
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURL
import platform.Speech.SFSpeechRecognizer
import platform.Speech.SFSpeechRecognizerAuthorizationStatus
import platform.UIKit.UIActivityViewController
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

    // A link under the name wanted: the sheet shows the file's own.
    @OptIn(ExperimentalForeignApi::class)
    override fun shareSound(path: String, name: String): Boolean {
        val named = NSTemporaryDirectory() + name + ".wav"
        val files = NSFileManager.defaultManager
        files.removeItemAtPath(named, null)
        if (!files.linkItemAtPath(path, named, null) && !files.copyItemAtPath(path, named, null)) return false
        shareSheet(NSURL.fileURLWithPath(named))
        return true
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

    // iOS keeps a notification's time by itself.
    @Composable
    override fun exactAlarms(): Access = Access(true) {}

    override suspend fun reachesLocalNetwork(url: String): Boolean = false

    @Composable
    override fun CodeScan(onRead: (String) -> Boolean, onClose: () -> Unit) {
        var camera by remember { mutableStateOf<Boolean?>(null) }
        LaunchedEffect(Unit) { askCamera { camera = it } }
        BackHandler(true, onClose)
        camera?.let { CodeReader(it, onRead, onClose, hint = Res.string.agent_scan_hint, other = Res.string.agent_not_code) }
    }

    @Composable
    override fun ChatGptSignIn(onSignedIn: () -> Unit, onClose: () -> Unit) = ChatGptWebSheet(onSignedIn, onClose)

    @Composable
    override fun rememberEars(listener: HeldEars.Listener): HeldEars? {
        val ears = remember(listener) { IosHeldEars(listener) }
        DisposableEffect(ears) { onDispose { ears.cancel() } }
        return ears
    }

    private fun micAllowed() = AVAudioSession.sharedInstance().recordPermission == AVAudioSessionRecordPermissionGranted

    private fun speechAllowed() = SFSpeechRecognizer.authorizationStatus() == SFSpeechRecognizerAuthorizationStatus.SFSpeechRecognizerAuthorizationStatusAuthorized
}
