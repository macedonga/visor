package com.macedonga.visor.connection

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.view.View
import android.widget.RemoteViews
import androidx.annotation.StringRes
import androidx.core.content.ContextCompat
import com.macedonga.visor.MainActivity
import com.macedonga.visor.R
import com.macedonga.visor.band.BandLink
import com.macedonga.visor.dat.ManifestSync
import com.macedonga.visor.core.assistant.Assistant
import com.macedonga.visor.core.assistant.AssistantConfigStore
import com.macedonga.visor.core.assistant.Hearing
import com.macedonga.visor.core.connection.GlassesConnection
import com.macedonga.visor.core.connection.GlassesLink
import com.macedonga.visor.core.connection.GlassesState
import com.macedonga.visor.core.connection.GlassesTarget
import com.macedonga.visor.core.identity.Diagnosis
import com.macedonga.visor.core.media.BroadcastPhase
import com.macedonga.visor.core.media.GlassesConfig
import com.macedonga.visor.outside.HoldIntent
import com.macedonga.visor.core.media.LivePhase
import com.macedonga.visor.core.media.LiveStream
import com.macedonga.visor.core.media.MediaImport
import com.macedonga.visor.core.session.LinkState
import com.macedonga.visor.core.settings.GlassesSettings
import com.macedonga.visor.core.transport.LeKeeper
import com.macedonga.visor.display.CaptionTranscripts
import com.macedonga.visor.display.TranslationSpeaker
import com.macedonga.visor.gallery.ImportChoice
import com.macedonga.visor.gallery.importOnItsOwn
import com.macedonga.visor.gallery.notePlaces
import com.macedonga.visor.home.moodWords
import com.macedonga.visor.features.Features
import com.macedonga.visor.features.bringFocusBack
import com.macedonga.visor.features.keepFocusOnWear
import com.macedonga.visor.language.keepAssistantConfig
import com.macedonga.visor.log.EventLog
import com.macedonga.visor.notify.PhoneContacts
import com.macedonga.visor.outside.DeveloperMode
import com.macedonga.visor.outside.Glimpse
import com.macedonga.visor.outside.Outside
import com.macedonga.visor.pairs.pairPrefs
import com.macedonga.visor.settings.KeepOnGlasses
import com.macedonga.visor.settings.PhoneSteady
import com.macedonga.visor.settings.WAKE_WORD_PREFS
import com.macedonga.visor.settings.keepCustomWakePhrase
import com.macedonga.visor.settings.keepHeyMeta
import com.macedonga.visor.settings.keepMuseWithWakeWord
import com.macedonga.visor.ui.allows
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/** The foreground service holding the one session with the glasses. */
@AndroidEntryPoint
class GlassesService : Service() {

    @Inject
    lateinit var connection: GlassesConnection

    // Injected so it exists from the first link: it registers as the glasses' assistant on READY.
    @Inject
    lateinit var assistant: Assistant

    @Inject
    lateinit var contacts: PhoneContacts

    @Inject
    lateinit var sharing: PhoneSharing

    @Inject
    lateinit var navigation: Navigation

    @Inject
    lateinit var kind: LinkKind

    @Inject
    lateinit var keeper: LeKeeper

    @Inject
    lateinit var media: MediaImport

    @Inject
    lateinit var importChoice: ImportChoice

    @Inject
    lateinit var live: LiveStream

    @Inject
    lateinit var glassesConfig: GlassesConfig

    @Inject
    lateinit var hold: HoldIntent

    @Inject
    lateinit var assistantConfig: AssistantConfigStore

    @Inject
    lateinit var log: EventLog

    @Inject
    lateinit var developer: DeveloperMode

    @Inject
    lateinit var glassesSettings: GlassesSettings

    @Inject
    lateinit var steady: PhoneSteady

    @Inject
    lateinit var keepOnGlasses: KeepOnGlasses

    // Injected so the widget and the Quick Settings tile follow the glasses while no screen is open.
    @Inject
    lateinit var outside: Outside

    // Injected so a Display's band is linked while the service runs.
    @Inject
    lateinit var band: BandLink

    // Injected so the glasses get Visor's manifest again whenever they connect holding another.
    @Inject
    lateinit var manifests: ManifestSync

    // Injected so captions started from the glasses are kept while no screen is open.
    @Inject
    lateinit var captionTranscripts: CaptionTranscripts

    // Injected so a translation on glasses with no display is said aloud while no screen is open.
    @Inject
    lateinit var translationSpeaker: TranslationSpeaker

    @Inject
    lateinit var features: Features

    @Inject
    lateinit var hearing: Hearing

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private var started = false

    /** The notification collector, held so it can be stopped before anything else is. */
    private var notifications: Job? = null

    /** What the collector last posted, for a later start intent to post again. */
    @Volatile
    private var posted: Notification? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        createNotificationChannel(this)
        running = true
        _holding.value = true
        if (intent?.action == ACTION_STOP_LIVE) {
            log.add("Live: Stop was pressed in the notification")
            if (live.forLiveAi) endLiveAi() else live.leave()
            return START_STICKY
        }
        if (intent?.action == ACTION_DISCONNECT) {
            turnOff()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_CONNECT) setOff(this, false)

        // Without Bluetooth there is no link to hold.
        if (!bluetoothAllowed(this)) {
            stopSelf()
            return START_NOT_STICKY
        }

        val shown = posted ?: notification(Status(getString(R.string.mood_searching), null, false, null, null))
        // With the microphone type too, Android lets the phone's speech recogniser hear the glasses while Visor is in
        // the background (a phone language such as Russian). That type can only be taken while Visor is in front, so
        // from the background the service starts without it, and Visor's screen adds it on its next resume.
        val withMic = allows(Manifest.permission.RECORD_AUDIO)
        try {
            startForeground(
                NOTIFICATION_ID, shown,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or (if (withMic) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0),
            )
        } catch (e: Exception) {
            if (!withMic) throw e
            startForeground(NOTIFICATION_ID, shown, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        }
        // Turned off after this start was asked for: only the person turns it on again.
        if (isOff(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        getSystemService(NotificationManager::class.java).cancel(OFF_NOTIFICATION_ID)
        if (intent?.action == ACTION_HEAR) return START_STICKY

        // One session only: later intents switch pair or retry.
        if (!started) {
            started = true
            connection.start(scope, targetFrom(intent))
            contacts.start(scope)
            sharing.start(scope)
            navigation.start(scope)
            moveToLe()
            holdLe()
            notePlaces(this, scope, connection, media.places)
            importOnItsOwn(this, scope, connection, media, importChoice)
            keepAssistantConfig(scope, connection, glassesConfig, glassesSettings, assistantConfig, hold, log)
            developer.keep(scope)
            keepCameraInLine(scope, glassesSettings, assistantConfig, log)
            keepMuseWithWakeWord(scope, glassesSettings, prefs = { pairPrefs(this, WAKE_WORD_PREFS, it) }, note = { log.add("Custom wake word: $it") })
            keepHeyMeta(
                scope, connection, glassesSettings, assistantConfig, getSharedPreferences("hey_meta", MODE_PRIVATE),
                flag = { glassesConfig.state.value.values[it] }, note = { log.add("Hey Meta: $it") },
            )
            keepCustomWakePhrase(scope, this, connection, assistant)
            keepFocusOnWear(scope, connection, features, hearing, log)
            bringFocusBack(scope, this, connection, features, hearing, assistant, log)
            keepLandscape(scope, connection, glassesSettings, glassesConfig, log)
            media.steadiedOnGlasses = steadiedOnGlasses(glassesSettings)
            media.steadyOnPhone = { steady.on.value }
            media.keepOnGlasses = { keepOnGlasses.on.value }
            notifications = scope.launch {
                var shown: Shown? = null
                combine(connection.state, liveNow(), outside.glimpse, ::Triple).collect { (state, now, glimpse) ->
                    // The state changes every few seconds; the notification only when what it says does.
                    val shows: Shown = now ?: status(state, glimpse)
                    if (shows != shown) {
                        shown = shows
                        val n = when (shows) {
                            is Status -> notification(shows)
                            is LiveNow -> liveNotification(shows)
                        }
                        posted = n
                        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, n)
                    }
                    if (state.noGlasses) stopSelf()
                }
            }
        } else if (intent?.action == ACTION_RECONNECT || intent?.action == ACTION_CONNECT) {
            retry()
        } else if (intent?.action == ACTION_RELOAD) {
            reload(targetFrom(intent))
        } else {
            targetFrom(intent)?.let(::switchTo)
        }
        return START_STICKY
    }

    /** Another pair asked for: the session with this one ends first, as the glasses hold one each. */
    private fun switchTo(target: GlassesTarget) {
        if (target.serial == connection.state.value.target?.serial) return
        if (live.usingWifi || media.importing.value) return
        // Asked twice in a row, the second finds this pair already chosen.
        scope.launch { connection.restart(scope, target) { it.target?.serial == target.serial } }
    }

    /** Restarts the session from the store after a backup restores or replaces keys. */
    private fun reload(target: GlassesTarget?) {
        if (live.usingWifi || media.importing.value) return
        scope.launch { connection.restart(scope, target) }
    }

    /** [reconnect]: a waiting pair is tried now, unless a new session would end the Live's or an import's on Wi-Fi. */
    private fun retry() {
        val state = connection.state.value
        if (state.link != LinkState.DISCONNECTED && state.link != LinkState.LOST) return
        if (live.usingWifi || media.importing.value) return
        scope.launch {
            // Tried again on Bluetooth: a Wi-Fi link that dropped is not one to wait for.
            connection.restart(scope, state.target?.takeIf { it.link is GlassesLink.Bluetooth }) {
                it.link != LinkState.DISCONNECTED && it.link != LinkState.LOST
            }
        }
    }

    /** Lets go of the glasses, on Bluetooth and on the Wi-Fi of a Live or an import, until the person connects them again. */
    private fun turnOff() {
        setOff(this, true)
        log.add("App: turned off; it connects again when asked to")
        getSystemService(NotificationManager::class.java).notify(OFF_NOTIFICATION_ID, offNotification())
        live.stop()
        scope.launch {
            withTimeoutOrNull(IMPORT_STOP_MS) { media.stop() }
            // Connect may have come while the import ended.
            if (isOff(this@GlassesService)) stopSelf()
        }
    }

    override fun onDestroy() {
        running = false
        assistant.stopErrands()
        // Blocking: a new session must not open while the glasses still hold this one.
        runBlocking {
            // The collector stops first, so nothing is posted once the connection ends.
            notifications?.cancelAndJoin()
            connection.stop()
        }
        if (watchingBluetooth) runCatching { unregisterReceiver(bluetoothBack) }
        keeper.release()
        scope.cancel()
        _holding.value = false
        super.onDestroy()
    }

    /** Moves an RFCOMM session onto LE once LE is up, as their sleep cuts RFCOMM; never mid-stream, at most once a minute. */
    private fun moveToLe() {
        scope.launch {
            var last = 0L
            combine(connection.state, kind.overLe, keeper.connected) { state, le, held ->
                // A session moved to Wi-Fi for a lease is not on LE either, and stays where it is.
                held && !le && state.link == LinkState.READY && state.device?.streamingActive != true && state.target?.link !is GlassesLink.Wifi
            }
                .distinctUntilChanged()
                .collect { move ->
                    val now = System.currentTimeMillis()
                    if (!move || now - last < MOVE_EVERY_MS) return@collect
                    last = now
                    connection.restart(scope, connection.state.value.target)
                }
        }
    }

    // Bluetooth turned off and on kills the GATT client the keeper holds, and hold() keeps a dead one (#114).
    private val bluetoothBack = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1) != BluetoothAdapter.STATE_ON) return
            val address = (connection.state.value.target?.link as? GlassesLink.Bluetooth)?.address ?: return
            keeper.note("Bluetooth is back on, holding the glasses again")
            keeper.release()
            keeper.hold(address)
        }
    }
    private var watchingBluetooth = false

    /** Hold an LE link to the paired glasses for as long as the service runs, as the Meta app does. */
    private fun holdLe() {
        ContextCompat.registerReceiver(this, bluetoothBack, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)
        watchingBluetooth = true
        scope.launch {
            connection.state.map { (it.target?.link as? GlassesLink.Bluetooth)?.address }.distinctUntilChanged().collect { address ->
                if (address != null) keeper.hold(address)
            }
        }
        // Fast while they are open and talking, relaxed while folded.
        scope.launch {
            connection.state.map { it.link == LinkState.READY && it.device?.hinge == "OPEN" }.distinctUntilChanged().collect(keeper::fast)
        }
    }

    /** What the ongoing notification shows: the connection, or the Live while it runs. */
    private sealed interface Shown

    /** What the Live is doing, for the notification. */
    private data class LiveNow(
        @StringRes val label: Int, val since: Long, val badge: String, val liveAi: Boolean = false, val stopping: Boolean = false,
    ) : Shown

    private val endingLiveAi = MutableStateFlow(false)

    /** The whole session: without its camera Live AI would go on blind. */
    private fun endLiveAi() {
        if (!endingLiveAi.compareAndSet(expect = false, update = true)) return
        scope.launch {
            try {
                assistant.stopLiveAi()
                if (live.forLiveAi) live.stop()
            } finally {
                endingLiveAi.value = false
            }
        }
    }

    private fun liveAiLabel() = combine(assistant.liveAiPaused, endingLiveAi) { paused, ending ->
        when {
            ending -> R.string.live_stopping
            paused -> R.string.cf_now_paused
            else -> R.string.meta_ai_listening
        }
    }

    private fun liveNow() = combine(
        live.status, live.since, live.outputs.recording, live.outputs.broadcast.state, liveAiLabel(),
    ) { status, since, recording, broadcast, liveAiLabel ->
        when {
            status.phase == LivePhase.IDLE || status.phase == LivePhase.FAILED -> null
            recording != null -> LiveNow(R.string.live_notification_recording, recording.since, getString(R.string.live_rec))
            broadcast.phase == BroadcastPhase.LIVE -> LiveNow(R.string.live_notification_on_air, broadcast.since, getString(R.string.live_on_air))
            live.forLiveAi -> LiveNow(liveAiLabel, since, getString(R.string.meta_ai_live_ai), liveAi = true, stopping = liveAiLabel == R.string.live_stopping)
            else -> LiveNow(R.string.live_notification_watching, since, getString(R.string.live_badge))
        }
    }.distinctUntilChanged()

    /** While the Live runs: what it is doing, how long for, a way back to it and one to stop it. On Android 16 a Live Update. */
    private fun liveNotification(now: LiveNow): Notification {
        val page = if (now.liveAi) MainActivity.OPEN_META_AI else MainActivity.OPEN_LIVE
        val open = Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_OPEN, page)
        val stop = PendingIntent.getService(this, 1, Intent(this, GlassesService::class.java).setAction(ACTION_STOP_LIVE), PendingIntent.FLAG_IMMUTABLE)
        val builder = Notification.Builder(this, LIVE_CHANNEL_ID)
            .setContentTitle(getString(if (now.liveAi) R.string.meta_ai_live_ai else R.string.live_notification_title))
            .setContentText(getString(now.label))
            .setSmallIcon(R.drawable.ic_stat_visor)
            .setOngoing(true)
            .setCategory(Notification.CATEGORY_STATUS)
            .setContentIntent(PendingIntent.getActivity(this, 4, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        if (!now.stopping) builder.addAction(Notification.Action.Builder(null, getString(R.string.live_stop), stop).build())
        if (now.since > 0) builder.setWhen(now.since).setShowWhen(true).setUsesChronometer(true)
        if (Build.VERSION.SDK_INT >= 36) {
            builder.setShortCriticalText(now.badge)
            // setRequestPromotedOngoing exists from Android 16.1.
            if (Build.VERSION.SDK_INT_FULL >= Build.VERSION_CODES_FULL.BAKLAVA_1) builder.setRequestPromotedOngoing(true)
        }
        return builder.build()
    }

    /** The target from the intent, or null to let the store decide. */
    private fun targetFrom(intent: Intent?): GlassesTarget? {
        if (intent == null) return null
        val serial = intent.getStringExtra(EXTRA_SERIAL) ?: return null
        val address = intent.getStringExtra(EXTRA_ADDRESS) ?: return null
        return GlassesTarget(GlassesLink.Bluetooth(address), serial)
    }

    /** The connection notification: the home's word for the pair and the batteries, which [text] spells out for TalkBack. */
    private data class Status(val title: String, val glasses: Int?, val charging: Boolean, val case: Int?, val text: String?) : Shown

    private fun status(state: GlassesState, glimpse: Glimpse): Status {
        val title = getString(if (state.diagnosis == Diagnosis.EVICTED) R.string.connection_key_refused else moodWords(glimpse.mood))
        val text = listOfNotNull(
            glimpse.glasses?.let { getString(if (glimpse.charging) R.string.notify_glasses_charging else R.string.notify_glasses, it) },
            glimpse.case?.let { getString(R.string.widget_case, it) },
        ).joinToString(" · ").ifEmpty { null }
        return Status(title, glimpse.glasses, glimpse.charging, glimpse.case, text)
    }

    private fun notification(status: Status): Notification =
        Notification.Builder(this, CHANNEL_ID)
            .setContentTitle(status.title)
            .setContentText(status.text)
            .setShowWhen(false)
            .setStyle(Notification.DecoratedCustomViewStyle())
            .setCustomContentView(statusViews(status))
            .setSmallIcon(R.drawable.ic_stat_visor)
            .setOngoing(true)
            .setContentIntent(
                PendingIntent.getActivity(
                    this,
                    0,
                    Intent(this, MainActivity::class.java),
                    PendingIntent.FLAG_IMMUTABLE,
                ),
            )
            .addAction(action(R.string.glasses_disconnect, ACTION_DISCONNECT))
            .build()

    /** Left in the shade once Visor is off: what it is, and the way back. */
    private fun offNotification(): Notification =
        Notification.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.visor_off))
            .setContentText(getString(R.string.visor_off_text))
            .setSmallIcon(R.drawable.ic_stat_visor)
            .setShowWhen(false)
            .setAutoCancel(true)
            .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
            .addAction(action(R.string.glasses_connect, ACTION_CONNECT))
            .build()

    private fun action(@StringRes label: Int, action: String): Notification.Action {
        val intent = Intent(this, GlassesService::class.java).setAction(action)
        return Notification.Action.Builder(null, getString(label), PendingIntent.getService(this, 2, intent, PendingIntent.FLAG_IMMUTABLE)).build()
    }

    /** The widget's look in the shade: icons and numbers, tinted with the shade's own text colour. */
    private fun statusViews(status: Status): RemoteViews {
        val v = RemoteViews(packageName, R.layout.notification_glasses)
        v.setTextViewText(R.id.title, status.title)
        val numbers = status.glasses != null || status.case != null
        v.setViewVisibility(R.id.readouts, if (numbers) View.VISIBLE else View.GONE)
        if (numbers) {
            v.setContentDescription(R.id.readouts, status.text)
            for (icon in listOf(R.id.glasses_icon, R.id.bolt, R.id.case_icon)) {
                v.setColorStateListAttr(icon, "setImageTintList", android.R.attr.textColorSecondary)
            }
            val glasses = if (status.glasses != null) View.VISIBLE else View.GONE
            v.setViewVisibility(R.id.glasses_icon, glasses)
            v.setViewVisibility(R.id.glasses, glasses)
            status.glasses?.let { v.setTextViewText(R.id.glasses, "$it%") }
            v.setViewVisibility(R.id.bolt, if (status.charging && status.glasses != null) View.VISIBLE else View.GONE)
            val case = if (status.case != null) View.VISIBLE else View.GONE
            v.setViewVisibility(R.id.case_icon, case)
            v.setViewVisibility(R.id.case_level, case)
            status.case?.let { v.setTextViewText(R.id.case_level, "$it%") }
        }
        return v
    }

    companion object {
        private const val MOVE_EVERY_MS = 60_000L
        const val CHANNEL_ID = "connection"
        const val LIVE_CHANNEL_ID = "live"
        const val NOTIFICATION_ID = 1
        private const val OFF_NOTIFICATION_ID = 10
        private const val IMPORT_STOP_MS = 10_000L
        const val ACTION_STOP_LIVE = "com.macedonga.visor.action.STOP_LIVE"
        const val ACTION_RECONNECT = "com.macedonga.visor.action.RECONNECT"
        /** The person turns Visor off or on again, from its notification. */
        private const val ACTION_DISCONNECT = "com.macedonga.visor.action.DISCONNECT"
        private const val ACTION_CONNECT = "com.macedonga.visor.action.CONNECT"
        const val ACTION_RELOAD = "com.macedonga.visor.action.RELOAD"
        /** Only takes the foreground service's microphone type, now that Visor is in front. */
        const val ACTION_HEAR = "com.macedonga.visor.action.HEAR"

        @Volatile
        private var running = false

        val isRunning: Boolean get() = running

        private val _holding = MutableStateFlow(false)

        /** True until the service has let go of the glasses whole: the session, and then the LE link under it. */
        val holding: StateFlow<Boolean> = _holding.asStateFlow()

        /** With Visor in front: let the running service hear in the background too. */
        fun hearInBackground(context: Context) {
            if (!running || isOff(context) || !bluetoothAllowed(context) || !context.allows(Manifest.permission.RECORD_AUDIO)) return
            runCatching { context.startForegroundService(Intent(context, GlassesService::class.java).setAction(ACTION_HEAR)) }
        }

        const val EXTRA_ADDRESS = "com.macedonga.visor.extra.ADDRESS"
        const val EXTRA_SERIAL = "com.macedonga.visor.extra.SERIAL"

        /** The silent connection and Live channels. */
        fun createNotificationChannel(context: Context) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.connection_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                setShowBadge(false)
                enableVibration(false)
                enableLights(false)
            }
            context.getSystemService(NotificationManager::class.java)
                .createNotificationChannel(channel)
            // A Live Update needs more than low importance; it stays silent all the same.
            val live = NotificationChannel(LIVE_CHANNEL_ID, context.getString(R.string.live_notification_title), NotificationManager.IMPORTANCE_DEFAULT).apply {
                setShowBadge(false)
                setSound(null, null)
                enableVibration(false)
                enableLights(false)
            }
            context.getSystemService(NotificationManager::class.java).createNotificationChannel(live)
        }

        @Volatile
        private var onScreen = false

        // Turned off with Visor on the screen: coming back to it, as after the lock screen, does not turn it on again.
        @Volatile
        private var offInside = false

        /** The person turned Visor off. Kept across restarts of Visor and the phone: only [start] and [connect] end it. */
        fun isOff(context: Context): Boolean = prefs(context).getBoolean(OFF, false)

        private fun setOff(context: Context, off: Boolean) {
            offInside = off && onScreen
            prefs(context).edit().putBoolean(OFF, off).apply()
        }

        private fun prefs(context: Context) = context.getSharedPreferences("connection", Context.MODE_PRIVATE)
        private const val OFF = "off"

        /** Visor came on the screen: turned off from outside it, or on an earlier run, it is on again. */
        fun opened(context: Context) {
            onScreen = true
            if (isOff(context) && !offInside) start(context)
        }

        /** Visor left the screen. */
        fun left() {
            onScreen = false
        }

        /** The person asks for the glasses, or for [target]: this turns Visor on when it is off. */
        fun start(context: Context, target: GlassesTarget? = null) {
            setOff(context, false)
            if (!bluetoothAllowed(context)) return
            val intent = Intent(context, GlassesService::class.java)
            if (target != null) (target.link as? GlassesLink.Bluetooth)?.let { intent.putExtra(EXTRA_SERIAL, target.serial).putExtra(EXTRA_ADDRESS, it.address) }
            context.startForegroundService(intent)
        }

        /** The person asks for the glasses now: [reconnect], and Visor on again when it was off. */
        fun connect(context: Context) {
            setOff(context, false)
            reconnect(context)
        }

        /** Start the service, or have the running one try the glasses again now. Not while Visor is off: anything may ask for this. */
        fun reconnect(context: Context) {
            if (isOff(context) || !bluetoothAllowed(context)) return
            context.startForegroundService(Intent(context, GlassesService::class.java).setAction(ACTION_RECONNECT))
        }

        /** Start the service, or restart its session so newly restored keys take effect. */
        fun reload(context: Context, target: GlassesTarget? = null) {
            if (isOff(context) || !bluetoothAllowed(context)) return
            val intent = Intent(context, GlassesService::class.java).setAction(ACTION_RELOAD)
            if (target != null) (target.link as? GlassesLink.Bluetooth)?.let { intent.putExtra(EXTRA_SERIAL, target.serial).putExtra(EXTRA_ADDRESS, it.address) }
            context.startForegroundService(intent)
        }

        // Checked before a foreground start: a service that stops before startForeground crashes the app.
        private fun bluetoothAllowed(context: Context) = context.allows(Manifest.permission.BLUETOOTH_CONNECT)

        fun stop(context: Context) {
            context.stopService(Intent(context, GlassesService::class.java))
        }

        /** The person turns Visor off on the Glasses page. */
        fun disconnect(context: Context) {
            setOff(context, true)
            if (running) context.startService(Intent(context, GlassesService::class.java).setAction(ACTION_DISCONNECT))
        }
    }
}
