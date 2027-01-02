package com.macedonga.visor.gallery

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.ImageBitmap
import com.macedonga.visor.core.media.Capture
import com.macedonga.visor.core.media.CaptureType
import com.macedonga.visor.core.media.ImportEngine.Deletion
import com.macedonga.visor.core.media.ImportProblem
import com.macedonga.visor.core.media.Kept
import kotlin.math.abs
import kotlinx.coroutines.flow.StateFlow

/** A photo or video Visor saved, as the phone's library has it. [uri] is the library's own name for it. */
data class PhoneItem(
    val uri: String,
    val video: Boolean,
    val takenAt: Long,
    val size: Long,
    val width: Int,
    val height: Int,
    val durationMs: Long,
    val favorite: Boolean,
    val name: String,
)

/** One photo, live photo or video in the timeline, wherever it is: on this phone, on the glasses, or both. */
@Immutable
data class GalleryItem(
    /** The capture's handle when it is known, else the phone copy's uri. */
    val key: String,
    val type: CaptureType,
    val takenAt: Long,
    val phone: PhoneItem?,
    val capture: Capture?,
    val kept: Kept?,
) {
    val onGlassesOnly: Boolean get() = phone == null

    // A nearby timestamp helps pair tiles, but cannot authorize a remote deletion.
    val removableCapture: Capture? get() = capture?.takeIf { onGlassesOnly || kept?.handle == it.handle && kept.uri == phone?.uri }

    /** The day it was taken, where the phone is, in days since 1970. */
    val date: Long get() = dayOf(takenAt)
    val favorite: Boolean get() = phone?.favorite == true
}

@Immutable
data class Day(val date: Long, val items: List<GalleryItem>)

/** Thumbnails and screen-sized pictures of what the gallery shows, decoded once and kept. */
interface GalleryPictures {
    /** The thumbnail if it is in memory already, for the first frame. */
    fun cachedThumb(item: GalleryItem): ImageBitmap?

    /** A square-ish thumbnail: the phone copy's, or the glasses' own small picture in the file [preview]. */
    suspend fun thumb(item: GalleryItem, preview: String?): ImageBitmap?
    fun cachedPicture(item: GalleryItem, maxSide: Int): ImageBitmap?

    /** The phone copy decoded to fit within [maxSide] pixels on its long side, upright. */
    suspend fun picture(item: GalleryItem, maxSide: Int): ImageBitmap?
}

/** Place names from the phone's geocoder, kept for as long as the app runs. */
interface PlaceSource {
    fun cached(lat: Double, lon: Double): String?

    /** The town, or the nearest named thing to it. */
    suspend fun of(lat: Double, lon: Double): String?
}

/** What a photo's file says of the camera: seconds, the ISO as written, the f-number, millimetres, the maker and model. */
class CameraFacts(val exposureS: Double?, val iso: String?, val fNumber: Double?, val focalMm: Double?, val model: String?)

/** What the gallery reads and asks for. Each phone answers with its own library. */
interface GalleryModel {
    /** The timeline, newest first. Null until the phone's library is first read. */
    val items: StateFlow<List<GalleryItem>?>

    /** Each preview's file, by its asset. */
    val previews: StateFlow<Map<String, String>>

    /** The captures on their way to the phone, by handle, and how far each has come. */
    val inFlight: StateFlow<Set<String>>
    val progress: StateFlow<Map<String, Float?>>
    val problem: StateFlow<ImportProblem?>
    val overBluetooth: StateFlow<Boolean>

    /** The glasses can be asked for what they hold. */
    val ready: StateFlow<Boolean>
    fun import(items: Collection<GalleryItem>)
    val deleteProgress: StateFlow<com.macedonga.visor.core.media.ImportEngine.DeleteProgress>
    val deletion: StateFlow<Deletion>
    fun discard(items: List<GalleryItem>, includePhone: Boolean)
    fun dismissDeletionError()

    /** Takes the phone copies out of sight at once; they go for good once the undo runs out. */
    fun delete(items: Collection<GalleryItem>)

    /** How many the last delete took, while it can be undone. */
    val undoable: StateFlow<Int>
    fun undoDelete()
    fun favorite(items: Collection<GalleryItem>, on: Boolean)

    val pictures: GalleryPictures
    val places: PlaceSource
    suspend fun camera(item: GalleryItem): CameraFacts?

    /** The capture's sensor logs, read. */
    suspend fun sensors(item: GalleryItem): SensorReading?

    /** The timeline, and clip-only copies of live photos to drop. */
    class Merged(val items: List<GalleryItem>, val superseded: List<String>)

    companion object {
        /** Phone copies matched to captures by index, else by time within [MATCH_MS]; then what is only on the glasses, less what was deleted. */
        fun merge(
            phone: List<PhoneItem>,
            leaving: Set<String>,
            kept: Map<String, Kept>,
            dismissed: Set<String>,
            captures: List<Capture>,
        ): Merged {
            val media = captures.filter { it.isMedia }
            val byHandle = media.associateBy { it.handle }
            val timed = media.filter { it.takenAtMillis != null }.sortedBy { it.takenAtMillis }
            val stills = timed.filter { it.type != CaptureType.VIDEO }
            val clips = timed.filter { it.type != CaptureType.PHOTO }
            val keptByUri = kept.values.associateBy { it.uri }
            val shown = HashSet<String>()
            val keys = HashSet<String>()
            val out = ArrayList<GalleryItem>(phone.size + media.size)
            val superseded = ArrayList<String>()
            for (p in phone) {
                val k = keptByUri[p.uri]
                val capture = if (k != null) byHandle[k.handle] else nearest(if (p.video) clips else stills, p.takenAt)
                val handle = k?.handle ?: capture?.handle
                // A live photo's clip saved alone is not a video: it goes.
                if (k == null && p.video && capture?.type == CaptureType.LIVE && p.durationMs in 1L..3_000L) {
                    superseded += p.uri
                    continue
                }
                handle?.let(shown::add)
                if (p.uri in leaving) continue
                val type = when {
                    k != null -> k.type
                    p.video -> CaptureType.VIDEO
                    else -> CaptureType.PHOTO
                }
                val key = handle?.takeIf { keys.add(it) } ?: p.uri.also(keys::add)
                out += GalleryItem(key, type, p.takenAt, p, capture, k)
            }
            for (c in media) {
                if (c.handle in shown || c.handle in dismissed || !keys.add(c.handle)) continue
                out += GalleryItem(c.handle, c.type, c.takenAtMillis ?: 0, null, c, kept[c.handle])
            }
            return Merged(out.sortedByDescending { it.takenAt }, superseded)
        }

        /** The capture taken nearest [at], within [MATCH_MS]. */
        private fun nearest(timed: List<Capture>, at: Long): Capture? {
            var i = timed.binarySearchBy(at) { it.takenAtMillis }
            if (i < 0) i = -i - 1
            return listOfNotNull(timed.getOrNull(i - 1), timed.getOrNull(i))
                .minByOrNull { abs(it.takenAtMillis!! - at) }
                ?.takeIf { abs(it.takenAtMillis!! - at) <= MATCH_MS }
        }

        private const val MATCH_MS = 3_000L

        fun days(items: List<GalleryItem>): List<Day> =
            items.groupBy { it.date }.map { (date, list) -> Day(date, list) }
    }
}

/** The sound of the videos on the phone. */
interface VideoSound {
    suspend fun has(item: GalleryItem): Boolean

    /** Takes it out of the video and opens the share sheet with it; false when that failed. */
    suspend fun share(item: GalleryItem): Boolean
}

/** What only the phone the gallery runs on can ask or open. */
class GalleryHost(
    /** Runs an import once the phone allows one. */
    val gate: (() -> Unit) -> Unit = { it() },
    /** The phone has yet to be asked where captures are taken. */
    val askPlaces: Boolean = false,
    val onPlaces: () -> Unit = {},
    val onPlacesLater: () -> Unit = {},
    /** The phone's share sheet for the phone copies among these. */
    val share: (List<GalleryItem>) -> Unit = {},
    val sound: VideoSound? = null,
    /** A place on the phone's map. */
    val openMap: (lat: Double, lon: Double) -> Unit = { _, _ -> },
    /** Where the editor reads and writes this phone's photos. */
    val darkroom: PhotoDarkroom? = null,
    /** A photo was written again. */
    val onEdited: (GalleryItem) -> Unit = {},
)
