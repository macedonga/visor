package com.macedonga.visor.shared

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import com.macedonga.visor.core.connection.DeviceState
import com.macedonga.visor.core.connection.GlassesState
import com.macedonga.visor.core.media.BroadcastState
import com.macedonga.visor.core.media.LiveOverlay
import com.macedonga.visor.core.media.LiveSettings
import com.macedonga.visor.core.media.LiveStatus
import com.macedonga.visor.core.media.LiveWifi
import com.macedonga.visor.core.media.RecordingState
import com.macedonga.visor.core.media.Rung
import com.macedonga.visor.core.media.StreamHealth
import com.macedonga.visor.core.media.StreamStats
import com.macedonga.visor.core.media.VideoSize
import com.macedonga.visor.core.protocol.currentTimeMillis
import kotlinx.coroutines.flow.StateFlow
import org.jetbrains.compose.resources.StringResource

/** A word over the picture; [saved] offers the gallery, [glassesHost] the glasses' network. */
data class LiveNotice(
    val text: StringResource,
    val arg: String? = null,
    val saved: Boolean = false,
    val warning: Boolean = false,
    val glassesHost: Boolean = false,
    val icon: ImageVector? = null,
    val at: Long = currentTimeMillis(),
)

/** The latest turn with the assistant during the Live, as subtitles show it; [busy] while it thinks or speaks. */
data class LiveCaption(val id: String, val question: String, val answer: String, val busy: Boolean)

/** The glasses' camera, live, as a phone runs it: the stream, what is made of it, and its settings. */
interface PhoneLive {
    val settings: StateFlow<LiveSettings>
    fun update(change: (LiveSettings) -> LiveSettings)
    fun setOverlay(overlay: LiveOverlay, on: Boolean) = update { it.copy(overlays = if (on) it.overlays + overlay else it.overlays - overlay) }

    /** The ways onto Wi-Fi with the glasses this phone offers, in the settings. */
    val wifiChoices: List<LiveWifi>

    val glasses: StateFlow<GlassesState>
    val status: StateFlow<LiveStatus>
    val running: StateFlow<Boolean>
    val decodedSize: StateFlow<VideoSize?>
    val since: StateFlow<Long>
    val device: StateFlow<DeviceState?>
    val health: StateFlow<StreamHealth>
    val rung: StateFlow<Rung?>
    val auto: StateFlow<Boolean>

    /** The stream has no sound, because a call had the glasses' microphones when it started. */
    val silent: StateFlow<Boolean>
    val stats: StateFlow<StreamStats>

    val recording: StateFlow<RecordingState?>
    val broadcast: StateFlow<BroadcastState>

    /** What this phone makes of the stream besides photos: recordings and replays, broadcasts. */
    val records: Boolean
    val broadcasts: Boolean

    /** How much the replay holds now, in microseconds. */
    val replayHeldUs: Long
    val caption: StateFlow<LiveCaption?>
    val notice: StateFlow<LiveNotice?>

    fun start()

    /** The view is left: the stream stops, unless it is Live AI's camera. */
    fun stop()

    /** The glasses' microphones in the phone's speaker, or not. */
    fun listen(on: Boolean)

    /** Whether the Live has a reason to go on with nobody watching: something is being made of it. */
    fun keepsGoing(): Boolean
    fun say(text: StringResource, arg: String? = null, saved: Boolean = false, warning: Boolean = false, glassesHost: Boolean = false, icon: ImageVector? = null)
    fun dismiss(notice: LiveNotice)

    /** From now on the glasses host the Wi-Fi, and the stream running now moves there. */
    fun useGlassesHost()
    fun toggleRecording()
    fun saveReplay()

    /** The picture on screen, from [grab], saved as a photo; from the replay when nothing is on screen. */
    fun snapshot(grab: suspend () -> ByteArray?)

    /** A real photo from the glasses' camera, at their capture size, while the stream goes on. */
    fun glassesPhoto()
    fun startBroadcast()
    fun stopBroadcast()

    /** A line in the event log. */
    fun note(text: String)

    /** The network this phone is on, when the phone gives its name. */
    fun phoneNetwork(): String?

    /** The Wi-Fi networks the glasses keep, when they say. */
    suspend fun savedNetworks(): List<String>
}

/** The picture itself, as each phone draws it. */
interface LivePicture {
    @Composable
    fun View(modifier: Modifier)

    /** Runs on the main thread for each frame shown. */
    var onShown: () -> Unit

    /** The picture shrunk to [w]×[h], its pixels as ARGB, for its colours; null when there is none. Main thread. */
    fun sample(w: Int, h: Int): IntArray?

    /** The picture at the size it was decoded, as a JPEG; null when nothing shows. Main thread. */
    suspend fun grab(): ByteArray?
}

/** What only the phone can do round the Live: its permissions, its Wi-Fi settings, its window. */
class LiveHost(
    val video: LivePicture,
    /** The phone allows what the Live's Wi-Fi needs. */
    val allowed: Boolean,
    /** Reads [allowed] again, for the way [wifi] needs, and says it. */
    val check: (wifi: LiveWifi) -> Boolean,
    /** Asks for what [allowed] needs; an answer that allows it starts the Live. */
    val ask: (wifi: LiveWifi) -> Unit,
    /** Allow, from the failure: asks, or opens Visor's page in the phone's settings. */
    val onAllow: () -> Unit,
    /** Whether Wi-Fi is on, as [wifi] needs it. */
    val wifiOn: (wifi: LiveWifi) -> Boolean,
    /** The phone's Wi-Fi settings. */
    val onWifi: () -> Unit,
    /** In picture in picture now. */
    val pip: Boolean,
    val inPip: () -> Boolean = { false },
    /** The phone's window while the Live shows: [live] once a picture has shown and the stream runs, [closing] on the way out. */
    val window: @Composable (live: Boolean, closing: Boolean) -> Unit = { _, _ -> },
    /** Whether the picture fills the screen, without the controls. */
    val full: @Composable (on: Boolean) -> Unit = {},
)
