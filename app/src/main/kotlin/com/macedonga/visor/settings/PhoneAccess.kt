package com.macedonga.visor.settings

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.app.NotificationManagerCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.macedonga.visor.R
import com.macedonga.visor.core.assistant.AssistantConfigStore
import com.macedonga.visor.core.assistant.PhoneData
import com.macedonga.visor.core.connection.GlassesConnection
import com.macedonga.visor.core.connection.GlassesLink
import com.macedonga.visor.core.media.wifiDirectAllowed
import com.macedonga.visor.core.media.wifiDirectPermissions
import com.macedonga.visor.notify.MirrorListener
import com.macedonga.visor.phone.SpotifySearch
import com.macedonga.visor.phone.YouTubeMusicSearch
import com.macedonga.visor.phone.associateCompanion
import com.macedonga.visor.phone.companionAssociated
import com.macedonga.visor.ui.allows
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

/** Something Visor asks of the phone, why, and how to grant it. */
enum class Need(val title: Int, val why: Int) {
    NEARBY(R.string.access_nearby, R.string.access_nearby_why),
    LISTENER(R.string.access_listener, R.string.access_listener_why),
    NOTIFY(R.string.access_notify, R.string.access_notify_why),
    MIC(R.string.access_mic, R.string.access_mic_why),
    CONTACTS(R.string.access_contacts, R.string.access_contacts_why),
    SMS(R.string.access_sms, R.string.access_sms_why),
    CALLS(R.string.access_calls, R.string.access_calls_why),
    CALL_CONTROL(R.string.access_call_control, R.string.access_call_control_why),
    CALENDAR(R.string.access_calendar, R.string.access_calendar_why),
    LOCATION(R.string.access_location, R.string.access_location_why),

    /** Location while Visor is in the background: Android asks it on its own, once [LOCATION] is given. */
    LOCATION_ALWAYS(R.string.access_location_always, R.string.access_location_always_why),
    WIFI(R.string.access_wifi, R.string.access_wifi_why),

    /** The glasses as Visor's companion device, granted in Android's own dialog. */
    COMPANION(R.string.access_companion, R.string.access_companion_why),
    ;

    fun granted(context: Context): Boolean = when (this) {
        NEARBY -> context.allows(Manifest.permission.BLUETOOTH_CONNECT) && context.allows(Manifest.permission.BLUETOOTH_SCAN)
        LISTENER -> context.packageName in NotificationManagerCompat.getEnabledListenerPackages(context)
        NOTIFY -> Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || context.allows(Manifest.permission.POST_NOTIFICATIONS)
        MIC -> context.allows(Manifest.permission.RECORD_AUDIO)
        CONTACTS -> context.allows(Manifest.permission.READ_CONTACTS)
        SMS -> context.allows(Manifest.permission.READ_SMS) && context.allows(Manifest.permission.SEND_SMS)
        CALLS -> context.allows(Manifest.permission.READ_CALL_LOG)
        CALL_CONTROL -> context.allows(Manifest.permission.CALL_PHONE) && context.allows(Manifest.permission.ANSWER_PHONE_CALLS) &&
            context.allows(Manifest.permission.READ_PHONE_STATE)
        LOCATION -> context.allows(Manifest.permission.ACCESS_FINE_LOCATION)
        CALENDAR -> context.allows(Manifest.permission.READ_CALENDAR) && context.allows(Manifest.permission.WRITE_CALENDAR)
        LOCATION_ALWAYS -> context.allows(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        WIFI -> wifiDirectAllowed(context)
        COMPANION -> !context.packageManager.hasSystemFeature(PackageManager.FEATURE_COMPANION_DEVICE_SETUP) || companionAssociated(context)
    }

    /** Android withholds it from an app installed from a file until App info allows restricted settings (#88). */
    fun restricted(context: Context): Boolean = when (this) {
        SMS -> Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM
        LISTENER -> Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
        else -> false
    } && installedFromFile(context)

    /** The runtime permissions to ask for next, or empty when only a system page can grant it. */
    fun ask(context: Context): Array<String> = when (this) {
        // Android 11: connecting needs no runtime grant; a BLE scan asks for fine location.
        NEARBY -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
            arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
        else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        LISTENER -> emptyArray()
        NOTIFY -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) arrayOf(Manifest.permission.POST_NOTIFICATIONS) else emptyArray()
        MIC -> arrayOf(Manifest.permission.RECORD_AUDIO)
        CONTACTS -> arrayOf(Manifest.permission.READ_CONTACTS)
        SMS -> arrayOf(Manifest.permission.READ_SMS, Manifest.permission.SEND_SMS)
        CALLS -> arrayOf(Manifest.permission.READ_CALL_LOG)
        CALL_CONTROL -> arrayOf(Manifest.permission.CALL_PHONE, Manifest.permission.ANSWER_PHONE_CALLS, Manifest.permission.READ_PHONE_STATE)
        LOCATION -> arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        CALENDAR -> arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)
        // Android grants it only after the foreground one, so that one comes first when it is missing.
        LOCATION_ALWAYS -> if (context.allows(Manifest.permission.ACCESS_FINE_LOCATION)) arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        else LOCATION.ask(context)
        // On Android 17 Wi-Fi Direct also wants the local network.
        WIFI -> wifiDirectPermissions
        COMPANION -> emptyArray()
    }
}

fun missingNeeds(context: Context): List<Need> = Need.entries.filter { !it.granted(context) }

// A browser or a file manager installed it, not a store or adb.
private fun installedFromFile(context: Context): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
    runCatching { context.packageManager.getInstallSourceInfo(context.packageName).packageSource }.getOrNull()
        .let { it == PackageInstaller.PACKAGE_SOURCE_DOWNLOADED_FILE || it == PackageInstaller.PACKAGE_SOURCE_LOCAL_FILE }

@HiltViewModel
class PhoneAccessModel @Inject constructor(
    private val connection: GlassesConnection,
    private val search: SpotifySearch,
    val assistant: AssistantConfigStore,
    private val ytSearch: YouTubeMusicSearch,
) : ViewModel() {
    val spotify = object : SpotifyKeys {
        override var clientId by search::clientId
        override var clientSecret by search::clientSecret
    }

    val youtubeMusic = object : YouTubeMusicKeys {
        override var apiKey by ytSearch::apiKey
    }

    /** The glasses' Bluetooth address, once they are claimed. */
    fun address(): String? = (connection.state.value.target?.link as? GlassesLink.Bluetooth)?.address
}

/** The shared page over Android's permissions, its listener and companion pages, and the Spotify and YouTube Music keys. */
@Composable
fun PhoneAccessScreen(model: PhoneAccessModel = hiltViewModel()) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    var tick by remember { mutableIntStateOf(0) }
    var asked by remember { mutableStateOf<Need?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        // Refused for good: only Android's own page can grant it now.
        val need = asked
        if (need != null && !need.granted(context) && need.ask(context).isNotEmpty() && it.values.none { ok -> ok } &&
            it.keys.all { p -> activity?.shouldShowRequestPermissionRationale(p) == false }
        ) openAppPage(context)
        tick++
    }
    val companion = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { tick++ }
    LifecycleResumeEffect(Unit) {
        tick++
        onPauseOrDispose { }
    }
    val steps = stringResource(R.string.access_restricted)
    val rows = Need.entries.map { need ->
        val granted = remember(tick) { need.granted(context) }
        val restricted = remember(tick) { !granted && need.restricted(context) }
        AccessRow(need.name, stringResource(need.title), stringResource(need.why), granted, steps.takeIf { restricted })
    }
    PhoneAccessPage(
        rows,
        onAllow = { row ->
            val need = Need.valueOf(row.id)
            asked = need
            when (need) {
                Need.COMPANION -> associateCompanion(context, model.address(), { companion.launch(IntentSenderRequest.Builder(it).build()) }, { tick++ })
                Need.LISTENER -> openListenerPage(context)
                else -> launcher.launch(need.ask(context))
            }
        },
        spotify = model.spotify,
        assistant = model.assistant,
        uses = PhoneData.entries,
        youtubeMusic = model.youtubeMusic,
    )
}

internal fun openAppPage(context: Context, packageName: String = context.packageName) {
    context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

internal fun openListenerPage(context: Context) {
    val component = ComponentName(context, MirrorListener::class.java).flattenToString()
    val intent = Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS).putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, component)
    runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        .onFailure { context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}
