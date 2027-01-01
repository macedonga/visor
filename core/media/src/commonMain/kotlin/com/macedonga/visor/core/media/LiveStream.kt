package com.macedonga.visor.core.media

import com.macedonga.visor.core.connection.DeviceState
import com.macedonga.visor.core.connection.GlassesConnection
import com.macedonga.visor.core.connection.GlassesLink
import com.macedonga.visor.core.connection.GlassesTarget
import com.macedonga.visor.core.connection.SocketFactory
import com.macedonga.visor.core.connection.MT_PEER_DEVICE_INFO
import com.macedonga.visor.core.connection.MT_PEER_GET_INFO
import com.macedonga.visor.core.connection.SVC_PEER_BUILD_INFO
import com.macedonga.visor.core.connection.SVC_STATUS
import com.macedonga.visor.core.connection.SessionHost
import com.macedonga.visor.core.connection.SessionHostFactory
import com.macedonga.visor.core.connection.SnApp
import com.macedonga.visor.core.connection.decodeDeviceStatePush
import com.macedonga.visor.core.connection.isDeviceStateType
import com.macedonga.visor.core.connection.isDisplayBuild
import com.macedonga.visor.core.connection.subscribeOn
import com.macedonga.visor.core.identity.IdentityBundle
import com.macedonga.visor.core.identity.IdentityStore
import com.macedonga.visor.core.protocol.Monitor
import com.macedonga.visor.core.protocol.SVC_AIRSHIP
import com.macedonga.visor.core.protocol.SVC_MEDIA_STREAMING_CONTROL
import com.macedonga.visor.core.protocol.SharedCounter
import com.macedonga.visor.core.protocol.Wire
import com.macedonga.visor.core.protocol.currentTimeMillis
import com.macedonga.visor.core.session.DataXConnection
import com.macedonga.visor.core.session.DataXError
import com.macedonga.visor.core.session.DataXMessage
import com.macedonga.visor.core.session.LinkState
import com.macedonga.visor.core.session.LinkStateChanged
import com.macedonga.visor.core.session.ProtocolError
import com.macedonga.visor.core.session.Responder
import com.macedonga.visor.core.session.ServiceData
import com.macedonga.visor.core.transport.LinkMeter
import kotlin.concurrent.Volatile
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** The glasses-side app a stream session runs in: the app manager's AppId. */
enum class GlassesApp(val id: Int, val label: String) {
    LIVE_STREAMING(3, "Livestream"),
    MMAI_LIVE(28, "Live AI"),
}

/** The SessionSettings ApplicationType. */
enum class SessionApp(val id: Int, val label: String) {
    FAIR_DEMO(3, "Demo"),
    MMAI_LIVE(4, "Live AI"),
}

/** The sizes a stream asks the glasses for. */
enum class StreamQuality(val width: Int, val height: Int, val label: String) {
    VERY_LOW(360, 640, "360p"),
    LOW(432, 768, "432p"),
    MEDIUM(504, 896, "504p"),
    HIGH(720, 1280, "720p"),
    FULL_HD(1080, 1920, "1080p"),
    /** What Live AI streams at, from the glasses' own MobileConfig (mmai_live_video_res_*). */
    LIVE_AI(432, 576, "432x576"),
}

/**
 * One reassembled frame: the glasses' presentation time in microseconds, then Annex-B video. [seq]
 * counts frames, so a reader can tell one was lost and wait for the next keyframe.
 */
class VideoFrame(
    val seq: Long,
    val ptsUs: Long,
    val data: ByteArray,
    val arrivedNs: Long = streamClockNs(),
    val codec: VideoCodec = VideoCodec.HEVC,
) {
    val isKey: Boolean by lazy { codec.isKeyFrame(data) }
}

/**
 * [delayMs] is how much later than the first frame, by the glasses' own clock, the latest frame
 * arrived: flat means no queue anywhere, growing means one is filling up. [maxGapMs] is the longest
 * wait between two frames in the last second.
 */
data class StreamStats(
    val frames: Int = 0,
    val bytes: Long = 0,
    val bytesPerSecond: Long = 0,
    val fps: Int = 0,
    val delayMs: Long = 0,
    val maxGapMs: Long = 0,
)

/** Where starting the stream has got to. */
enum class LivePhase { IDLE, WIFI, GLASSES, CAMERA, RUNNING, RESTARTING, FAILED }

/** Why it did not start, or stopped by itself. */
enum class LiveProblem {
    NOT_CONNECTED, IN_CASE, WIFI_OFF, WIFI_DIRECT_DENIED, LOCAL_NETWORK_DENIED, NO_KEY, NO_NETWORK, JOIN_FAILED, SESSION_FAILED, NO_VIDEO, GAVE_UP, VPN, WIFI_BUSY,
    TOO_HOT, LOW_BATTERY, FOLDED, TAKEN_OFF, STOPPED_BY_WEARER;

    /** The glasses ended the Live themselves. */
    val byGlasses: Boolean get() = this >= TOO_HOT
}

data class LiveStatus(val phase: LivePhase = LivePhase.IDLE, val problem: LiveProblem? = null)

/**
 * The svc51350 responder. A frame comes as VIDEO_CAST_BUFFER chunks closed by VIDEO_CAST_BUFFER_END,
 * which carries data too; codec parameter sets come on CODEC_CONFIGURATION_UPDATE_REQUEST. Audio comes the
 * same way as AAC access units, and a photo asked for mid-stream as PHOTO_CAST_BUFFER chunks of a HEIC.
 */
class StreamReceiver : Responder {

    private val frame = ByteRun()

    private val _frames = MutableSharedFlow<VideoFrame>(extraBufferCapacity = 512, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val frames: SharedFlow<VideoFrame> = _frames.asSharedFlow()

    private val _codecConfig = MutableStateFlow<ByteArray?>(null)
    val codecConfig: StateFlow<ByteArray?> = _codecConfig.asStateFlow()

    // HEVC until the parameter sets or a picture say otherwise.
    private var codec = VideoCodec.HEVC
    private val _videoCodec = MutableStateFlow<VideoCodec?>(null)
    val videoCodec: StateFlow<VideoCodec?> = _videoCodec.asStateFlow()

    private val audioChunks = ByteRun()
    private val _audio = MutableSharedFlow<AudioPacket>(extraBufferCapacity = 256, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val audio: SharedFlow<AudioPacket> = _audio.asSharedFlow()

    private val _aac = MutableStateFlow<AacFormat?>(null)
    val aac: StateFlow<AacFormat?> = _aac.asStateFlow()

    private val photoChunks = ByteRun()
    private val _photos = MutableSharedFlow<ByteArray>(extraBufferCapacity = 4)
    val photos: SharedFlow<ByteArray> = _photos.asSharedFlow()

    private val _stats = MutableStateFlow(StreamStats())
    val stats: StateFlow<StreamStats> = _stats.asStateFlow()

    // Everything that is not a media chunk, for LiveStream to read.
    private val _control = MutableSharedFlow<DataXMessage>(extraBufferCapacity = 64)
    val control: SharedFlow<DataXMessage> = _control.asSharedFlow()

    /** When the latest frame arrived, by the wall clock; 0 before the first. */
    @Volatile
    var lastFrameAt = 0L
        private set

    private var seq = 0L
    private var windowStart = 0L
    private var windowBytes = 0L

    // Phone clock minus the glasses' pts at the first frame, both in microseconds.
    private var clockOffset: Long? = null
    private var lastArrival = 0L
    private var fpsStart = 0L
    private var fpsCount = 0
    private var gapMax = 0L

    fun reset() {
        frame.reset()
        audioChunks.reset()
        photoChunks.reset()
        _aac.value = null
        lastFrameAt = 0
        clockOffset = null
        lastArrival = 0
        fpsStart = 0
        fpsCount = 0
        gapMax = 0
        _codecConfig.value = null
        codec = VideoCodec.HEVC
        _videoCodec.value = null
        _stats.value = StreamStats()
    }

    private fun noteCodec(data: ByteArray) {
        if (_videoCodec.value != null) return
        detectVideoCodec(data)?.let {
            codec = it
            _videoCodec.value = it
        }
    }

    override suspend fun respond(message: DataXMessage, connection: DataXConnection) {
        val payload = message.payload
        when (message.info.messageType) {
            StreamType.VIDEO_CAST_BUFFER -> chunk(payload)
            StreamType.VIDEO_CAST_BUFFER_END -> {
                chunk(payload)
                finishFrame()
            }
            StreamType.CODEC_CONFIGURATION_UPDATE_REQUEST -> {
                val f = Wire.parse(payload)
                val config = f.bytes(3)
                val type = f.varint(2)
                // Field 2 says which; failing that, video parameter sets are Annex-B and an AudioSpecificConfig is not.
                if (type == CodecType.VIDEO || (type != CodecType.AUDIO && annexBUnits(config).isNotEmpty())) {
                    _codecConfig.value = config
                    noteCodec(config)
                } else {
                    aacFormatOf(config)?.let { _aac.value = it }
                }
                _control.emit(message)
            }
            StreamType.AUDIO_CAST_BUFFER -> audioChunks.write(payload)
            StreamType.AUDIO_CAST_BUFFER_END -> {
                audioChunks.write(payload)
                val whole = audioChunks.toByteArray()
                audioChunks.reset()
                if (whole.size > 8) {
                    val pts = whole.longLe(0)
                    // Some glasses never send an AudioSpecificConfig: the format asked for stands in until one comes.
                    if (_aac.value == null) _aac.value = aacFormatFor(LIVE_AUDIO)
                    _audio.tryEmit(AudioPacket(pts, whole.copyOfRange(8, whole.size)))
                }
            }
            StreamType.PHOTO_CAST_BUFFER -> photoChunks.write(payload)
            StreamType.PHOTO_CAST_BUFFER_END -> {
                photoChunks.write(payload)
                val whole = photoChunks.toByteArray()
                photoChunks.reset()
                // A bare HEIC has ftyp at byte 4; anything else has an 8-byte pts in front.
                val bare = whole.size > 12 && whole.decodeToString(4, 8) == "ftyp"
                _photos.tryEmit(if (bare || whole.size <= 16) whole else whole.copyOfRange(8, whole.size))
            }
            else -> _control.emit(message)
        }
    }

    private fun chunk(payload: ByteArray) {
        frame.write(payload)
        val now = currentTimeMillis()
        if (now - windowStart >= 1000) {
            _stats.update { it.copy(bytesPerSecond = windowBytes * 1000 / maxOf(1, now - windowStart)) }
            windowStart = now
            windowBytes = 0
        }
        windowBytes += payload.size
    }

    private fun finishFrame() {
        val whole = frame.toByteArray()
        frame.reset()
        if (whole.size <= 8) return
        val pts = whole.longLe(0)
        val data = whole.copyOfRange(8, whole.size)
        lastFrameAt = currentTimeMillis()

        val now = elapsedClockNs() / 1000
        val offset = clockOffset ?: (now - pts).also { clockOffset = it }
        if (lastArrival > 0) gapMax = maxOf(gapMax, now - lastArrival)
        lastArrival = now
        fpsCount++
        var fps = -1
        var gap = -1L
        if (now - fpsStart >= 1_000_000) {
            fps = (fpsCount * 1_000_000L / maxOf(1, now - fpsStart)).toInt()
            gap = gapMax / 1000
            fpsStart = now
            fpsCount = 0
            gapMax = 0
        }
        _stats.update {
            it.copy(
                frames = it.frames + 1,
                bytes = it.bytes + whole.size,
                delayMs = (now - pts - offset) / 1000,
                fps = if (fps >= 0) fps else it.fps,
                maxGapMs = if (gap >= 0) gap else it.maxGapMs,
            )
        }
        noteCodec(data)
        _frames.tryEmit(VideoFrame(seq++, pts, data, codec = codec))
    }
}

/**
 * Asks the glasses for their camera over svc51350, the way the Meta app's media stream client does:
 * start the glasses-side app on svc28, then SessionSettings, ConfigureVideoStreamRequest and a
 * ControlStreamRequest START on one channel. Every step and every answer goes to [notes].
 *
 * Over Wi-Fi the same messages run on a second session, on the phone's Wi-Fi Direct group, the glasses' own
 * network, or a shared Wi-Fi network; Bluetooth is paused until the stream stops. Each phone brings the network up
 * its own way.
 */
abstract class LiveStream(
    protected val connection: GlassesConnection,
    val receiver: StreamReceiver,
    private val store: IdentityStore,
    private val hosts: SessionHostFactory,
    private val meter: LinkMeter,
    val outputs: LiveOutputs,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running.asStateFlow()

    /** The Live or [overWifi] has the glasses on Wi-Fi; another session would end it. */
    val usingWifi: Boolean get() = _running.value || lent || wifi != null

    private val _notes = MutableSharedFlow<String>(extraBufferCapacity = 64)
    val notes: SharedFlow<String> = _notes.asSharedFlow()

    /** The size the decoder says the frames are. */
    val decodedSize = MutableStateFlow<VideoSize?>(null)

    /** Frames not shown because one before them was lost, counted by the decoder's feeder. */
    val skipped = MutableStateFlow(0)

    /** Frames the decoder put on screen in the last second. */
    val shownFps = MutableStateFlow(0)

    /** How long the latest frame waited between arriving and going into the decoder. */
    val waitMs = MutableStateFlow(0L)

    /** Bumped at every start and size change, so the decoder is rebuilt for the size asked for. */
    private val _generation = MutableStateFlow(0)
    val generation: StateFlow<Int> = _generation.asStateFlow()

    private val _status = MutableStateFlow(LiveStatus())
    val status: StateFlow<LiveStatus> = _status.asStateFlow()

    /** When the first frame of this Live came, by the wall clock; 0 before. Restarts do not reset it. */
    private val _since = MutableStateFlow(0L)
    val since: StateFlow<Long> = _since.asStateFlow()

    /** The glasses' device state while streaming: Bluetooth's at the start, then what they push over Wi-Fi. */
    private val _device = MutableStateFlow<DeviceState?>(null)
    val device: StateFlow<DeviceState?> = _device.asStateFlow()

    /** What the stream is asked to be right now, and whether Visor picks it. */
    private val _rung = MutableStateFlow<Rung?>(null)
    val rung: StateFlow<Rung?> = _rung.asStateFlow()
    private val _auto = MutableStateFlow(true)
    val auto: StateFlow<Boolean> = _auto.asStateFlow()

    private val pilot = QualityPilot()

    /** Without sound: a call had the glasses' microphones when it started. */
    private val _silent = MutableStateFlow(false)
    val silent: StateFlow<Boolean> = _silent.asStateFlow()

    /** Heat and battery as the stream itself reports them, for when svc28 says nothing over Wi-Fi. */
    private val _health = MutableStateFlow(StreamHealth())
    val health: StateFlow<StreamHealth> = _health.asStateFlow()

    /** The Wi-Fi session while the Live runs on one: the assistant moves onto it, since Bluetooth is paused. */
    private val _wifiSession = MutableStateFlow<DataXConnection?>(null)
    val wifiSession: StateFlow<DataXConnection?> = _wifiSession.asStateFlow()

    // What the glasses send on the Wi-Fi session, for work run there with overWifi.
    private val _wifiData = MutableSharedFlow<ServiceData>(extraBufferCapacity = 256)
    val wifiData: SharedFlow<ServiceData> = _wifiData.asSharedFlow()

    // The DataX error statuses the glasses answer on the Wi-Fi session.
    private val _wifiErrors = MutableSharedFlow<DataXError>(extraBufferCapacity = 16)
    val wifiErrors: SharedFlow<DataXError> = _wifiErrors.asSharedFlow()

    /** The Wi-Fi session's link dropped, or the glasses stopped answering on it. */
    private val _wifiLost = MutableStateFlow(false)
    val wifiLost: StateFlow<Boolean> = _wifiLost.asStateFlow()

    /** The picture now as a JPEG, decoded from the replay ring; null when no Live runs. */
    suspend fun frameNow(): ByteArray? = if (_running.value) outputs.replay.lastPicture()?.let { jpeg(it) } else null

    // The glasses' own ceiling, from their SupportedConfiguration: 0 LOW, 1 MEDIUM, 2 HIGH.
    @Volatile
    private var supported: Int? = null

    @Volatile
    var requested: StreamQuality = StreamQuality.LOW
        private set

    private val answers = HashMap<Long, CompletableDeferred<StreamAnswer>>()
    private val answersLock = Monitor()
    private var startAnswer: CompletableDeferred<Long>? = null
    private var hosted: SoftApAsk? = null

    // The network the glasses are on now, for the leave and for a start that asks for the same again.
    protected var onGlassesNetwork = false
    protected var onLanNetwork = false
    protected var activeWifi = LiveWifi.DIRECT
    protected var activeSsid = ""
    // Restarts of this stream on the phone's group or LAN: two make the glasses' own network worth a try.
    private var groupStalls = 0
    private val _suggestGlassesHost = MutableStateFlow(false)
    val suggestGlassesHost: StateFlow<Boolean> = _suggestGlassesHost.asStateFlow()
    private val nonce = SharedCounter(0)
    private var job: Job? = null
    private val restartLock = Mutex()
    // Held by one overWifi at a time.
    private val lentLock = Monitor()
    @Volatile
    private var lent = false
    private var lastConfig: VideoConfig? = null
    private var keyframeAskedAt = 0L

    private data class Params(
        val app: GlassesApp,
        val session: SessionApp,
        val quality: StreamQuality,
        val bitrate: Int,
        val frameRate: Int,
        val overWifi: Boolean,
        val groupBand: Int,
        val auto: Boolean = false,
        val liveAi: Boolean = false,
        val wifi: LiveWifi = LiveWifi.DIRECT,
        val wifiSsid: String = "",
        val wifiPassword: String = "",
        val wifiOpen: Boolean = false,
    )

    // What the user asked for, kept so the watchdog can start the same stream again.
    private var params: Params? = null

    @Volatile
    private var wanted = false
    private var watchdog: Job? = null
    private var startedAt = 0L

    private var stopping: Job? = null

    @Volatile
    private var tearingDown = false

    // The Wi-Fi keepalive: the phone is otherwise silent once the stream runs.
    private var keepalive: Job? = null

    @Volatile
    private var keepaliveAnsweredAt = 0L

    // When the Wi-Fi session last produced a DataX message of any service.
    @Volatile
    private var messageAt = 0L

    // A restart that has not brought video back yet, and how many were tried in a row.
    @Volatile
    private var recovering = false
    private var attempts = 0

    // Why the glasses ended the stream, until the watchdog ends the Live over it.
    @Volatile
    private var endedBy: LiveProblem? = null

    // When START last went out. A restart is judged from here: rejoining Wi-Fi alone can take half a minute.
    @Volatile
    private var commandedAt = 0L

    // When the glasses closed their side of Live AI's stream. The session's own end comes seconds later, on svc15.
    @Volatile
    private var closedAt = 0L
    // A last frame can still be on its way; more than that is the stream going on.
    private val closedByGlasses: Boolean
        get() = params?.liveAi == true && closedAt > startedAt && receiver.lastFrameAt < closedAt + 1_000

    // When the glasses paused Live AI and their camera with it, as for a call; 0 while it goes on. They start it again
    // themselves, and a camera started meanwhile collides with that.
    @Volatile
    private var heldAt = 0L
    @Volatile
    private var resumedAt = 0L

    // The Wi-Fi session while the stream runs on one, with what it took to bring it up.
    @Volatile
    private var wifi: SessionHost? = null
    @Volatile
    private var wifiReady = false
    private var wifiEvents: Job? = null
    protected var groupBand = BAND_AUTO

    // Services heard on this Wi-Fi session outside the known ones, logged once each.
    private val heard = HashSet<Int>()
    private val heardLock = Monitor()

    init {
        scope.launch { receiver.control.collect(::onControl) }
        scope.launch { receiver.frames.collect(outputs::onVideo) }
        scope.launch { receiver.codecConfig.collect { if (it != null) outputs.onConfig(it) } }
        scope.launch { receiver.videoCodec.filterNotNull().collect { say("Video codec: ${it.label}") } }
        scope.launch { receiver.audio.collect(outputs::onAudio) }
        scope.launch { receiver.aac.collect { if (it != null) outputs.onAudioFormat(it) } }
        scope.launch {
            connection.serviceData.collect { data ->
                runCatching<Unit> {
                    when {
                        data.serviceId == SVC_STATUS && data.messageType == SnApp.MT_START_APP_RESPONSE -> startAnswer?.complete(Wire.parse(data.payload).varint(1))
                        data.serviceId == SVC_ATC && data.messageType == MT_SOFT_AP_INFO -> hosted?.let { ask ->
                            ask.answer.complete(parseSoftApInfo(data.payload, ask.ssid, ask.password))
                        }
                    }
                }.onFailure { say("Could not read svc${data.serviceId} type ${data.messageType}: ${it.message}") }
            }
        }
        scope.launch {
            connection.warnings.collect { if ("service $SVC_MEDIA_STREAMING_CONTROL" in it || "service $SVC_STATUS " in it) say("Glasses: $it") }
        }
    }

    /** The Live view's start: over Wi-Fi, automatic quality unless the settings fix one. */
    fun start(settings: LiveSettings) {
        val top = LADDER.first()
        start(
            GlassesApp.LIVE_STREAMING, SessionApp.FAIR_DEMO,
            if (settings.manual) settings.quality else top.quality,
            if (settings.manual) settings.bitrate else top.bitrate,
            if (settings.manual) settings.frameRate else top.frameRate,
            overWifi = true, groupBand = BAND_2GHZ, auto = !settings.manual,
            wifi = settings.wifi,
            wifiSsid = settings.wifiSsid,
            wifiPassword = settings.wifiPassword,
            wifiOpen = settings.wifiOpen,
        )
    }

    /**
     * The camera for a Live AI session, as the Meta app opens it: the glasses' MMAI_LIVE app over the Bluetooth
     * session, 432x576, every frame a keyframe, OCR allowed, no audio (that is on svc15). The Meta app asks for 2 fps
     * and 250 kbit/s. A live model takes one frame a second at most, and the rest only crowds the microphone's sound on
     * the same link (#262), so this asks for half, and for the Meta app's when the glasses refuse.
     */
    fun startLiveAi() {
        liveAiWants = true
        if (job?.isActive == true || _running.value || lent) return
        start(
            GlassesApp.MMAI_LIVE, SessionApp.MMAI_LIVE, StreamQuality.LIVE_AI, 125_000, 1,
            overWifi = false, liveAi = true,
        )
    }

    /** Live AI needs its camera no more. Only a stream it opened is its to stop. */
    fun stopLiveAi() {
        liveAiWants = false
        if (forLiveAi) stop()
    }

    /** The glasses paused Live AI, or go on with it. Only its own camera waits. */
    fun holdLiveAi(on: Boolean) {
        if (!forLiveAi || on == heldAt > 0) return
        val now = currentTimeMillis()
        if (on) {
            heldAt = now
            if (_status.value.phase == LivePhase.RUNNING) _status.value = LiveStatus(LivePhase.CAMERA)
        } else {
            heldAt = 0
            closedAt = 0
            resumedAt = now
        }
    }

    // Live AI sees with whatever stream runs. When that one ends, it gets its own.
    @Volatile
    private var liveAiWants = false

    /** Whether the stream running or starting now is Live AI's, and not the Live view's. */
    val forLiveAi: Boolean get() = wanted && params?.liveAi == true

    fun start(
        app: GlassesApp,
        session: SessionApp,
        quality: StreamQuality,
        bitrate: Int,
        frameRate: Int,
        overWifi: Boolean,
        groupBand: Int = BAND_2GHZ,
        auto: Boolean = false,
        liveAi: Boolean = false,
        wifi: LiveWifi = LiveWifi.DIRECT,
        wifiSsid: String = "",
        wifiPassword: String = "",
        wifiOpen: Boolean = false,
    ) {
        if (job?.isActive == true) return
        if (lent) {
            _status.value = LiveStatus(LivePhase.FAILED, LiveProblem.WIFI_BUSY)
            return
        }
        val p = Params(app, session, quality, bitrate, frameRate, overWifi, groupBand, auto, liveAi, wifi, wifiSsid, wifiPassword, wifiOpen)
        params = p
        groupStalls = 0
        _suggestGlassesHost.value = false
        _auto.value = auto
        pilot.reset(currentTimeMillis())
        _rung.value = Rung(quality, bitrate, frameRate)
        _device.value = connection.state.value.device
        _health.value = StreamHealth()
        _silent.value = false
        _status.value = LiveStatus(LivePhase.WIFI)
        _since.value = 0
        supported = null
        outputs.onStreamStarted()
        wanted = true
        // Before the run: a run that fails at once cancels this watchdog, not the last one.
        watchdog?.cancel()
        recovering = false
        attempts = 0
        endedBy = null
        heldAt = 0
        resumedAt = 0
        startedAt = currentTimeMillis()
        watchdog = scope.launch { watch() }
        // The last Live may still be letting go of the Wi-Fi.
        val before = stopping
        job = scope.launch {
            before?.join()
            run(p)
        }
    }

    private suspend fun run(p: Params) {
        startedAt = currentTimeMillis()
        val reuse = p.overWifi && wifi != null && !_wifiLost.value && holds(p.wifi, p.groupBand, p.wifiSsid)
        if (!reuse && wifi != null) tearDownWifi()
        if (!reuse && connection.state.value.link != LinkState.READY) {
            say("Not connected.")
            fail(LiveProblem.NOT_CONNECTED)
            return
        }
        // Charging folded means docked in the case, and there the glasses keep the camera off. Open, it is a cable.
        if (!reuse && inCase()) {
            say("Charging in the case: the glasses keep the camera off there.")
            fail(LiveProblem.IN_CASE)
            return
        }
        _running.value = true
        receiver.reset()
        decodedSize.value = null
        requested = _rung.value?.quality ?: p.quality
        skipped.value = 0
        _generation.value += 1
        _wifiLost.value = false

        if (reuse) {
            say("Still on Wi-Fi from the last stream")
        } else if (p.overWifi) {
            val up = when (p.wifi) {
                LiveWifi.DIRECT -> bringUpWifi(p.groupBand, live = true)
                LiveWifi.GLASSES -> bringUpGlassesNetwork()
                LiveWifi.NETWORK -> bringUpLanNetwork(p.wifiSsid.trim(), p.wifiPassword, p.wifiOpen)
            }
            if (!up) {
                finish()
                return
            }
        }
        // A Wi-Fi session has not subscribed to anything yet; the Meta app does this before it starts an app.
        wifi?.submit { subscribeOn(it, null) }
        phase(LivePhase.CAMERA)

        say("Starting ${p.app.label} (app ${p.app.id}) on the glasses")
        val started = CompletableDeferred<Long>().also { startAnswer = it }
        send { it.sendOnService(SVC_STATUS, SnApp.MT_START_APP, SnApp.app(p.app.id.toLong())) }
        val code = withTimeoutOrNull(APP_START_MS) { started.await() }
        say(if (code == null) "No answer from the app manager in ${APP_START_MS / 1000} s, going on" else "App manager: ${SnApp.words(code)}")

        say("Session settings: ${p.session.label}")
        send { it.sendOnService(SVC_MEDIA_STREAMING_CONTROL, StreamType.SESSION_SETTINGS, sessionSettings(p.session.id, 30, 600, bypassDonCheck = true, allowOcr = p.liveAi)) }

        // A restart asks for what the pilot had reached, not what the stream began with.
        val r = _rung.value ?: Rung(p.quality, p.bitrate, p.frameRate)
        var configured = configure(r, if (p.liveAi) 0 else 1)
        say("Configure video ${r.words}: ${configured.words()}")
        if (p.liveAi && r.frameRate == 1 && configured != null && configured.code != 0L) {
            val next = Rung(p.quality, 250_000, 2)
            _rung.value = next
            configured = configure(next, 0)
            say("Configure video ${next.words}: ${configured.words()}")
        }
        // Too much for these glasses: the pilot walks down until they take one.
        while (p.auto && configured != null && configured.code != 0L) {
            val next = pilot.refused(currentTimeMillis()) ?: break
            _rung.value = next
            requested = next.quality
            configured = configure(next)
            say("Configure video ${next.words}: ${configured.words()}")
        }

        // The glasses' microphones, as the Meta app asks for them: 48 kHz stereo AAC-LC. Live AI hears on svc15 instead.
        // While a call has them, a stream that asks for them brings no picture either (#275).
        _silent.value = !p.liveAi && micTaken()
        if (_silent.value) say("A call has the microphone: going on without sound")
        val sound = !p.liveAi && !_silent.value
        val audio = ask(StreamType.CONFIGURE_AUDIO_STREAM_REQUEST) { configureAudio(it, LIVE_AUDIO, enabled = sound) }
        say("Configure audio ${if (sound) "48 kHz stereo AAC" else "off"}: ${audio.words()}")

        val control = ask(StreamType.CONTROL_STREAM_REQUEST) { controlStream(it, StreamAction.START) }
        commandedAt = currentTimeMillis()
        say("Start: ${control.words()}")
    }

    /**
     * Starts the same stream again when video stops for 4 s or the Wi-Fi link drops, but only after
     * it had worked: a stream that never produced a frame stops with [LiveProblem.NO_VIDEO].
     */
    private suspend fun watch() {
        var tick = 0
        while (wanted) {
            delay(1_000)
            endedBy?.let { return end(failed(it)) }
            if (++tick % 2 == 0) {
                val s = receiver.stats.value
                trace(
                    "frames=${s.frames} fps=${s.fps} kbit/s=${s.bytesPerSecond * 8 / 1000} delay=${s.delayMs} gap=${s.maxGapMs} " +
                        "shown=${shownFps.value} skipped=${skipped.value} wait=${waitMs.value} rx=${(currentTimeMillis() - meter.lastRxAt)}ms ago",
                )
            }
            val now = currentTimeMillis()
            val last = receiver.lastFrameAt
            if (heldAt > 0) {
                // The last pictures can still be on their way; later ones are the camera going on.
                if (last <= heldAt + 2_000) continue
                holdLiveAi(false)
            }
            if (last > startedAt && last > resumedAt && _status.value.phase != LivePhase.RUNNING && now - last < 2_000) {
                _status.value = LiveStatus(LivePhase.RUNNING)
                if (_since.value == 0L) _since.value = now
            }
            if (params?.auto == true && _status.value.phase == LivePhase.RUNNING && job?.isActive != true) steer(now)
            if (!wanted || job?.isActive == true) continue
            if (last < resumedAt && now - resumedAt < LIVE_AI_RESUME_MS) continue
            if (last > startedAt) {
                recovering = false
                attempts = 0
            }
            if (!recovering && last <= startedAt && commandedAt > startedAt && now - maxOf(commandedAt, resumedAt) > NO_VIDEO_MS) {
                say("No video ${NO_VIDEO_MS / 1000} s after the start")
                return end(failed(LiveProblem.NO_VIDEO))
            }
            // A camera started while they end the session collides with it. One that goes on gets its camera back.
            if (closedByGlasses && now - closedAt < LIVE_AI_END_MS) continue
            val why = when {
                _wifiLost.value -> "the Wi-Fi link dropped"
                last > startedAt && now - last > 4_000 -> "no video for ${(now - last) / 1000} s"
                recovering && commandedAt > startedAt && now - commandedAt > NO_VIDEO_MS -> "the restart brought no video"
                recovering && commandedAt < startedAt -> "the restart did not get the stream going"
                else -> null
            } ?: continue
            say("Stalled: $why. ${stallWords(now)}")
            if (++attempts > MAX_RESTARTS) {
                say("Giving up after $MAX_RESTARTS restarts")
                return end(failed(LiveProblem.GAVE_UP))
            }
            if (params?.let { it.overWifi && it.wifi != LiveWifi.GLASSES } == true && ++groupStalls >= 2) _suggestGlassesHost.value = true
            say("Restarting the stream (attempt $attempts)")
            _status.value = LiveStatus(LivePhase.RESTARTING)
            recovering = true
            restart()
        }
    }

    /** One second of the pilot: a new rung goes to the glasses as a configure, as the Meta app changes bitrate. */
    private fun steer(now: Long) {
        val holdSize = outputs.holdsSize
        val next = pilot.step(now, receiver.stats.value, _device.value?.thermal?.health ?: _health.value.thermal, supported, holdSize) ?: return
        val before = _rung.value
        _rung.value = next
        if (before?.quality != next.quality) {
            requested = next.quality
            _generation.value += 1
        }
        scope.launch {
            // A stall can tear the session down first; the restart asks for the new rung itself.
            if (noSession) return@launch
            val answer = configure(next)
            say("Quality to ${next.words}: ${answer.words()}")
        }
    }

    private val Rung.words: String get() = "${quality.label}, ${bitrate / 1000} kbit/s, $frameRate fps"

    private suspend fun configure(r: Rung, iFrameInterval: Int = 1): StreamAnswer? {
        val config = VideoConfig(width = r.quality.width, height = r.quality.height, bitrate = r.bitrate, frameRate = r.frameRate, iFrameInterval = iFrameInterval)
        lastConfig = config
        return ask(StreamType.CONFIGURE_VIDEO_STREAM_REQUEST) { configureVideo(it, config) }
    }

    protected fun fail(problem: LiveProblem) {
        // A start that fails outside a restart is not retried.
        if (_status.value.phase != LivePhase.RESTARTING) watchdog?.cancel()
        _status.value = failed(problem)
    }

    // Whatever broke, glasses put in the case while it was starting will not go on.
    private fun failed(problem: LiveProblem) = LiveStatus(LivePhase.FAILED, if (inCase() && !problem.byGlasses) LiveProblem.IN_CASE else problem)

    protected fun phase(p: LivePhase) {
        if (_status.value.phase != LivePhase.RESTARTING) _status.value = LiveStatus(p)
    }

    protected fun failUnlessRestarting(problem: LiveProblem) {
        if (_status.value.phase != LivePhase.RESTARTING) fail(problem)
    }

    private fun inCase() = connection.state.value.device?.let { it.battery?.charging == true && it.hinge != "OPEN" } == true

    // A Wi-Fi stream between sessions: its stream went with the old one, and Bluetooth has none (it answers 0xc001).
    private val noSession: Boolean get() = params?.overWifi == true && wifi == null

    /** Which layer went quiet: the link, the DataX messages on it, or only the video. */
    private fun stallWords(now: Long): String {
        if (params?.overWifi != true) return ""
        fun ago(t: Long) = if (t == 0L) "never" else "${(now - t) / 1000} s ago"
        return "Last bytes on the Wi-Fi link ${ago(meter.lastRxAt)}, last message ${ago(messageAt)}, " +
            "last keepalive answer ${ago(keepaliveAnsweredAt)}, last frame ${ago(receiver.lastFrameAt)}"
    }

    private suspend fun restart() {
        restartLock.withLock {
            val p = params ?: return
            job?.cancelAndJoin()
            tearDownWifi()
            if (connection.state.value.link != LinkState.READY) {
                withTimeoutOrNull(30_000) { connection.state.first { it.link == LinkState.READY } }
                    ?: return say("Bluetooth did not come back; trying again shortly")
            }
            if (!wanted) return
            job = scope.launch { run(p) }
        }
    }

    fun stop() {
        liveAiWants = false
        end(LiveStatus())
    }

    /** Stops the Live and leaves it at [status]. */
    private fun end(status: LiveStatus) {
        // Once is enough: a second call while the first tears down, or after, does nothing.
        if (!wanted && (stopping?.isActive == true || !_running.value)) return
        wanted = false
        watchdog?.cancel()
        _status.value = status
        outputs.onStreamEnded()
        val last = job
        val before = stopping
        stopping = scope.launch {
            last?.cancelAndJoin()
            before?.join()
            if (!closedByGlasses && (wifi != null || (!noSession && connection.state.value.link == LinkState.READY))) {
                val answer = ask(StreamType.CONTROL_STREAM_REQUEST) { controlStream(it, StreamAction.STOP) }
                say("Stop: ${answer.words()}")
            }
            finish()
            // Not after a failure, which would only come again.
            if (status.problem == null && liveAiWants) scope.launch {
                // After a Live over Wi-Fi the Bluetooth session takes a moment to be back.
                withTimeoutOrNull(30_000) { connection.state.first { it.link == LinkState.READY } } ?: return@launch
                if (liveAiWants) startLiveAi()
            }
        }
    }

    /** The Live view was left: the stream stops, but Live AI keeps its camera. */
    fun leave() {
        if (!forLiveAi || _status.value.phase == LivePhase.FAILED) end(LiveStatus())
    }

    /** Wi-Fi goes at once, so the Bluetooth session is back as soon as the Live ends. */
    private suspend fun finish() {
        tearDownWifi()
        _running.value = false
        val stats = receiver.stats.value
        say("Stopped after ${stats.frames} frames, ${sizeWords(stats.bytes)}")
    }

    /** Put the glasses on this phone's Wi-Fi Direct group and open a session there. False if it did not work; only [live] sets the status. */
    protected abstract suspend fun bringUpWifi(band: Int, live: Boolean): Boolean

    /** The glasses host the network and the phone joins it. False if it did not work. */
    protected abstract suspend fun bringUpGlassesNetwork(): Boolean

    /** Put the glasses on a regular Wi-Fi network and open a session to their address there. False if it did not work. */
    protected abstract suspend fun bringUpLanNetwork(configuredSsid: String, configuredPassword: String, open: Boolean): Boolean

    /** Whether the network up now is what a start with [wifi], [band] and [ssid] asks for. */
    protected open fun holds(wifi: LiveWifi, band: Int, ssid: String): Boolean = activeWifi == wifi && when (wifi) {
        LiveWifi.DIRECT -> groupBand == band
        LiveWifi.GLASSES -> true
        LiveWifi.NETWORK -> activeSsid.isNotEmpty() && (ssid.isBlank() || activeSsid == ssid.trim())
    }

    /** Lets go of the phone's side of the network, once the Wi-Fi session is closed and before Bluetooth comes back. */
    protected abstract suspend fun letGo()

    /** What the session over Wi-Fi tells the glasses as it closes, so the next join finds their Wi-Fi free; null for none. */
    protected open val farewell: Int? get() = if (onGlassesNetwork) MT_DESTROY_SOFT_AP else MT_LEAVE_ACCESS_POINT

    /** Whether a call has the glasses' microphones now. */
    protected abstract suspend fun micTaken(): Boolean

    /** The picture of [replay] as a JPEG. */
    protected abstract suspend fun jpeg(replay: Replay): ByteArray?

    /** A line for the phone's own log, every 2 s while the stream runs. */
    protected open fun trace(line: String) = Unit

    /** The glasses connected now and their key, or null once the reason is shown. */
    protected suspend fun keyed(live: Boolean): Pair<GlassesTarget, IdentityBundle>? {
        val target = connection.state.value.target
        if (target == null) {
            if (live) fail(LiveProblem.NOT_CONNECTED)
            return null
        }
        val bundle = withContext(Dispatchers.IO) { store.load(target.serial) }
        if (bundle == null) {
            say("These glasses have no key on this phone")
            if (live) fail(LiveProblem.NO_KEY)
            return null
        }
        return target to bundle
    }

    /** Asks the glasses over Bluetooth to host [ssid]; their answer, or null when none came in 30 s. */
    protected suspend fun askToHost(ssid: String, password: String, country: String): SoftApInfo? {
        val answer = CompletableDeferred<SoftApInfo>().also { hosted = SoftApAsk(it, ssid, password) }
        try {
            connection.submit { createSoftAp(it, ssid, password, country) }
            say("Asking the glasses to host a network")
            return withTimeoutOrNull(30_000) { answer.await() }
        } finally {
            hosted = null
        }
    }

    /** The stream that runs on the phone's group or a Wi-Fi network goes on over the glasses' own network instead. */
    fun useGlassesHost() {
        val p = params ?: return
        if (!p.overWifi || p.wifi == LiveWifi.GLASSES) return
        params = p.copy(wifi = LiveWifi.GLASSES)
        _suggestGlassesHost.value = false
        say("Switching to the glasses' own network")
        if (wanted) scope.launch {
            _status.value = LiveStatus(LivePhase.RESTARTING)
            restart()
        }
    }

    /** A session with the glasses at [address]:[port] over Wi-Fi, its socket from [sockets] when given; [refused] is what a Live says when none opens. */
    protected suspend fun openWifiSession(
        target: GlassesTarget,
        bundle: IdentityBundle,
        address: String,
        port: Int,
        sockets: SocketFactory? = null,
        live: Boolean,
        refused: LiveProblem = LiveProblem.SESSION_FAILED,
    ): Boolean {
        heardLock.locked { heard.clear() }
        val host = hosts.create(GlassesTarget(GlassesLink.Wifi(address, port, sockets), target.serial), bundle)
        val ready = CompletableDeferred<Boolean>()
        // Connect first and let go of Bluetooth after: the window to connect is short.
        host.start(scope)
        wifiEvents = scope.launch {
            host.events.collect { event ->
                when (event) {
                    is LinkStateChanged -> when (event.state) {
                        LinkState.READY -> ready.complete(true)
                        LinkState.LOST, LinkState.DISCONNECTED -> if (!tearingDown) {
                            if (ready.isCompleted) {
                                say("The Wi-Fi link dropped" + if (event.reason.isNotBlank()) ": ${event.reason}" else "")
                                _wifiLost.value = true
                            } else if (event.reason.isNotBlank()) {
                                say("Wi-Fi connect: ${event.reason}")
                            }
                        }
                        else -> Unit
                    }
                    is ServiceData -> {
                        messageAt = currentTimeMillis()
                        _wifiData.tryEmit(event)
                        onWifiMessage(event)
                    }
                    is ProtocolError -> say("Wi-Fi: ${event.detail}")
                    is DataXError -> _wifiErrors.tryEmit(event)
                    else -> Unit
                }
            }
        }
        wifi = host
        wifiReady = false
        connection.pause(if (live) "Paused while the live view runs over Wi-Fi" else "Paused while a transfer runs over Wi-Fi")
        return if (withTimeoutOrNull(45_000) { ready.await() } != true) {
            say("The glasses did not open a session over Wi-Fi")
            if (live) failUnlessRestarting(refused)
            false
        } else {
            wifiReady = true
            say("Connected over Wi-Fi")
            keepalive = scope.launch { keepAlive(host) }
            host.submit { _wifiSession.value = it }
            true
        }
    }

    private fun onWifiMessage(event: ServiceData) {
        when {
            event.serviceId == SVC_MEDIA_STREAMING_CONTROL -> Unit
            event.serviceId == SVC_PEER_BUILD_INFO && event.messageType == MT_PEER_DEVICE_INFO ->
                keepaliveAnsweredAt = currentTimeMillis()
            event.serviceId == SVC_STATUS && event.messageType == SnApp.MT_START_APP_RESPONSE ->
                startAnswer?.complete(Wire.parse(event.payload).varint(1))
            event.serviceId == SVC_STATUS && isDeviceStateType(event.messageType) -> runCatching {
                val display = isDisplayBuild(connection.state.value.info?.build)
                _device.update { decodeDeviceStatePush(event.messageType, event.payload, display, it ?: DeviceState()) }
            }
            // Airship, whose receiver reports for itself; everything else goes in the log, once per service.
            event.serviceId == SVC_STATUS || event.serviceId == SVC_AIRSHIP -> Unit
            // The Display's screencast, which reads its own.
            event.serviceId == SVC_HN_SCREENCAST || event.serviceId == SVC_HN_SCREENCAST_MANAGER -> Unit
            else -> if (heardLock.locked { heard.add(event.serviceId) }) {
                say(
                    "Wi-Fi: service ${event.serviceId} type ${event.messageType}, ${event.payload.size} bytes " +
                        event.payload.toHexString(0, minOf(16, event.payload.size)),
                )
            }
        }
    }

    /**
     * Every 2 s, the empty svc100 announce the glasses always answer with their device info. It keeps
     * traffic flowing from the phone, and an answer missing for 8 s means the session is dead.
     */
    private suspend fun keepAlive(host: SessionHost) {
        keepaliveAnsweredAt = 0
        val since = currentTimeMillis()
        var told = false
        while (wifi === host) {
            host.submit { it.sendOnService(SVC_PEER_BUILD_INFO, MT_PEER_GET_INFO, ByteArray(0)) }
            delay(2_000)
            val answered = keepaliveAnsweredAt
            val now = currentTimeMillis()
            when {
                // Only an answer that stops counts; a session that never answered may simply not host svc100.
                answered > 0 && now - answered > 8_000 && !_wifiLost.value && wifi === host -> {
                    say("The glasses stopped answering over Wi-Fi (${(now - answered) / 1000} s)")
                    _wifiLost.value = true
                }
                answered == 0L && now - since > 8_000 && !told -> {
                    say("svc100 does not answer over Wi-Fi; the keepalive only sends")
                    told = true
                }
            }
        }
    }

    // Not cancellable: stopped halfway, it would leave Bluetooth paused.
    private suspend fun tearDownWifi() = withContext(NonCancellable) {
        keepalive?.cancel()
        keepalive = null
        tearingDown = true
        val hadSession = wifiReady
        wifiReady = false
        _wifiSession.value = null
        val host = wifi
        wifi = null
        var sentLeave = false
        if (host != null) {
            // Leave the network, or close their own, so the next join finds their Wi-Fi free.
            val leave = farewell
            if (hadSession && !_wifiLost.value && leave != null) {
                host.submit { runCatching { it.sendOnService(SVC_ATC, leave, ByteArray(0)) } }
                sentLeave = true
                delay(300)
            }
            host.stop()
            wifiEvents?.cancel()
            wifiEvents = null
        }
        letGo()
        if (host != null) {
            connection.resume()
            say("Back on Bluetooth")
        }
        // Over Wi-Fi they may not have heard it; ask over Bluetooth so they do not stay stuck on the AP.
        when {
            onGlassesNetwork -> connection.submit { runCatching { it.sendOnService(SVC_ATC, MT_DESTROY_SOFT_AP, ByteArray(0)) } }
            onLanNetwork && !sentLeave -> connection.submit { runCatching { it.sendOnService(SVC_ATC, MT_LEAVE_ACCESS_POINT, ByteArray(0)) } }
        }
        onGlassesNetwork = false
        onLanNetwork = false
        activeWifi = LiveWifi.DIRECT
        activeSsid = ""
        tearingDown = false
    }

    /**
     * Configure the stream again with the same settings. The Meta app does this mid-stream to change
     * bitrate; the encoder restarts on a keyframe, which is what a stalled decoder needs.
     */
    fun requestKeyframe() {
        val config = lastConfig ?: return
        val now = currentTimeMillis()
        if (!_running.value || noSession || now - keyframeAskedAt < 2_000) return
        keyframeAskedAt = now
        scope.launch {
            val answer = ask(StreamType.CONFIGURE_VIDEO_STREAM_REQUEST) { configureVideo(it, config) }
            say("No keyframe for a while; configured again: ${answer.words()}")
        }
    }

    /**
     * A photo from the camera while it streams, as the glasses encode it: a HEIC at their frame-capture size.
     * Asked for with a UserEventNotification; null if none came in a few seconds.
     */
    suspend fun capturePhoto(): ByteArray? {
        if (!_running.value || noSession) return null
        return coroutineScope {
            val photo = async(start = CoroutineStart.UNDISPATCHED) { receiver.photos.first() }
            send { it.sendOnService(SVC_MEDIA_STREAMING_CONTROL, StreamType.USER_EVENT_NOTIFICATION, requestPhotoCapture()) }
            say("Asked the glasses for a photo")
            withTimeoutOrNull(PHOTO_WAIT_MS) { photo.await() }.also {
                photo.cancel()
                say(if (it == null) "No photo came in ${PHOTO_WAIT_MS / 1000} s" else "A photo came, ${it.size / 1000} KB")
            }
        }
    }

    /**
     * [work] on a Wi-Fi Direct session with the glasses, for a transfer too large for Bluetooth, which pauses
     * meanwhile. Null when it ran, else why not.
     */
    suspend fun overWifi(work: suspend (DataXConnection) -> String?): String? {
        // A Live still starting or restarting counts too: it would tear this session down.
        if (_running.value || job?.isActive == true || watchdog?.isActive == true || wifi != null || !lentLock.locked { if (lent) false else true.also { lent = true } }) {
            return "Wi-Fi to the glasses is in use"
        }
        return try {
            _wifiLost.value = false
            if (!bringUpWifi(BAND_2GHZ, live = false)) return "Wi-Fi Direct did not come up"
            val mux = withTimeoutOrNull(10_000) { wifiSession.first { it != null } } ?: return "no session over Wi-Fi"
            work(mux)
        } finally {
            tearDownWifi()
            lent = false
        }
    }

    /** A line in the log from outside, such as the decoder. */
    fun note(text: String) = say(text)

    /** Run on the Wi-Fi session while there is one, else on Bluetooth. */
    protected fun send(work: suspend (DataXConnection) -> Unit) {
        val host = wifi
        if (host != null) host.submit(work) else connection.submit(work)
    }

    private suspend fun ask(type: Int, body: (Int) -> ByteArray): StreamAnswer? {
        val n = nonce.incrementAndGet()
        val answer = CompletableDeferred<StreamAnswer>().also { answersLock.locked { answers[n.toLong()] = it } }
        send { it.sendOnService(SVC_MEDIA_STREAMING_CONTROL, type, body(n)) }
        return withTimeoutOrNull(ANSWER_MS) { answer.await() }.also { answersLock.locked { answers.remove(n.toLong()) } }
    }

    private fun onControl(message: DataXMessage) {
        val type = message.info.messageType
        when (type) {
            StreamType.CONFIGURE_VIDEO_STREAM_RESPONSE, StreamType.CONTROL_STREAM_RESPONSE,
            StreamType.CONFIGURE_AUDIO_STREAM_RESPONSE -> {
                val answer = parseStreamAnswer(message.payload)
                answersLock.locked { answers[answer.nonce] }?.complete(answer) ?: say("Answer type $type for nonce ${answer.nonce}: ${answer.words()}")
            }
            StreamType.CONTROL_STREAM_STOPPED -> {
                val reason = parseStreamStopped(message.payload)
                say("The glasses stopped the stream: ${stopReasonWords(reason)}")
                if (reason == STOP_SERVICE_DESTROYED && receiver.lastFrameAt > startedAt) closedAt = currentTimeMillis()
                val problem = stopProblem(reason)
                // With no frame yet after a restart, a stop by hand can still be the last run's. In Live AI it is a pause.
                val byHand = receiver.lastFrameAt > startedAt && params?.liveAi != true
                if (wanted && problem != null && (byHand || problem < LiveProblem.TAKEN_OFF)) endedBy = problem
            }
            StreamType.SYSTEM_HEALTH_EVENT -> {
                val h = parseHealthEvent(message.payload)
                when (h.type) {
                    2L -> _health.update { it.copy(battery = h.level.toInt()) }
                    3L -> _health.update { it.copy(thermal = healthThermalWords(h.status)) }
                }
                say("Health: type ${h.type}, status ${h.status}, level ${h.level}")
            }
            // SupportedConfiguration: 1 nonce, 2 videoQuality, the ceiling the glasses offer right now.
            StreamType.SUPPORTED_CONFIGURATION_UPDATE_REQUEST -> {
                val q = Wire.parse(message.payload).varint(2)
                supported = q.toInt()
                say("The glasses support up to ${listOf("LOW", "MEDIUM", "HIGH").getOrElse(q.toInt()) { "quality $q" }}")
            }
            StreamType.CODEC_CONFIGURATION_UPDATE_REQUEST -> {
                val f = Wire.parse(message.payload)
                say("Codec config, type ${f.varint(2)}, ${f.bytes(3).size} bytes, NAL types ${nalTypes(f.bytes(3))}")
            }
            else -> say("Type $type, ${message.payload.size} bytes: ${message.payload.toHexString(0, minOf(24, message.payload.size))}")
        }
    }

    private fun StreamAnswer?.words(): String = when {
        this == null -> "no answer in ${ANSWER_MS / 1000} s"
        code == 0L -> "ok"
        else -> streamErrorWords(code) + if (reason.isNotEmpty()) " ($reason)" else ""
    }

    protected fun say(text: String) {
        _notes.tryEmit(text)
    }
}

/** Heat and battery from the stream's SystemHealthEvents; null until one says. */
data class StreamHealth(val thermal: String? = null, val battery: Int? = null)

// The answer to CreateSoftApNetwork, with the ssid and password it was asked for.
private class SoftApAsk(val answer: CompletableDeferred<SoftApInfo>, val ssid: String, val password: String)

internal const val JOIN_TRIES = 8
internal const val LAN_JOIN_TRIES = 3
private const val NO_VIDEO_MS = 12_000L
private const val APP_START_MS = 7_000L
private const val ANSWER_MS = 5_000L
private const val MAX_RESTARTS = 5
// An answer still being spoken holds the end back: 17 s were seen (#257).
private const val LIVE_AI_END_MS = 45_000L
private const val LIVE_AI_RESUME_MS = 8_000L
private const val STOP_SERVICE_DESTROYED = 23L
private const val PHOTO_WAIT_MS = 8_000L

// The audio every Live asks for: AAC-LC at 48 kHz, stereo.
private val LIVE_AUDIO = AudioConfig()

/** A picture's size in pixels. */
data class VideoSize(val width: Int, val height: Int)

/** The clock a frame's arrival is read on, in nanoseconds: the one a player schedules frames by. */
expect fun streamClockNs(): Long

/** A monotonic clock that goes on while the phone sleeps, in nanoseconds. */
expect fun elapsedClockNs(): Long

/** The Display's screencast services, which read their own messages on the Wi-Fi session. */
const val SVC_HN_SCREENCAST_MANAGER = 23464
const val SVC_HN_SCREENCAST = 23463
