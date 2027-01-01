package com.macedonga.visor.home

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import com.macedonga.visor.core.connection.GlassesState
import com.macedonga.visor.core.identity.look.GlassesLook
import com.macedonga.visor.core.media.Capture
import com.macedonga.visor.core.media.ImportProblem
import com.macedonga.visor.pairs.KnownPair
import kotlinx.coroutines.flow.StateFlow

/** An import as the home shows it: what was waiting when it began, how far it is, and the wait for Bluetooth after. */
data class ImportView(val set: List<Capture> = emptyList(), val progress: Float = 0f, val finished: Boolean = false, val settling: Boolean = false)

/** A photo or video from the glasses that is on the phone. [key] is the phone's own name for it. */
data class Shot(val key: String, val video: Boolean, val takenAt: Long)

/** The Neural Band's battery. */
data class BandLevel(val percent: Int, val charging: Boolean)

/** Small pictures by the phone's name for them, decoded once and kept. */
interface PictureSource {
    /** The picture if it is in memory already, for the first frame. */
    fun cached(key: String, px: Int): ImageBitmap?
    suspend fun load(key: String, px: Int): ImageBitmap?
}

/** What the home reads and asks for. Each phone answers with its own services. */
interface HomeModel {
    val state: StateFlow<GlassesState>

    /** Visor is keeping the link to the glasses. */
    val running: StateFlow<Boolean>

    /** The link was ended by hand: it starts again only when asked. */
    val stoppedByUser: Boolean
    fun start()

    /** The pair Visor is for, by serial. */
    val current: StateFlow<String?>

    /** The glasses are right here, whatever the link says. */
    val nearby: StateFlow<Boolean>

    /** Null until the store has been read. */
    val paired: StateFlow<Boolean?>

    /** With no pair, whether that is because this phone lost their keys. */
    val keyLost: StateFlow<Boolean>
    val pairs: StateFlow<List<KnownPair>>

    /** The pair a quick look is being taken at. */
    val peeking: StateFlow<String?>
    fun peek(serial: String)
    fun stopPeek()
    fun connect(serial: String)

    val seen: SeenBook

    /** This phone can name a pair, and tell the glasses. */
    val naming: Boolean
    val look: StateFlow<GlassesLook?>
    val looks: StateFlow<Map<String, GlassesLook>>

    /** Each pair as Meta pictures it, by serial. */
    val pictures: StateFlow<Map<String, ImageBitmap>>

    /** The phone owner's first name, where the phone gives it. */
    val firstName: StateFlow<String?>
    val live: StateFlow<Boolean>

    /** The band of the pair Visor is for, when Visor has read it. */
    val band: StateFlow<BandLevel?>

    val captures: StateFlow<List<Capture>>

    /** The captures this phone has not got. */
    val fresh: StateFlow<List<Capture>>

    /** Each preview's file, by its asset. */
    val previews: StateFlow<Map<String, String>>
    val previewPictures: PictureSource
    val importing: StateFlow<Boolean>
    val importView: StateFlow<ImportView>
    val problem: StateFlow<ImportProblem?>
    val overBluetooth: StateFlow<Boolean>
    fun importAllNew()

    /** What is on the phone from the glasses, newest first, a moment at a time. */
    val moments: StateFlow<List<List<Shot>>>
    val shotPictures: PictureSource

    /** When the newest of them was taken. */
    val lastShotAt: StateFlow<Long?>

    /** When a moment was: "Yesterday, 18:42". */
    fun dayWords(at: Long, now: Long): String

    /** The home is in view again. */
    fun refresh()
    fun refreshDeviceState()
}

/** What only the phone the home runs on can say or open. */
class HomeHost(
    /** The phone lets Visor reach glasses nearby. */
    val allowed: Boolean = true,
    val onAllow: () -> Unit = {},
    /** Meta AI, the other app the glasses take as their owner, is on this phone. */
    val metaAi: Boolean = false,
    /** Opens the page that uninstalls it; null where the phone has none. */
    val onRemoveMetaAi: (() -> Unit)? = null,
    /** Runs an import once the phone allows one. */
    val gate: (() -> Unit) -> Unit = { it() },
    /** The home's tool cards; the second argument is whether this pair has a display. */
    val shelf: (@Composable (Modifier, Boolean) -> Unit)? = null,
)

/** What the home reads coming back to it, set by the screens it opened. */
class HomeReturn {
    /** The home has played its entrance in this process; coming back to it plays nothing. */
    var entered = false
    /** The Live view left the pair where the open home has it: the home comes back scrolled to the top. */
    var toTop = false
    /** A Live stream has just closed: the home counts the glasses as here while Bluetooth comes back. */
    var fromLive = false
}
