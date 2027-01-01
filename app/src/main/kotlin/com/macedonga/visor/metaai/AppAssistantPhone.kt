package com.macedonga.visor.metaai

import android.Manifest
import android.app.AlarmManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.macedonga.visor.R
import com.macedonga.visor.core.media.localNetworkAllowed
import com.macedonga.visor.link.CodeScanner
import com.macedonga.visor.settings.Need
import com.macedonga.visor.settings.openAppPage
import com.macedonga.visor.settings.rememberOnResume
import com.macedonga.visor.ui.allows
import com.macedonga.visor.ui.copy
import com.macedonga.visor.ui.paste
import com.macedonga.visor.ui.shareSound
import java.io.File

/** The assistant's pages on Android: Custom Tabs, the clipboard, the share sheet, the permissions and the speech recogniser. */
class AppAssistantPhone(private val context: Context) : AssistantPhone {

    override fun browse(url: String) {
        val uri = Uri.parse(url)
        runCatching {
            CustomTabsIntent.Builder().setShowTitle(true).setColorScheme(CustomTabsIntent.COLOR_SCHEME_DARK).build().launchUrl(context, uri)
        }.onFailure {
            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
    }

    override fun copy(text: String, label: String) = copy(context, text, label)

    override fun paste(): String? = paste(context)

    override fun share(text: String, photo: String?) {
        val intent = Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_TEXT, text)
        val file = photo?.let(::File)?.takeIf { it.exists() }
        if (file != null) {
            intent.type = "image/jpeg"
            intent.putExtra(Intent.EXTRA_STREAM, FileProvider.getUriForFile(context, context.packageName + ".files", file))
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } else {
            intent.type = "text/plain"
        }
        context.startActivity(Intent.createChooser(intent, null))
    }

    override fun shareSound(path: String, name: String): Boolean {
        val file = File(path).takeIf { it.exists() } ?: return false
        return runCatching { shareSound(context, file, "audio/x-wav", "$name.wav") }.isSuccess
    }

    @Composable
    override fun language(): String = LocalConfiguration.current.locales[0].toLanguageTag()

    @Composable
    override fun composerMic(onRefused: () -> Unit): Access {
        val activity = LocalActivity.current
        val refusedNow by rememberUpdatedState(onRefused)
        var allowed by remember { mutableStateOf(context.allows(Manifest.permission.RECORD_AUDIO)) }
        var refused by remember { mutableStateOf(false) }
        val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
            allowed = it
            if (!it) {
                refused = activity?.shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO) == false
                refusedNow()
            }
        }
        // Refused for good: only Visor's app page can give it back.
        return Access(allowed) {
            if (refused && !context.allows(Manifest.permission.RECORD_AUDIO)) openAppPage(context)
            else ask.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    @Composable
    override fun settingsMic(): Access {
        val activity = LocalActivity.current
        var allowed by rememberOnResume { Need.MIC.granted(context) }
        val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            allowed = granted
            if (!granted && activity?.shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO) == false) openAppPage(context)
        }
        return Access(allowed) { ask.launch(Manifest.permission.RECORD_AUDIO) }
    }

    @Composable
    override fun askMicThen(then: () -> Unit): () -> Unit {
        val next by rememberUpdatedState(then)
        val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { next() }
        return { if (Need.MIC.granted(context)) next() else ask.launch(Manifest.permission.RECORD_AUDIO) }
    }

    // Android 17 blocks home-network addresses without the local network permission (#184).
    @Composable
    override fun localNetwork(onGranted: () -> Unit): Access {
        val activity = LocalActivity.current
        val granted by rememberUpdatedState(onGranted)
        var allowed by remember { mutableStateOf(localNetworkAllowed(context)) }
        val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
            allowed = it
            if (it) granted()
            else if (Build.VERSION.SDK_INT >= 37 && activity?.shouldShowRequestPermissionRationale(Manifest.permission.ACCESS_LOCAL_NETWORK) == false) openAppPage(context)
        }
        // A grant made in the system's own page counts on the way back.
        LifecycleResumeEffect(Unit) {
            val now = localNetworkAllowed(context)
            if (now && !allowed) granted()
            allowed = now
            onPauseOrDispose { }
        }
        return Access(allowed) { if (Build.VERSION.SDK_INT >= 37) ask.launch(Manifest.permission.ACCESS_LOCAL_NETWORK) }
    }

    @Composable
    override fun exactAlarms(): Access {
        // Exact alarms need no grant before Android 12, and the settings page does not exist there.
        val allowed by rememberOnResume {
            Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
                context.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()
        }
        return Access(allowed) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) runCatching {
                context.startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.fromParts("package", context.packageName, null)))
            }
        }
    }

    override suspend fun reachesLocalNetwork(url: String): Boolean = com.macedonga.visor.settings.reachesLocalNetwork(url)

    @Composable
    override fun CodeScan(onRead: (String) -> Boolean, onClose: () -> Unit) {
        val activity = LocalActivity.current
        val close by rememberUpdatedState(onClose)
        var allowed by remember { mutableStateOf(context.allows(Manifest.permission.CAMERA)) }
        val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
            allowed = it
            if (!it) {
                // Refused for good: only the system's page can turn it back on.
                if (activity?.shouldShowRequestPermissionRationale(Manifest.permission.CAMERA) == false) openAppPage(context)
                close()
            }
        }
        LaunchedEffect(Unit) { if (!allowed) ask.launch(Manifest.permission.CAMERA) }
        BackHandler(onBack = onClose)
        if (allowed) CodeScanner(onRead, onClose, hint = R.string.agent_scan_hint, other = R.string.agent_not_code)
    }

    @Composable
    override fun ChatGptSignIn(onSignedIn: () -> Unit, onClose: () -> Unit) = ChatGptWebSheet(onSignedIn, onClose)

    @Composable
    override fun rememberEars(listener: HeldEars.Listener): HeldEars = remember { PhoneEars(context, listener) }
}

/** The assistant's pages under [content] run on this phone. */
@Composable
fun WithAssistantPhone(content: @Composable () -> Unit) {
    val context = LocalContext.current
    CompositionLocalProvider(LocalAssistantPhone provides remember(context) { AppAssistantPhone(context) }, content = content)
}
