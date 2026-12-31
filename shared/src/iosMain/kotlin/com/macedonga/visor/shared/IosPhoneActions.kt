@file:OptIn(ExperimentalForeignApi::class)

package com.macedonga.visor.shared

import com.macedonga.visor.core.assistant.MediaControl
import com.macedonga.visor.core.assistant.NowPlaying
import com.macedonga.visor.core.assistant.Phone
import com.macedonga.visor.core.assistant.PhoneDone
import com.macedonga.visor.core.assistant.appsLike
import com.macedonga.visor.core.assistant.sameName
import com.macedonga.visor.res.Res
import com.macedonga.visor.res.phone_directions
import com.macedonga.visor.res.phone_open
import com.macedonga.visor.res.phone_play
import com.macedonga.visor.ui.getString
import com.macedonga.visor.settings.RouteMaps
import kotlin.coroutines.resume
import kotlin.io.encoding.Base64
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import platform.AVFAudio.AVAudioSession
import platform.AVFAudio.otherAudioPlaying
import platform.Foundation.NSCharacterSet
import platform.Foundation.NSDate
import platform.Foundation.NSHTTPURLResponse
import platform.Foundation.NSMutableURLRequest
import platform.Foundation.NSString
import platform.Foundation.NSURL
import platform.Foundation.NSURLSession
import platform.Foundation.NSUserDefaults
import platform.Foundation.URLQueryAllowedCharacterSet
import platform.Foundation.create
import platform.Foundation.dataTaskWithRequest
import platform.Foundation.setHTTPBody
import platform.Foundation.setHTTPMethod
import platform.Foundation.setValue
import platform.Foundation.stringByAddingPercentEncodingWithAllowedCharacters
import platform.Foundation.timeIntervalSince1970
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationState
import platform.UserNotifications.UNAuthorizationStatusAuthorized
import platform.UserNotifications.UNAuthorizationStatusEphemeral
import platform.UserNotifications.UNAuthorizationStatusProvisional
import platform.UserNotifications.UNMutableNotificationContent
import platform.UserNotifications.UNNotification
import platform.UserNotifications.UNNotificationDefaultActionIdentifier
import platform.UserNotifications.UNNotificationPresentationOptionBanner
import platform.UserNotifications.UNNotificationPresentationOptionList
import platform.UserNotifications.UNNotificationPresentationOptionSound
import platform.UserNotifications.UNNotificationPresentationOptions
import platform.UserNotifications.UNNotificationRequest
import platform.UserNotifications.UNNotificationResponse
import platform.UserNotifications.UNNotificationSound
import platform.UserNotifications.UNTimeIntervalNotificationTrigger
import platform.UserNotifications.UNUserNotificationCenter
import platform.UserNotifications.UNUserNotificationCenterDelegateProtocol
import platform.darwin.NSObject

/**
 * What the iPhone does for the wearer's phone tools, as Android's PhoneActions: the route in Maps, and music opened in
 * its app. With Visor on screen the app opens at once; with Visor in the background it waits in a notice. iOS lets no
 * app touch another's player, so the glasses [press] its keys, as their touchpad does.
 */
internal class IosPhoneActions(private val press: suspend (MediaControl) -> Boolean, private val log: (String) -> Unit) : Phone {
    private val prefs = NSUserDefaults.standardUserDefaults

    init {
        notices.install()
    }

    override fun offers(tool: String): Boolean = tool in setOf("directions", "play_media", "open_app", "media_control")

    override val mapApps: List<String> = MapApp.entries.map { it.label }

    override suspend fun directions(destination: String, mode: String, app: String): PhoneDone {
        val named = if (app.isEmpty()) null else MapApp.entries.firstOrNull { it.label.equals(app, ignoreCase = true) }
            ?: return PhoneDone("", "Visor opens routes only in ${mapApps.joinToString(" or ")}")
        val there = MapApp.entries.filter { it.installed() }
        if (named != null && named !in there) {
            return PhoneDone(named.label, "${named.label} is not on the phone" + there.firstOrNull()?.let { "; offer ${it.label}" }.orEmpty())
        }
        // The person may have deleted the one they chose. Without any, the link opens Apple's map in the browser.
        val map = named ?: MapChoice.app.value.takeIf { it in there } ?: there.firstOrNull() ?: MapApp.APPLE
        log("Phone: directions to a place of ${destination.length} characters${if (mode.isNotEmpty()) " by $mode" else ""} in ${map.label}")
        val opened = openOrNotice(map.route(encoded(destination), mode), getString(Res.string.phone_directions, destination), map.label, DIRECTIONS_ID)
        val done = done(opened, map.label)
        if (named == null || done.failure != null || named == MapChoice.app.value) return done
        MapChoice.choose(named)
        return done.copy(note = "Routes open there from now on.")
    }

    override suspend fun play(query: String, app: String): PhoneDone {
        val pick = if (app.isNotEmpty()) MusicApp.named(app) else (prefs.stringForKey(LAST)?.let { MusicApp.named(it) } ?: MusicApp.MUSIC)
        if (pick == null) return PhoneDone("", "there is no app called $app on the phone")
        // Nothing named to play: what was paused goes on, without the app having to open.
        if (query.isEmpty() && resume()) {
            return PhoneDone("", note = if (app.isEmpty()) "" else "It is the app that played last, which may not be ${pick.label}.")
        }
        log("Phone: playing a search of ${query.length} characters in ${pick.label}")
        // Spotify opens a track by its uri, found with the wearer's own Spotify keys when there are some.
        if (pick == MusicApp.SPOTIFY && query.isNotEmpty() && spotify.ready) spotify.trackFor(query, log)?.let { track ->
            val opened = openOrNotice(track.uri, getString(Res.string.phone_play, query), pick.label, PLAY_ID)
            if (opened == Opened.APP) {
                prefs.setObject(pick.label, LAST)
                log("Phone: playing ${track.name} in Spotify")
                return PhoneDone(pick.label, playing = track.name)
            }
            return done(opened, pick)
        }
        // YouTube Music plays a track by its watch link, found through YouTube's Data API v3 when a key is set.
        if (pick == MusicApp.YOUTUBE_MUSIC && query.isNotEmpty() && youtubeMusic.ready) youtubeMusic.trackFor(query, log)?.let { track ->
            val opened = openOrNotice(track.uri, getString(Res.string.phone_play, query), pick.label, PLAY_ID)
            if (opened == Opened.APP) {
                prefs.setObject(pick.label, LAST)
                log("Phone: playing ${track.name} in YouTube Music")
                return PhoneDone(pick.label, playing = track.name)
            }
            return done(opened, pick)
        }
        val opened = openOrNotice(pick.search(query), getString(Res.string.phone_play, query.ifEmpty { pick.label }), pick.label, PLAY_ID)
        if (opened == Opened.APP || opened == Opened.NOTICE) prefs.setObject(pick.label, LAST)
        return done(opened, pick)
    }

    // iOS opens another app only by a link the app answers to, and does not say which apps are on the phone.
    override suspend fun openApp(name: String): PhoneDone {
        val app = LinkedApp.entries.firstOrNull { app -> app.names.any { sameName(name, it) } } ?: run {
            val close = appsLike(name, LinkedApp.entries) { it.names.toList() }
            return if (close.isNotEmpty()) PhoneDone("", choices = close.map { it.label })
            else PhoneDone("", "an iPhone lets Visor open only ${LinkedApp.entries.joinToString(", ") { it.label }}. If one of these is " +
                "$name in another language, call open_app again with it as written here; otherwise the wearer opens it on the phone")
        }
        log("Phone: opening ${app.label}")
        val there = withContext(Dispatchers.Main) { NSURL.URLWithString(app.link)?.let { UIApplication.sharedApplication.canOpenURL(it) } == true }
        return done(if (there) openOrNotice(app.link, getString(Res.string.phone_open, app.label), app.label, OPEN_ID) else Opened.NO_APP, app.label)
    }

    private fun done(opened: Opened, app: MusicApp) = done(opened, app.label)

    private fun done(opened: Opened, app: String) = when (opened) {
        Opened.APP -> PhoneDone(app, opened = true)
        Opened.NOTICE -> PhoneDone(app, tapToOpen = true)
        Opened.NO_APP -> PhoneDone(app, "$app is not on the phone")
        Opened.NO_NOTICES -> PhoneDone(app, "Visor may not post notifications, and it cannot open $app from the background")
    }

    override suspend fun control(control: MediaControl): PhoneDone = when {
        control == MediaControl.RESUME -> PhoneDone("", if (resume()) null else "nothing on the phone started to play")
        press(control) -> PhoneDone("").also { log("Phone: the glasses pressed ${control.name.lowercase()}") }
        else -> PhoneDone("", "these glasses control the music only from their touchpad")
    }

    /** Whether an app's sound plays, now or soon after the glasses pressed play. iOS does not say which app's. */
    private suspend fun resume(): Boolean {
        val session = AVAudioSession.sharedInstance()
        if (session.otherAudioPlaying) return true
        if (!press(MediaControl.RESUME)) return false
        val plays = withTimeoutOrNull(RESUME_MS) {
            while (!session.otherAudioPlaying) delay(200)
            true
        } == true
        log("Phone: the glasses pressed play, and ${if (plays) "the music goes on" else "nothing started"}")
        return plays
    }

    override fun nowPlaying(): NowPlaying = NowPlaying(unknown = "the music app on the phone shows it")

    private val spotify = IosSpotify()
    private val youtubeMusic = IosYouTubeMusic()

    private companion object {
        const val LAST = "phone_actions.last_player"
        const val DIRECTIONS_ID = "directions"
        const val PLAY_ID = "play"
        const val OPEN_ID = "open"
        const val RESUME_MS = 4_000L
    }
}

/** The apps Visor opens on an iPhone, by the link each answers to. Info.plist names the links iOS lets Visor look for (project.yml). */
private enum class LinkedApp(val link: String, vararg val names: String) {
    MAPS("maps://", "Maps", "Apple Maps"),
    MUSIC("music://", "Music", "Apple Music"),
    PODCASTS("podcasts://", "Podcasts", "Apple Podcasts"),
    MESSAGES("sms:", "Messages", "iMessage"),
    SHORTCUTS("shortcuts://", "Shortcuts"),
    APP_STORE("itms-apps://", "App Store"),
    SPOTIFY("spotify:", "Spotify"),
    YOUTUBE("youtube://", "YouTube"),
    GOOGLE_MAPS("comgooglemaps://", "Google Maps"),
    WAZE("waze://", "Waze"),
    GMAIL("googlegmail://", "Gmail"),
    WHATSAPP("whatsapp://", "WhatsApp"),
    TELEGRAM("tg://", "Telegram"),
    INSTAGRAM("instagram://", "Instagram"),
    ;

    val label: String get() = names.first()
}

/** The map apps Visor opens a route in on an iPhone. */
internal enum class MapApp(val label: String, private val look: String, val route: (place: String, mode: String) -> String) {
    // By car, on foot, by public transport; for a bicycle, Maps' usual way.
    APPLE("Apple Maps", "maps://", { place, mode ->
        "https://maps.apple.com/?daddr=$place" + mapOf("driving" to "d", "walking" to "w", "transit" to "r")[mode]?.let { "&dirflg=$it" }.orEmpty()
    }),
    GOOGLE("Google Maps", "comgooglemaps://", { place, mode ->
        "comgooglemaps://?daddr=$place" + mode.takeIf { it.isNotEmpty() }?.let { "&directionsmode=$it" }.orEmpty()
    }),
    ;

    suspend fun installed(): Boolean =
        withContext(Dispatchers.Main) { NSURL.URLWithString(look)?.let { UIApplication.sharedApplication.canOpenURL(it) } == true }
}

/** The map app for routes: picked in the settings, or the last one the wearer named. */
internal object MapChoice {
    private const val KEY = "phone_actions.maps"
    private val prefs = NSUserDefaults.standardUserDefaults
    private val _app = MutableStateFlow(MapApp.entries.firstOrNull { it.name == prefs.stringForKey(KEY) } ?: MapApp.APPLE)
    val app: StateFlow<MapApp> = _app.asStateFlow()

    /** The choice as the settings show it. */
    val row = RouteMaps(
        installed = { MapApp.entries.filter { it.installed() }.map { it.label } },
        chosen = _app.map { it.label },
        choose = { name -> MapApp.entries.firstOrNull { it.label == name }?.let(::choose) },
    )

    fun choose(app: MapApp) {
        prefs.setObject(app.name, KEY)
        _app.value = app
    }
}

/** The music apps Visor opens on an iPhone, each on its search. */
private enum class MusicApp(val label: String, private val names: List<String>, val search: (String) -> String) {
    MUSIC("Music", listOf("music", "apple music", "itunes"), { q -> if (q.isEmpty()) "music://" else "music://music.apple.com/search?term=${encoded(q)}" }),
    SPOTIFY("Spotify", listOf("spotify"), { q -> if (q.isEmpty()) "spotify:" else "spotify:search:${encoded(q)}" }),
    YOUTUBE_MUSIC("YouTube Music", listOf("youtube music", "yt music"), { q -> "https://music.youtube.com/search?q=${encoded(q)}" }),
    ;

    companion object {
        fun named(name: String): MusicApp? {
            val n = name.trim().lowercase()
            return entries.firstOrNull { app -> app.names.any { it == n } || app.label.lowercase() == n }
                ?: entries.firstOrNull { app -> app.names.any { n.contains(it) } }
        }
    }
}

internal fun encoded(s: String): String =
    NSString.create(string = s).stringByAddingPercentEncodingWithAllowedCharacters(QUERY) ?: s

// What may stand in a query's value: the query's own characters but its separators.
private val QUERY: NSCharacterSet = NSCharacterSet.characterSetWithCharactersInString(
    "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~",
)

/** What became of a link: its app opened, a notice waits for a tap, no app took it, or no notice may be posted. */
internal enum class Opened { APP, NOTICE, NO_APP, NO_NOTICES }

/** Opens [link] when Visor is on screen; else posts it as a notice, [title] over [body], that opens it when tapped. */
internal suspend fun openOrNotice(link: String, title: String, body: String, id: String): Opened {
    val url = NSURL.URLWithString(link) ?: return Opened.NO_APP
    val active = withContext(Dispatchers.Main) { UIApplication.sharedApplication.applicationState == UIApplicationState.UIApplicationStateActive }
    if (active) {
        val ok = withContext(Dispatchers.Main) {
            suspendCancellableCoroutine { done ->
                UIApplication.sharedApplication.openURL(url, emptyMap<Any?, Any>()) { opened -> done.resume(opened) }
            }
        }
        return if (ok) Opened.APP else Opened.NO_APP
    }
    if (!notices.allowed()) return Opened.NO_NOTICES
    notices.post(id, title, body, link)
    return Opened.NOTICE
}

/** Visor's notices: a tap opens the link each carries, as Android's notifications open their app. */
internal val notices: Notices by lazy { Notices() }

internal class Notices : NSObject(), UNUserNotificationCenterDelegateProtocol {
    private val center get() = UNUserNotificationCenter.currentNotificationCenter()

    fun install() {
        if (center.delegate !== this) center.delegate = this
    }

    suspend fun allowed(): Boolean = suspendCancellableCoroutine { done ->
        center.getNotificationSettingsWithCompletionHandler { settings ->
            val status = settings?.authorizationStatus
            done.resume(status == UNAuthorizationStatusAuthorized || status == UNAuthorizationStatusProvisional || status == UNAuthorizationStatusEphemeral)
        }
    }

    /** A place in Visor a tapped notice asked to open, until the screens take it. */
    val opens = MutableStateFlow<String?>(null)

    /** A notice, in [afterMs] or now, in place of the last one by its [id]; a tap opens [link], or the [place] in Visor. */
    fun post(id: String, title: String, body: String, link: String?, sound: Boolean = false, place: String? = null, afterMs: Long = 0) {
        val content = UNMutableNotificationContent().apply {
            setTitle(title)
            setBody(body)
            val info = listOfNotNull<Pair<Any?, Any>>(link?.let { LINK to it }, place?.let { PLACE to it }).toMap()
            if (info.isNotEmpty()) setUserInfo(info)
            if (sound) setSound(UNNotificationSound.defaultSound)
        }
        val later = if (afterMs > 0) UNTimeIntervalNotificationTrigger.triggerWithTimeInterval(afterMs / 1000.0, false) else null
        center.addNotificationRequest(UNNotificationRequest.requestWithIdentifier(id, content, later), null)
    }

    /** Takes the notice [id] back, shown or still to come. */
    fun remove(id: String) {
        center.removePendingNotificationRequestsWithIdentifiers(listOf(id))
        center.removeDeliveredNotificationsWithIdentifiers(listOf(id))
    }

    /** Takes the answer to a reminder's notice, by its action's name, and ends the call once it is kept. */
    var onReminder: ((id: String, action: String, text: String, done: () -> Unit) -> Unit)? = null

    override fun userNotificationCenter(center: UNUserNotificationCenter, didReceiveNotificationResponse: UNNotificationResponse, withCompletionHandler: () -> Unit) {
        val content = didReceiveNotificationResponse.notification.request.content
        val info = content.userInfo
        val action = didReceiveNotificationResponse.actionIdentifier
        val reminder = info[REMINDER] as? String
        if (reminder != null && action != UNNotificationDefaultActionIdentifier) {
            onReminder?.invoke(reminder, action, content.body, withCompletionHandler) ?: withCompletionHandler()
            return
        }
        (info[LINK] as? String)?.let { NSURL.URLWithString(it) }?.let { UIApplication.sharedApplication.openURL(it, emptyMap<Any?, Any>(), null) }
        (info[PLACE] as? String)?.let { opens.value = it }
        withCompletionHandler()
    }

    override fun userNotificationCenter(
        center: UNUserNotificationCenter,
        willPresentNotification: UNNotification,
        withCompletionHandler: (UNNotificationPresentationOptions) -> Unit,
    ) = withCompletionHandler(UNNotificationPresentationOptionBanner or UNNotificationPresentationOptionList or UNNotificationPresentationOptionSound)
}

private const val LINK = "link"
internal const val PLACE = "place"
internal const val REMINDER = "reminder"

/** A Spotify track: the uri that opens it, and its name. */
private class SpotifyTrack(val uri: String, val name: String)

/** Finds a track through Spotify's Web API with the wearer's own app's keys, as Android's SpotifySearch; no user login. */
private class IosSpotify {
    private val defaults = NSUserDefaults.standardUserDefaults
    private var token: String? = null
    private var tokenUntil = 0.0

    // The keys the Phone access page keeps.
    private val clientId get() = defaults.stringForKey("spotify.id").orEmpty().trim()
    private val clientSecret get() = defaults.stringForKey("spotify.secret").orEmpty().trim()
    val ready: Boolean get() = clientId.isNotEmpty() && clientSecret.isNotEmpty()

    suspend fun trackFor(query: String, note: (String) -> Unit): SpotifyTrack? = runCatching {
        val answer = request("GET", "https://api.spotify.com/v1/search?q=${encoded(query)}&type=track&limit=1", "Bearer ${bearer()}")
        val track = answer["tracks"]?.jsonObject?.get("items")?.jsonArray?.firstOrNull()?.jsonObject
        if (track == null) {
            note("Phone: Spotify has no track for the search")
            null
        } else {
            SpotifyTrack(track.getValue("uri").jsonPrimitive.content, track.getValue("name").jsonPrimitive.content)
        }
    }.onFailure { note("Phone: Spotify search failed: ${it.message}") }.getOrNull()

    private suspend fun bearer(): String {
        val now = NSDate().timeIntervalSince1970
        token?.let { if (now < tokenUntil) return it }
        val basic = Base64.encode("$clientId:$clientSecret".encodeToByteArray())
        val answer = request("POST", "https://accounts.spotify.com/api/token", "Basic $basic", "grant_type=client_credentials")
        val fresh = answer.getValue("access_token").jsonPrimitive.content
        val expires = answer["expires_in"]?.jsonPrimitive?.content?.toDoubleOrNull() ?: 3600.0
        tokenUntil = now + expires - 60
        token = fresh
        return fresh
    }

    private suspend fun request(method: String, url: String, auth: String, form: String? = null): JsonObject {
        val address = NSURL.URLWithString(url) ?: error("bad address")
        val request = NSMutableURLRequest(uRL = address).apply {
            setHTTPMethod(method)
            setTimeoutInterval(10.0)
            setValue(auth, forHTTPHeaderField = "Authorization")
            if (form != null) {
                setValue("application/x-www-form-urlencoded", forHTTPHeaderField = "Content-Type")
                setHTTPBody(form.encodeToByteArray().toData())
            }
        }
        val (code, body) = suspendCancellableCoroutine<Pair<Int, ByteArray>> { done ->
            val task = NSURLSession.sharedSession.dataTaskWithRequest(request) { data, response, error ->
                done.resume(if (error != null) -1 to ByteArray(0) else ((response as? NSHTTPURLResponse)?.statusCode?.toInt() ?: 0) to (data?.toByteArray() ?: ByteArray(0)))
            }
            done.invokeOnCancellation { task.cancel() }
            task.resume()
        }
        if (code == -1) error("no answer")
        val json = runCatching { Json.parseToJsonElement(body.decodeToString()).jsonObject }.getOrNull()
        if (code !in 200..299) error(json?.get("error")?.let { runCatching { it.jsonObject["message"]?.jsonPrimitive?.content }.getOrNull() ?: it.jsonPrimitive.content } ?: "HTTP $code")
        return json ?: error("not JSON")
    }
}

/** A YouTube Music track: the watch link that opens it, and its title. */
private class YouTubeTrack(val uri: String, val name: String)

/** Finds a track through YouTube's Data API v3 with the wearer's own API key, as Android's YouTubeMusicSearch; no user login. */
private class IosYouTubeMusic {
    private val defaults = NSUserDefaults.standardUserDefaults
    private val apiKey get() = defaults.stringForKey("youtube_music.api_key").orEmpty().trim()
    val ready: Boolean get() = apiKey.isNotEmpty()

    suspend fun trackFor(query: String, note: (String) -> Unit): YouTubeTrack? = runCatching {
        val key = apiKey
        if (key.isEmpty()) return@runCatching null
        val q = encoded(query)
        val track = search("$SEARCH?part=snippet&type=video&videoCategoryId=10&maxResults=1&q=$q", key, query)
            ?: search("$SEARCH?part=snippet&type=video&maxResults=1&q=$q", key, query)
        if (track == null) note("Phone: YouTube Music has no track for a search of ${query.length} characters")
        track
    }.onFailure { note("Phone: YouTube Music search failed: ${it.message}") }.getOrNull()

    private suspend fun search(url: String, key: String, fallbackName: String): YouTubeTrack? {
        val item = request(url, key)["items"]?.jsonArray?.firstOrNull()?.jsonObject ?: return null
        val videoId = item["id"]?.jsonObject?.get("videoId")?.jsonPrimitive?.content.orEmpty()
        if (videoId.isEmpty()) return null
        val title = unescapeHtml(item["snippet"]?.jsonObject?.get("title")?.jsonPrimitive?.content.orEmpty()).ifEmpty { fallbackName }
        return YouTubeTrack("https://music.youtube.com/watch?v=$videoId", title)
    }

    private suspend fun request(url: String, key: String): JsonObject {
        val address = NSURL.URLWithString(url) ?: error("bad address")
        val request = NSMutableURLRequest(uRL = address).apply {
            setHTTPMethod("GET")
            setTimeoutInterval(10.0)
            setValue(key, forHTTPHeaderField = "X-Goog-Api-Key")
            setValue("application/json", forHTTPHeaderField = "Accept")
        }
        val (code, body) = suspendCancellableCoroutine<Pair<Int, ByteArray>> { done ->
            val task = NSURLSession.sharedSession.dataTaskWithRequest(request) { data, response, error ->
                done.resume(if (error != null) -1 to ByteArray(0) else ((response as? NSHTTPURLResponse)?.statusCode?.toInt() ?: 0) to (data?.toByteArray() ?: ByteArray(0)))
            }
            done.invokeOnCancellation { task.cancel() }
            task.resume()
        }
        if (code == -1) error("no answer")
        val json = runCatching { Json.parseToJsonElement(body.decodeToString()).jsonObject }.getOrNull()
        if (code !in 200..299) error(json?.get("error")?.let { runCatching { it.jsonObject["message"]?.jsonPrimitive?.content }.getOrNull() ?: it.jsonPrimitive.content } ?: "HTTP $code")
        return json ?: error("not JSON")
    }

    private companion object {
        const val SEARCH = "https://youtube.googleapis.com/youtube/v3/search"
        val ENTITY = Regex("&(#x[0-9a-fA-F]+|#[0-9]+|amp|lt|gt|quot|apos);")

        fun unescapeHtml(text: String): String = ENTITY.replace(text) { m ->
            when (val code = m.groupValues[1]) {
                "amp" -> "&"
                "lt" -> "<"
                "gt" -> ">"
                "quot" -> "\""
                "apos" -> "'"
                else -> {
                    val cp = if (code.startsWith("#x", ignoreCase = true)) code.drop(2).toIntOrNull(16) else code.drop(1).toIntOrNull()
                    when {
                        cp == null || cp !in 0x20..0x10FFFF || cp in 0xD800..0xDFFF -> m.value
                        cp <= 0xFFFF -> cp.toChar().toString()
                        else -> {
                            val u = cp - 0x10000
                            charArrayOf((0xD800 + (u ushr 10)).toChar(), (0xDC00 + (u and 0x3FF)).toChar()).concatToString()
                        }
                    }
                }
            }
        }
    }
}
