@file:OptIn(ExperimentalForeignApi::class)

package com.macedonga.visor.shared

import com.macedonga.visor.core.assistant.CameraAction
import com.macedonga.visor.core.assistant.VOICE_PHOTOS_OFF
import com.macedonga.visor.core.assistant.muse.MetaAiLogin
import com.macedonga.visor.core.connection.Shutter
import com.macedonga.visor.core.connection.VideoKind
import com.macedonga.visor.core.media.GlassesConfig
import com.macedonga.visor.core.media.answerWaitS
import com.macedonga.visor.core.media.keepAnswerWait
import com.macedonga.visor.core.media.keepPhotoSwitch
import com.macedonga.visor.core.media.keepSwitch
import com.macedonga.visor.core.media.takesPhotos
import com.macedonga.visor.core.session.LinkState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import platform.Foundation.timeIntervalSince1970
import com.macedonga.visor.core.assistant.AppAnswer
import com.macedonga.visor.core.assistant.AppClaim
import com.macedonga.visor.core.assistant.AppTools
import com.macedonga.visor.core.assistant.AppVoices
import com.macedonga.visor.core.assistant.Assistant
import com.macedonga.visor.core.assistant.AssistantConfigStore
import com.macedonga.visor.core.assistant.Brain
import com.macedonga.visor.core.assistant.ChatGptPlan
import com.macedonga.visor.core.assistant.Diary
import com.macedonga.visor.core.assistant.File
import com.macedonga.visor.core.assistant.GlassesPhotos
import com.macedonga.visor.core.assistant.Hearing
import com.macedonga.visor.core.assistant.LiveAiCamera
import com.macedonga.visor.core.assistant.PhoneHearing
import com.macedonga.visor.core.assistant.PhoneStart
import com.macedonga.visor.core.assistant.PhoneVoice
import com.macedonga.visor.core.assistant.UserDefaultsPrefs
import com.macedonga.visor.core.assistant.localeOf
import com.macedonga.visor.core.assistant.takeFilesFrom
import com.macedonga.visor.core.assistant.agents.AgentHub
import com.macedonga.visor.core.assistant.agents.AgentStore
import com.macedonga.visor.core.assistant.mcp.McpHub
import com.macedonga.visor.core.assistant.muse.MuseAccount
import com.macedonga.visor.core.assistant.mcp.McpStore
import com.macedonga.visor.core.assistant.mcp.SignIn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.macedonga.visor.core.connection.GlassesConnection
import com.macedonga.visor.core.connection.isDisplayBuild
import com.macedonga.visor.core.media.AirshipReceiver
import com.macedonga.visor.core.media.LivePhase
import com.macedonga.visor.core.media.LiveStream
import com.macedonga.visor.core.protocol.PhoneOs
import com.macedonga.visor.core.settings.GlassesSettings
import com.macedonga.visor.core.settings.asBool
import com.macedonga.visor.metaai.MetaAiDiary
import com.macedonga.visor.settings.AssistantSettings
import com.macedonga.visor.settings.ConfigAssistantSettings
import com.macedonga.visor.settings.CWW_KEY
import com.macedonga.visor.settings.LIVE_AI_WITH_MUSE
import com.macedonga.visor.settings.MUSE_KEY
import com.macedonga.visor.settings.WAKE_WORD_ENROLLED
import com.macedonga.visor.settings.WAKE_WORD_PREFS
import com.macedonga.visor.settings.WakeWordEnrolment
import com.macedonga.visor.settings.keepHeyMeta
import com.macedonga.visor.settings.WakeWordModel
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import platform.CoreGraphics.CGRectMake
import platform.CoreGraphics.CGSizeMake
import platform.Foundation.NSBundle
import platform.Foundation.NSUserDefaults
import platform.UIKit.UIColor
import platform.UIKit.UIGraphicsImageRenderer
import platform.UIKit.UIGraphicsImageRendererFormat
import platform.UIKit.UIImage
import platform.UIKit.UIImageJPEGRepresentation
import platform.UIKit.UIRectFill
import platform.Network.nw_path_get_status
import platform.Network.nw_path_monitor_create
import platform.Network.nw_path_monitor_set_queue
import platform.Network.nw_path_monitor_set_update_handler
import platform.Network.nw_path_monitor_start
import platform.Network.nw_path_status_satisfied
import platform.darwin.dispatch_get_main_queue

/** "Hey Meta" answered by this iPhone: the assistant over its connection, the diary in the app's files. */
internal class IosAssistant(
    private val connection: GlassesConnection,
    private val settings: GlassesSettings,
    hearing: Hearing,
    airship: AirshipReceiver,
    live: LiveStream,
    private val glassesConfig: GlassesConfig,
    start: PhoneStart,
    version: String,
    scope: CoroutineScope,
    museLogin: MetaAiLogin,
    /** The tools linked computers offer, and what the model is told of the computers while none can be asked. */
    tools: AppTools = AppTools { emptyList() },
    computers: () -> String = { "" },
) : PhoneAssistant {
    private val shutter = Shutter(connection)
    override val store = AssistantConfigStore(UserDefaultsPrefs("assistant"))
    internal val chatGpt = ChatGptPlan(UserDefaultsPrefs("chatgpt_plan"), store)
    private val muse = MuseAccount(UserDefaultsPrefs("muse"), store, museLogin)
    override val hub = McpHub(McpStore(UserDefaultsPrefs("mcp")), version)
    private val chatGptWeb = ChatGptWeb()
    override val agents = AgentHub(AgentStore(UserDefaultsPrefs("agents")), version, "ios", chatGptWeb)
    private val onPhone = AppleModels()

    // Every change of network, as Android watches it: a server out of reach may be reachable on the new one.
    private val network = nw_path_monitor_create().also { monitor ->
        nw_path_monitor_set_update_handler(monitor) { path ->
            onPhone.online.value = nw_path_get_status(path) == nw_path_status_satisfied
            onPhone.look()
            hub.networkChanged()
        }
        nw_path_monitor_set_queue(monitor, dispatch_get_main_queue())
        nw_path_monitor_start(monitor)
    }

    private val diary = Diary(File(appFiles() + "/assistant"), File(appFiles() + "/assistant_turns.json"), File(appFiles() + "/assistant_photos"))

    /** The photos the glasses take for questions, on svc53. */
    val photos = GlassesPhotos()

    private val wakeNotes = MutableSharedFlow<String>(extraBufferCapacity = 8)
    private val heyNotes = MutableSharedFlow<String>(extraBufferCapacity = 8)
    private val photoNotes = MutableSharedFlow<String>(extraBufferCapacity = 8)
    private val museNotes = MutableSharedFlow<String>(extraBufferCapacity = 8)
    private val waitNotes = MutableSharedFlow<String>(extraBufferCapacity = 8)
    private val phoneNotes = MutableSharedFlow<String>(extraBufferCapacity = 32)
    private val reminders = remindersOnIphone(scope, phoneNotes::tryEmit)
    private val datebook = IosDatebook(phoneNotes::tryEmit)

    val assistant = Assistant(
        connection, speech = PhoneHearing(), voice = PhoneVoice(),
        brain = Brain(store, diary, hub, IosPhoneActions(phoneNotes::tryEmit), tools, chatGpt, muse, IosHandset(reminders, datebook, phoneNotes::tryEmit), computers, IosTaskNotices(scope), agents, onPhone),
        store = store,
        diary = diary,
        liveSession = live.wifiSession,
        liveFrame = live::frameNow,
        // A Live view already running is the camera; only a stream Live AI opened is Live AI's to close.
        camera = object : LiveAiCamera {
            override fun on() = live.startLiveAi()
            override fun off() = live.stopLiveAi()
            override val frames: Flow<Boolean> = live.status.map { it.phase == LivePhase.RUNNING }.distinctUntilChanged()
        },
        glassesPhotos = photos,
        glassesVoice = { settings.value("assistant_voice_id") },
        liveAiDetailed = { asBool(settings.value("detailed_responses_live_ai_enabled")) },
        liveAiVoiceOnly = { asBool(settings.value("live_ai_voice_only")) },
        followUps = { asBool(settings.value("assistant_follow_up_enabled")) },
        hearing = hearing,
        processingTimeoutS = { glassesConfig.answerWaitS },
        phone = null,
        display = { isDisplayBuild(connection.state.value.info?.build) },
        cameraAction = ::act,
        apps = object : AppVoices {
            override fun claim(question: String): AppClaim? = null
            override suspend fun answer(claim: AppClaim, id: String, question: String, intent: String, budgetMs: Long): AppAnswer? = null
        },
        speechPrefs = UserDefaultsPrefs("speech"),
        appLocale = { localeOf((NSBundle.mainBundle.preferredLocalizations.firstOrNull() as? String) ?: "en") },
        lanBlocked = { false },
        modelJpeg = ::modelJpeg,
        os = PhoneOs.IOS,
        start = start,
        pressTime = PressHold,
    )


    init {
        assistant.takeFilesFrom(airship)
        // Voice photos need the glasses' demo switch on, as Android's developer mode keeps it: each time the glasses
        // connect, once the link has settled, and each time the switch under Meta AI changes.
        keepOnGlasses(scope, store.config.map { it.voicePhotos }) { on -> glassesConfig.keepPhotoSwitch(on) { photoNotes.tryEmit(it) } }
        // Untold, they give up after 20 s, and Visor with them (#281).
        keepOnGlasses(scope, store.config.map { c -> c.answerWaitSeconds.toLong().takeIf { c.enabled } }) { seconds ->
            glassesConfig.keepAnswerWait(seconds) { waitNotes.tryEmit(it) }
        }
        // Muse, which a custom phrase turns on, stops Live AI unless this is on. The glasses read it as they start.
        scope.launch {
            val ready = connection.state.map { it.link == LinkState.READY }.distinctUntilChanged()
            val enabled = store.config.map { it.enabled }.distinctUntilChanged()
            val muse = settings.state.map { asBool(settings.value(MUSE_KEY)) }.distinctUntilChanged()
            combine(ready, enabled, muse) { ready, enabled, muse -> ready && enabled && muse }.collectLatest { on ->
                if (!on) return@collectLatest
                delay(SETTLE_MS)
                glassesConfig.keepSwitch(LIVE_AI_WITH_MUSE, true, "keeping Live AI allowed while Muse is on, from the glasses' next restart") { museNotes.tryEmit(it) }
            }
        }
        // The phrase enrolled on the pair in use, so the phone hears it as a wake word too.
        scope.launch {
            connection.pair.collect { serial -> assistant.customWakePhrase = wakePrefs(serial).getString(WAKE_WORD_ENROLLED, null) }
        }
        keepHeyMeta(
            scope, connection, settings, store, UserDefaultsPrefs("hey_meta"),
            flag = { glassesConfig.state.value.values[it] }, note = { heyNotes.tryEmit(it) },
        )
        // With a custom phrase on the glasses, hatch_enabled goes on after each read: newer firmware wakes on the phrase only with it.
        scope.launch {
            settings.state.map { it.readAt }.distinctUntilChanged().collect { readAt ->
                if (readAt == null || settings.value(CWW_KEY)?.let { asBool(it) } != true) return@collect
                val state = settings.state.value
                if (MUSE_KEY in state.pending || MUSE_KEY in state.kept || settings.value(MUSE_KEY)?.let { asBool(it) } == true) return@collect
                if (settings.writeQuietly(MUSE_KEY, "true")) wakeNotes.tryEmit("turning on the glasses' Muse switch, which newer firmware wants for it. With it on, the glasses leave notifications to the phone's voice")
            }
        }
    }

    /** [keep] with what is [wanted], each time that changes or the glasses connect, once the link has settled. */
    private fun <T : Any> keepOnGlasses(scope: CoroutineScope, wanted: Flow<T?>, keep: suspend (T) -> Unit) {
        scope.launch {
            var upAt = 0L
            val ready = connection.state.map { it.link == LinkState.READY }.distinctUntilChanged()
                .onEach { if (it) upAt = nowMs() }
            combine(ready, wanted.distinctUntilChanged()) { up, value -> value.takeIf { up } }.collectLatest { value ->
                value ?: return@collectLatest
                delay(upAt + SETTLE_MS - nowMs())
                keep(value)
            }
        }
    }

    override val metaAi = MetaAiDiary(assistant, reminders, connection.state, store.config, scope, object : MetaAiDiary.SpokenPace {
        private val defaults = NSUserDefaults.standardUserDefaults
        override fun read(): Float = defaults.floatForKey(PACE)
        override fun keep(cps: Float) = defaults.setFloat(cps, PACE)
    })

    override val phone = IosAssistantPhone(hub)

    init {
        // An answer that came to Visor's listener closes the page it came from.
        scope.launch {
            var waiting = false
            chatGpt.signIn.collect { s ->
                if (waiting && s !is ChatGptPlan.SignIn.Waiting) withContext(Dispatchers.Main) { InAppBrowser.close() }
                waiting = s is ChatGptPlan.SignIn.Waiting
            }
        }
        scope.launch {
            var waiting = false
            hub.signIn.collect { s ->
                if (waiting && s !is SignIn.InBrowser) withContext(Dispatchers.Main) { InAppBrowser.close() }
                waiting = s is SignIn.InBrowser
            }
        }
    }

    /** What the assistant says, for the event log. */
    val notes: List<Pair<String, Flow<String>>> =
        listOf("Assistant: " to assistant.notes, "ChatGPT: " to chatGpt.notes, "Muse: " to muse.notes, "Tools: " to hub.notes, "Custom wake word: " to wakeNotes, "Hey Meta: " to heyNotes, "Voice photos: " to photoNotes, "Assistant: " to waitNotes, "Live AI: " to museNotes, "" to phoneNotes)

    /** A photo or video asked by voice, as Android's AssistantCamera takes it. */
    private suspend fun act(action: CameraAction): Boolean = when (action) {
        CameraAction.TAKE_PHOTO -> {
            // The switch as the wearer left it, and the glasses told so: a value from before it went off does not count.
            check(store.config.value.voicePhotos) { VOICE_PHOTOS_OFF }
            check(glassesConfig.takesPhotos) { "the glasses are not set up for voice photos yet; try again in a minute" }
            shutter.photo()
        }
        CameraAction.RECORD_VIDEO, CameraAction.RECORD_HYPERLAPSE -> {
            check(!shutter.recording.first()) { "a video is already recording; stop it before starting another" }
            shutter.video(if (action == CameraAction.RECORD_HYPERLAPSE) VideoKind.HYPERLAPSE else VideoKind.VIDEO)
        }
        CameraAction.STOP_RECORDING -> {
            // Away, or before the glasses said what the camera does, stop() would answer "stopped" unasked.
            val state = connection.state.value
            check(state.link == LinkState.READY) { "the glasses are not connected" }
            check(state.device?.camera != null) { "the glasses have not said whether they are recording" }
            shutter.stop()
        }
    }

    override fun settings(wakeWord: WakeWordModel?): AssistantSettings =
        ConfigAssistantSettings(store, assistant.phase, chatGpt, muse, hub, agents, onPhone, wakeWord, datebook, MapChoice.row) { assistant.ask(it) }

    // Each pair has its own phrase.
    override fun wakeWord(scope: CoroutineScope): WakeWordModel? = WakeWordEnrolment(assistant, settings, wakePrefs(connection.pair.value), scope)

    private fun wakePrefs(serial: String?) = UserDefaultsPrefs(serial?.let { "${WAKE_WORD_PREFS}_$it" } ?: WAKE_WORD_PREFS)
}

private const val PACE = "meta_ai.speech_cps"
private const val SETTLE_MS = 20_000L

private fun nowMs(): Long = (platform.Foundation.NSDate().timeIntervalSince1970 * 1000).toLong()

/** Whatever the glasses or a tool sent for a picture, as an upright JPEG of at most [maxSide] a side; null when it holds no image. */
private fun modelJpeg(bytes: ByteArray, maxSide: Double = 1568.0): ByteArray? {
    val image = imageAt(bytes, 0)
        ?: indexOf(bytes, byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte()))?.let { imageAt(bytes, it) }
        ?: indexOf(bytes, "ftyp".encodeToByteArray())?.takeIf { it >= 4 }?.let { imageAt(bytes, it - 4) }
        ?: return null
    val (width, height) = image.size.useContents { width to height }
    if (width <= 0.0 || height <= 0.0) return null
    val scale = minOf(1.0, maxSide / maxOf(width, height))
    val format = UIGraphicsImageRendererFormat.defaultFormat().apply { this.scale = 1.0 }
    // Drawn again, so the photo's Exif orientation is in its pixels.
    val upright = UIGraphicsImageRenderer(CGSizeMake(width * scale, height * scale), format).imageWithActions {
        // A JPEG has no transparency: a chart's clear background would turn black.
        UIColor.whiteColor.setFill()
        UIRectFill(CGRectMake(0.0, 0.0, width * scale, height * scale))
        image.drawInRect(CGRectMake(0.0, 0.0, width * scale, height * scale))
    }
    return UIImageJPEGRepresentation(upright, 0.85)?.toByteArray()
}

private fun imageAt(bytes: ByteArray, at: Int): UIImage? = UIImage.imageWithData(bytes.copyOfRange(at, bytes.size).toData())

private fun indexOf(bytes: ByteArray, part: ByteArray): Int? {
    for (i in 0..bytes.size - part.size) if (part.indices.all { bytes[i + it] == part[it] }) return i
    return null
}
