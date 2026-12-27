package com.macedonga.visor.shared

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.macedonga.visor.core.assistant.AssistantConfigStore
import com.macedonga.visor.core.assistant.PhoneData
import com.macedonga.visor.res.*
import com.macedonga.visor.res.Res
import com.macedonga.visor.settings.AccessRow
import com.macedonga.visor.settings.PhoneAccessPage
import com.macedonga.visor.settings.SpotifyKeys
import com.macedonga.visor.settings.YouTubeMusicKeys
import com.macedonga.visor.ui.stringResource
import org.jetbrains.compose.resources.StringResource
import platform.AVFAudio.AVAudioSession
import platform.AVFAudio.AVAudioSessionRecordPermissionDenied
import platform.AVFAudio.AVAudioSessionRecordPermissionGranted
import platform.Contacts.CNAuthorizationStatusAuthorized
import platform.Contacts.CNAuthorizationStatusNotDetermined
import platform.Contacts.CNContactStore
import platform.Contacts.CNEntityType
import platform.CoreBluetooth.CBCentralManager
import platform.CoreBluetooth.CBManager
import platform.CoreBluetooth.CBManagerAuthorizationAllowedAlways
import platform.CoreBluetooth.CBManagerAuthorizationNotDetermined
import platform.CoreLocation.CLLocationManager
import platform.CoreLocation.kCLAuthorizationStatusAuthorizedAlways
import platform.CoreLocation.kCLAuthorizationStatusAuthorizedWhenInUse
import platform.CoreLocation.kCLAuthorizationStatusNotDetermined
import platform.EventKit.EKAuthorizationStatusFullAccess
import platform.EventKit.EKAuthorizationStatusNotDetermined
import platform.EventKit.EKEntityType
import platform.EventKit.EKEventStore
import platform.Foundation.NSUserDefaults
import platform.UserNotifications.UNAuthorizationOptionAlert
import platform.UserNotifications.UNAuthorizationOptionBadge
import platform.UserNotifications.UNAuthorizationOptionSound
import platform.UserNotifications.UNAuthorizationStatusAuthorized
import platform.UserNotifications.UNAuthorizationStatusNotDetermined
import platform.UserNotifications.UNUserNotificationCenter
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue

/** What Visor asks of an iPhone: the same rows as on Android, where iOS has them. */
private enum class IosNeed(val title: StringResource, val why: StringResource) {
    NEARBY(Res.string.access_nearby, Res.string.access_nearby_why),
    NOTIFY(Res.string.access_notify, Res.string.access_notify_why),
    MIC(Res.string.access_mic, Res.string.access_mic_why),
    CONTACTS(Res.string.access_contacts, Res.string.access_contacts_why),
    CALENDAR(Res.string.access_calendar, Res.string.access_calendar_why),
    LOCATION(Res.string.access_location, Res.string.access_location_why),
    LOCATION_ALWAYS(Res.string.access_location_always, Res.string.access_location_always_why_iphone),
}

/** Whether iOS has been asked yet: once it has, only Settings can change the answer. */
private class Reading(val granted: Boolean, val asked: Boolean)

private val places = CLLocationManager()

// Kept so iOS keeps the Bluetooth question on screen.
private var bluetoothAsk: CBCentralManager? = null

private fun read(need: IosNeed, notifications: Int): Reading = when (need) {
    IosNeed.NEARBY -> CBManager.authorization.let { Reading(it == CBManagerAuthorizationAllowedAlways, it != CBManagerAuthorizationNotDetermined) }
    IosNeed.NOTIFY -> Reading(notifications == UNAuthorizationStatusAuthorized.toInt(), notifications != UNAuthorizationStatusNotDetermined.toInt())
    IosNeed.MIC -> AVAudioSession.sharedInstance().recordPermission.let {
        Reading(it == AVAudioSessionRecordPermissionGranted, it == AVAudioSessionRecordPermissionGranted || it == AVAudioSessionRecordPermissionDenied)
    }
    IosNeed.CONTACTS -> CNContactStore.authorizationStatusForEntityType(CNEntityType.CNEntityTypeContacts).let {
        // 4 is iOS 18's limited access: some contacts, which is a yes.
        Reading(it == CNAuthorizationStatusAuthorized || it.toInt() == 4, it != CNAuthorizationStatusNotDetermined)
    }
    IosNeed.CALENDAR -> EKEventStore.authorizationStatusForEntityType(EKEntityType.EKEntityTypeEvent).let {
        Reading(it == EKAuthorizationStatusFullAccess, it != EKAuthorizationStatusNotDetermined)
    }
    IosNeed.LOCATION -> places.authorizationStatus.let {
        Reading(it == kCLAuthorizationStatusAuthorizedWhenInUse || it == kCLAuthorizationStatusAuthorizedAlways, it != kCLAuthorizationStatusNotDetermined)
    }
    // iOS offers Always once, after While Using.
    IosNeed.LOCATION_ALWAYS -> places.authorizationStatus.let {
        Reading(it == kCLAuthorizationStatusAuthorizedAlways, it != kCLAuthorizationStatusNotDetermined && it != kCLAuthorizationStatusAuthorizedWhenInUse)
    }
}

/** Asks iOS for [need]; [done] runs on the main thread once it answers. */
private fun ask(need: IosNeed, done: () -> Unit) {
    val back = { dispatch_async(dispatch_get_main_queue()) { done() } }
    when (need) {
        IosNeed.NEARBY -> bluetoothAsk = CBCentralManager(null, null)
        IosNeed.NOTIFY -> UNUserNotificationCenter.currentNotificationCenter()
            .requestAuthorizationWithOptions(UNAuthorizationOptionAlert or UNAuthorizationOptionSound or UNAuthorizationOptionBadge) { _, _ -> back() }
        IosNeed.MIC -> AVAudioSession.sharedInstance().requestRecordPermission { back() }
        IosNeed.CONTACTS -> CNContactStore().requestAccessForEntityType(CNEntityType.CNEntityTypeContacts) { _, _ -> back() }
        IosNeed.CALENDAR -> EKEventStore().requestFullAccessToEventsWithCompletion { _, _ -> back() }
        IosNeed.LOCATION -> places.requestWhenInUseAuthorization()
        IosNeed.LOCATION_ALWAYS -> places.requestAlwaysAuthorization()
    }
}

/** The Spotify keys in the app's defaults. */
private object DefaultsSpotify : SpotifyKeys {
    private val defaults = NSUserDefaults.standardUserDefaults
    override var clientId: String
        get() = defaults.stringForKey("spotify.id").orEmpty()
        set(value) = defaults.setObject(value, "spotify.id")
    override var clientSecret: String
        get() = defaults.stringForKey("spotify.secret").orEmpty()
        set(value) = defaults.setObject(value, "spotify.secret")
}

/** The YouTube Data API v3 key in the app's defaults. */
private object DefaultsYouTubeMusic : YouTubeMusicKeys {
    private val defaults = NSUserDefaults.standardUserDefaults
    override var apiKey: String
        get() = defaults.stringForKey("youtube_music.api_key").orEmpty()
        set(value) = defaults.setObject(value, "youtube_music.api_key")
}

/** The shared Phone access page over what iOS says of each permission: a question while it has none, Settings after. */
@Composable
internal fun PhoneAccessRoute(assistant: AssistantConfigStore?) {
    var tick by remember { mutableIntStateOf(0) }
    var notifications by remember { mutableStateOf(UNAuthorizationStatusNotDetermined.toInt()) }
    LifecycleResumeEffect(Unit) {
        UNUserNotificationCenter.currentNotificationCenter().getNotificationSettingsWithCompletionHandler { settings ->
            dispatch_async(dispatch_get_main_queue()) { settings?.let { notifications = it.authorizationStatus.toInt() } }
        }
        tick++
        onPauseOrDispose { }
    }
    val rows = IosNeed.entries.map { need ->
        val now = remember(tick, notifications) { read(need, notifications) }
        AccessRow(need.name, stringResource(need.title), stringResource(need.why), now.granted)
    }
    PhoneAccessPage(
        rows,
        onAllow = { row ->
            val need = IosNeed.valueOf(row.id)
            if (read(need, notifications).asked) openPhoneSettings() else ask(need) { tick++ }
        },
        spotify = DefaultsSpotify,
        assistant = assistant,
        uses = listOf(PhoneData.CONTACTS, PhoneData.CALENDAR, PhoneData.LOCATION),
        youtubeMusic = DefaultsYouTubeMusic,
    )
}
