package com.macedonga.visor.shared

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.macedonga.visor.core.media.ImportEngine.Deletion
import com.macedonga.visor.core.media.ImportProblem
import com.macedonga.visor.core.media.Kept
import com.macedonga.visor.gallery.CameraFacts
import com.macedonga.visor.gallery.GalleryHost
import com.macedonga.visor.gallery.GalleryItem
import com.macedonga.visor.gallery.GalleryModel
import com.macedonga.visor.gallery.GalleryPictures
import com.macedonga.visor.gallery.GalleryScreen
import com.macedonga.visor.gallery.PhoneItem
import com.macedonga.visor.gallery.PhotoDarkroom
import com.macedonga.visor.gallery.PlaceSource
import com.macedonga.visor.gallery.SensorReading
import com.macedonga.visor.gallery.VideoSound
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What Visor saved on a phone, as the gallery asks for it. */
interface CaptureLibrary {
    /** Newest first. Null until it is first read. */
    val items: StateFlow<List<PhoneItem>?>

    /** What is known of each photo beyond its file, by handle. */
    val kept: StateFlow<Map<String, Kept>> get() = NOTHING_KEPT

    /** How this phone writes a photo again. */
    val darkroom: PhotoDarkroom? get() = null

    /** Reads it again. */
    fun reload()

    /** Removes these for good; they are out of [items] when it returns. */
    fun remove(uris: Collection<String>)
    fun setFavorite(uris: Collection<String>, on: Boolean)

    val pictures: GalleryPictures
    val places: PlaceSource
    suspend fun camera(item: PhoneItem): CameraFacts?

    /** The capture's sensor logs, read, where the phone keeps them. */
    suspend fun sensors(item: GalleryItem): SensorReading? = null

    /** The phone's share sheet for these. */
    fun share(uris: List<String>)

    /** The sound of the videos among them. */
    val sound: VideoSound

    /** A place on the phone's map. */
    fun openMap(lat: Double, lon: Double)
}

/** The gallery's model over a phone's [library]. A delete takes its items out of sight, waits out its undo, then removes them. */
class PhoneGalleryModel(private val library: CaptureLibrary, private val scope: CoroutineScope) : GalleryModel {
    private class Batch(val uris: Set<String>)

    private val leaving = MutableStateFlow(emptySet<String>())

    /** The last deletion, while it can be undone. */
    private val pending = MutableStateFlow<Batch?>(null)

    override val items: StateFlow<List<GalleryItem>?> = combine(library.items, leaving, library.kept, ::shown)
        .stateIn(scope, SharingStarted.Eagerly, shown(library.items.value, leaving.value, library.kept.value))

    private fun shown(listed: List<PhoneItem>?, leaving: Set<String>, kept: Map<String, Kept>): List<GalleryItem>? =
        listed?.let { GalleryModel.merge(it, leaving, kept, emptySet(), emptyList()).items }

    override val previews = MutableStateFlow(emptyMap<String, String>())
    override val inFlight = MutableStateFlow(emptySet<String>())
    override val progress = MutableStateFlow(emptyMap<String, Float?>())
    override val problem = MutableStateFlow<ImportProblem?>(null)
    override val overBluetooth = MutableStateFlow(false)
    override val ready = MutableStateFlow(false)
    override fun import(items: Collection<GalleryItem>) = Unit
    override val deleteProgress = MutableStateFlow(com.macedonga.visor.core.media.ImportEngine.DeleteProgress())
    override val deletion = MutableStateFlow(Deletion.IDLE)
    override fun discard(items: List<GalleryItem>, includePhone: Boolean) = Unit
    override fun dismissDeletionError() = Unit

    override fun delete(items: Collection<GalleryItem>) {
        commitPending()
        val batch = Batch(items.mapNotNull { it.phone?.uri }.toSet())
        leaving.update { it + batch.uris }
        pending.value = batch
        scope.launch {
            delay(UNDO_MS)
            if (pending.compareAndSet(batch, null)) commit(batch)
        }
    }

    override val undoable: StateFlow<Int> = pending.map { it?.uris?.size ?: 0 }.stateIn(scope, SharingStarted.Eagerly, 0)

    override fun undoDelete() {
        val batch = pending.getAndUpdate { null } ?: return
        leaving.update { it - batch.uris }
    }

    private fun commitPending() {
        pending.getAndUpdate { null }?.let(::commit)
    }

    private fun commit(batch: Batch) {
        library.remove(batch.uris)
        leaving.update { it - batch.uris }
    }

    override fun favorite(items: Collection<GalleryItem>, on: Boolean) = library.setFavorite(items.mapNotNull { it.phone?.uri }, on)

    override val pictures get() = library.pictures
    override val places get() = library.places
    override suspend fun camera(item: GalleryItem): CameraFacts? = item.phone?.let { library.camera(it) }
    override suspend fun sensors(item: GalleryItem): SensorReading? = library.sensors(item)

    private companion object {
        const val UNDO_MS = 5_000L
    }
}

/** The gallery over a phone's [library], with that phone's share sheet and map; [newest] starts it on its newest capture, [edit] changing it. */
@Composable
fun PhoneGallery(library: CaptureLibrary, newest: Boolean = false, edit: Boolean = false) {
    val listed by library.items.collectAsState()
    // The capture to start on is known once the library is read.
    if ((newest || edit) && listed == null) return
    val scope = rememberCoroutineScope()
    val model = remember(library) { PhoneGalleryModel(library, scope) }
    val host = remember(library) {
        GalleryHost(
            share = { items -> library.share(items.mapNotNull { it.phone?.uri }) },
            sound = library.sound,
            openMap = library::openMap,
            darkroom = library.darkroom,
            onEdited = { library.reload() },
        )
    }
    // What was saved while the gallery was away shows as it comes back.
    LifecycleResumeEffect(library) {
        library.reload()
        onPauseOrDispose { }
    }
    val first = listed?.firstOrNull { !edit || !it.video }?.uri
    GalleryScreen(model, host, open = first.takeIf { newest }, edit = first.takeIf { edit })
}

private val NOTHING_KEPT: StateFlow<Map<String, Kept>> = MutableStateFlow(emptyMap())
