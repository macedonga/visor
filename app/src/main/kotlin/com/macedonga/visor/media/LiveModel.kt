package com.macedonga.visor.media

import android.content.Context
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.macedonga.visor.core.assistant.Assistant
import com.macedonga.visor.core.assistant.AssistantPhase
import com.macedonga.visor.core.assistant.TurnSource
import com.macedonga.visor.core.connection.GlassesConnection
import com.macedonga.visor.core.connection.GlassesWifi
import com.macedonga.visor.core.connection.isDisplayProduct
import com.macedonga.visor.core.connection.productId
import com.macedonga.visor.core.media.BroadcastCodec
import com.macedonga.visor.core.media.BroadcastTarget
import com.macedonga.visor.core.media.LADDER
import com.macedonga.visor.core.media.LiveOverlay
import com.macedonga.visor.core.media.LiveSettings
import com.macedonga.visor.core.media.LiveSettingsStore
import com.macedonga.visor.core.media.LiveStream
import com.macedonga.visor.core.media.LiveWifi
import com.macedonga.visor.core.media.RecordStart
import com.macedonga.visor.core.media.StreamStats
import com.macedonga.visor.core.media.phoneWifiSsid
import com.macedonga.visor.core.session.LinkState
import com.macedonga.visor.gallery.duration
import com.macedonga.visor.res.Res
import com.macedonga.visor.res.live_drops
import com.macedonga.visor.res.live_nothing_yet
import com.macedonga.visor.res.live_photo_failed
import com.macedonga.visor.res.live_save_failed
import com.macedonga.visor.res.live_saved_glasses_photo
import com.macedonga.visor.res.live_saved_photo
import com.macedonga.visor.res.live_saved_replay
import com.macedonga.visor.res.live_saved_video
import com.macedonga.visor.shared.LiveCaption
import com.macedonga.visor.shared.LiveNotice
import com.macedonga.visor.shared.PhoneLive
import com.macedonga.visor.ui.VisorIcons
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.StringResource

/** The Live on Android: the shared screens over the app's stream, its outputs and the assistant's turns. */
@HiltViewModel
class LiveViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    val live: LiveStream,
    val connection: GlassesConnection,
    private val store: LiveSettingsStore,
    val assistant: Assistant,
    private val wifi: GlassesWifi,
) : ViewModel(), PhoneLive {
    val outputs = live.outputs

    override val settings: StateFlow<LiveSettings> = store.settings
    override val wifiChoices = LiveWifi.entries
    override val glasses = connection.state
    override val status = live.status
    override val running = live.running
    override val decodedSize = live.decodedSize
    override val since = live.since
    override val device = live.device
    override val health = live.health
    override val rung = live.rung
    override val auto = live.auto
    override val stats: StateFlow<StreamStats> = live.receiver.stats
    override val stopped = live.stopped
    override val recording = outputs.recording
    override val broadcast = outputs.broadcast.state
    override val records = true
    override val broadcasts = true
    override val replayHeldUs: Long get() = outputs.replay.heldUs

    // The assistant's latest turn that is not the phone's own, once this Live has shown.
    override val caption: StateFlow<LiveCaption?> = combine(assistant.turns, assistant.phase, live.since) { turns, phase, since ->
        turns.lastOrNull { it.source != TurnSource.PHONE && it.note == null }?.takeIf { since > 0 && it.at >= since }?.let {
            LiveCaption(it.interactionId, it.question, it.answer, busy = phase == AssistantPhase.THINKING || phase == AssistantPhase.SPEAKING)
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val _notice = MutableStateFlow<LiveNotice?>(null)
    override val notice: StateFlow<LiveNotice?> = _notice.asStateFlow()

    override fun start() {
        live.start(settings.value)
    }

    override fun stop() = live.stop()

    override fun listen(on: Boolean) {
        outputs.listening = on
    }

    override fun note(text: String) = live.note(text)

    /** The network the phone is on, when Android gives its name. */
    override fun phoneNetwork(): String? = phoneWifiSsid(context)

    /** Saved Wi-Fi networks on Display glasses when connected, else empty. */
    override suspend fun savedNetworks(): List<String> {
        val state = connection.state.value
        if (state.link != LinkState.READY || !isDisplayProduct(productId(state.info?.build))) return emptyList()
        return try {
            wifi.saved().orEmpty()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            emptyList()
        }
    }

    /** Whether the Live has a reason to go on with nobody watching: something is being made of it. */
    override fun keepsGoing(): Boolean = outputs.recording.value != null || outputs.broadcast.running

    override fun say(text: StringResource, arg: String?, saved: Boolean, warning: Boolean, glassesHost: Boolean, icon: ImageVector?) {
        _notice.value = LiveNotice(text, arg, saved, warning, glassesHost, icon)
    }

    /** From now on the glasses host the Wi-Fi, and the stream running now moves there. */
    override fun useGlassesHost() {
        store.update { it.copy(wifi = LiveWifi.GLASSES) }
        live.useGlassesHost()
        _notice.value = null
    }

    override fun dismiss(notice: LiveNotice) {
        if (_notice.value == notice) _notice.value = null
    }

    override fun toggleRecording() {
        viewModelScope.launch {
            if (outputs.recording.value != null) {
                val uri = outputs.stopRecording()
                if (uri == null) say(Res.string.live_nothing_yet) else say(Res.string.live_saved_video, saved = true)
            } else when (outputs.startRecording()) {
                RecordStart.NOT_READY -> say(Res.string.live_nothing_yet)
                RecordStart.FAILED -> say(Res.string.live_save_failed, warning = true)
                RecordStart.STARTED -> Unit
            }
        }
    }

    override fun saveReplay() {
        viewModelScope.launch {
            val held = outputs.replay.heldUs
            val uri = try {
                outputs.saveReplay()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (refused: Exception) {
                return@launch say(Res.string.live_save_failed, warning = true)
            }
            if (uri == null) say(Res.string.live_nothing_yet) else say(Res.string.live_saved_replay, duration(held / 1000), saved = true)
        }
    }

    /** The picture on screen saved as a photo; from the replay ring when nothing is on screen. */
    override fun snapshot(grab: suspend () -> ByteArray?) {
        val now = System.currentTimeMillis()
        viewModelScope.launch {
            val jpeg = grab()
            val uri = if (jpeg != null) outputs.savePhoto(jpeg, now) else outputs.saveFrame()
            if (uri == null) say(Res.string.live_nothing_yet) else say(Res.string.live_saved_photo, saved = true)
        }
    }

    /** A real photo from the glasses' camera, at their capture size, while the stream goes on. */
    override fun glassesPhoto() {
        viewModelScope.launch {
            val now = System.currentTimeMillis()
            val heic = live.capturePhoto()
            val uri = heic?.let { outputs.savePhoto(it, now, heic = true) }
            if (uri == null) say(Res.string.live_photo_failed, warning = true, icon = VisorIcons.Camera) else say(Res.string.live_saved_glasses_photo, saved = true)
        }
    }

    override fun startBroadcast() {
        val s = settings.value
        val config = outputs.config ?: return say(Res.string.live_nothing_yet)
        val rung = live.rung.value ?: LADDER.first()
        // H.264 needs about half as much again for the same picture.
        val bitrate = if (s.rtmpCodec == BroadcastCodec.H264) minOf(6_000_000, rung.bitrate * 3 / 2) else rung.bitrate
        outputs.broadcast.start(BroadcastTarget(s.rtmpUrl, s.rtmpKey, s.rtmpCodec), config, rung.frameRate, bitrate) { outputs.aac }
    }

    override fun stopBroadcast() = outputs.broadcast.stop()

    override fun update(change: (LiveSettings) -> LiveSettings) = store.update(change)

    override fun setOverlay(overlay: LiveOverlay, on: Boolean) = store.update { it.copy(overlays = if (on) it.overlays + overlay else it.overlays - overlay) }

    init {
        // The replay ring follows the setting, whoever changes it.
        viewModelScope.launch {
            settings.collect { outputs.replay.windowUs = it.replaySeconds * 1_000_000L }
        }
        // Notices go after a few seconds, warnings after longer, a switch offer after longer still.
        viewModelScope.launch {
            notice.collectLatest { n ->
                if (n == null) return@collectLatest
                delay(if (n.glassesHost) 12_000 else if (n.warning) 6_000 else 3_500)
                dismiss(n)
            }
        }
        // A stream on the phone's group that keeps stopping: the glasses' own network may hold.
        viewModelScope.launch {
            live.suggestGlassesHost.collect { if (it) say(Res.string.live_drops, warning = true, glassesHost = true, icon = VisorIcons.Wifi) }
        }
    }
}
