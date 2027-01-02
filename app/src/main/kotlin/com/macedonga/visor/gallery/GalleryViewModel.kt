package com.macedonga.visor.gallery

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.ExifInterface
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.macedonga.visor.core.connection.GlassesConnection
import com.macedonga.visor.core.media.Edit
import com.macedonga.visor.core.media.ImportProblem
import com.macedonga.visor.core.media.Kept
import com.macedonga.visor.core.media.MediaImport
import com.macedonga.visor.core.session.LinkState
import com.macedonga.visor.ui.shareSound
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The gallery's model on Android: Visor's albums in MediaStore, the import and what it keeps. */
@HiltViewModel
class GalleryViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    val media: MediaImport,
    val library: PhoneLibrary,
    connection: GlassesConnection,
) : ViewModel(), GalleryModel {

    private val merged = combine(
        library.listed.filterNotNull(), library.leaving, media.index.entries, media.index.dismissed, media.captures,
    ) { phone, leaving, kept, dismissed, captures -> GalleryModel.merge(phone, leaving, kept, dismissed, captures) }
        .stateIn<GalleryModel.Merged?>(viewModelScope, SharingStarted.Eagerly, null)

    override val items: StateFlow<List<GalleryItem>?> = merged.map { it?.items }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    init {
        // Clip-only copies of live photos go.
        viewModelScope.launch { merged.collect { m -> m?.superseded?.takeIf { it.isNotEmpty() }?.let(library::remove) } }
    }

    override val previews: StateFlow<Map<String, String>> = media.previews.map(::paths)
        .stateIn(viewModelScope, SharingStarted.Eagerly, paths(media.previews.value))
    override val inFlight: StateFlow<Set<String>> get() = media.inFlight
    override val progress: StateFlow<Map<String, Float?>> get() = media.progress
    override val problem: StateFlow<ImportProblem?> get() = media.problem
    override val overBluetooth: StateFlow<Boolean> get() = media.overBluetooth
    override val ready: StateFlow<Boolean> = connection.state.map { it.link == LinkState.READY }
        .stateIn(viewModelScope, SharingStarted.Eagerly, connection.state.value.link == LinkState.READY)

    override fun import(items: Collection<GalleryItem>) = media.import(items.filter { it.onGlassesOnly }.mapNotNull { it.capture })
    override val deleteProgress get() = media.deleteProgress
    override val deletion get() = media.deletion
    override fun discard(items: List<GalleryItem>, includePhone: Boolean) {
        val captures = items.mapNotNull { it.removableCapture }.distinctBy { it.handle }
        val uris = if (includePhone) items.mapNotNull { it.phone?.uri }.toSet() else emptySet()
        media.discard(captures) { library.trashConfirmed(uris) }
    }
    override fun dismissDeletionError() = media.dismissDeletionError()

    override fun delete(items: Collection<GalleryItem>) {
        val handles = items.mapNotNull { i -> i.phone?.let { it.uri to i.kept?.handle } }.toMap()
        library.delete(handles.keys) { uri -> handles[uri]?.let(media.index::dismiss) }
    }

    override val undoable: StateFlow<Int> = library.undoable

    override fun undoDelete() = library.undo()

    override fun favorite(items: Collection<GalleryItem>, on: Boolean) = library.setFavorite(items.mapNotNull { it.phone?.uri }, on)

    override val pictures = object : GalleryPictures {
        override fun cachedThumb(item: GalleryItem) = Images.cached(Images.thumbKey(item))
        override suspend fun thumb(item: GalleryItem, preview: String?) = Images.thumb(context, item, preview?.let(::File))
        override fun cachedPicture(item: GalleryItem, maxSide: Int) = Images.cached(Images.pictureKey(item, maxSide))
        override suspend fun picture(item: GalleryItem, maxSide: Int) = Images.picture(context, item, maxSide)
    }

    override val places = object : PlaceSource {
        override fun cached(lat: Double, lon: Double) = PlaceNames.cached(lat, lon)
        override suspend fun of(lat: Double, lon: Double) = PlaceNames.of(context, lat, lon)
    }

    /** From the phone copy's Exif. */
    override suspend fun camera(item: GalleryItem): CameraFacts? {
        val uri = item.phone?.takeIf { !it.video }?.uri ?: return null
        return withContext(Dispatchers.IO) {
            runCatching {
                context.contentResolver.openInputStream(Uri.parse(uri))!!.use { stream ->
                    val exif = ExifInterface(stream)
                    CameraFacts(
                        exposureS = exif.getAttributeDouble(ExifInterface.TAG_EXPOSURE_TIME, 0.0).takeIf { it > 0 },
                        iso = exif.getAttribute(ExifInterface.TAG_ISO_SPEED_RATINGS),
                        fNumber = exif.getAttributeDouble(ExifInterface.TAG_F_NUMBER, 0.0).takeIf { it > 0 },
                        focalMm = exif.getAttributeDouble(ExifInterface.TAG_FOCAL_LENGTH, 0.0).takeIf { it > 0 },
                        model = listOfNotNull(exif.getAttribute(ExifInterface.TAG_MAKE), exif.getAttribute(ExifInterface.TAG_MODEL)).joinToString(" ").ifBlank { null },
                    )
                }
            }.getOrNull()
        }
    }

    // From the phone's own index: the glasses need not be near for the details.
    override suspend fun sensors(item: GalleryItem): SensorReading? =
        (item.kept?.handle ?: item.capture?.handle)?.let(media.index::originals)?.let { dir ->
            withContext(Dispatchers.IO) { runCatching { SensorReading.read(dir, item.kept?.shutterNs ?: 0) }.getOrNull() }
        }

    /** The editor's pictures and writes: the darkroom, the clip where it sits in its Motion Photo, the sensor logs by the originals. */
    val darkroom = object : PhotoDarkroom {
        override suspend fun frameTimes(kept: Kept) = media.darkroom.frameTimes(kept)
        override suspend fun strip(kept: Kept) = media.darkroom.strip(kept).map { it.asImageBitmap() }
        override suspend fun source(kept: Kept, frameUs: Long?) =
            media.darkroom.source(kept, frameUs)?.let { withContext(Dispatchers.Default) { previewOf(it) } }
        override suspend fun roll(kept: Kept) = media.index.originals(kept.handle).let {
            withContext(Dispatchers.IO) { runCatching { SensorReading.read(it, kept.shutterNs)?.rollDeg }.getOrNull() }
        }
        override suspend fun apply(kept: Kept, edit: Edit) = media.darkroom.apply(kept, edit)
    }

    /** The system's share sheet for what is on the phone among [items]. */
    fun shareIntent(items: Collection<GalleryItem>): Intent? {
        val phone = items.mapNotNull { it.phone }
        if (phone.isEmpty()) return null
        val type = when {
            phone.all { it.video } -> "video/*"
            phone.none { it.video } -> "image/*"
            else -> "*/*"
        }
        val send = if (phone.size == 1) {
            Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, Uri.parse(phone[0].uri))
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList<Uri>(phone.map { Uri.parse(it.uri) }))
        }
        send.type = type
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        return Intent.createChooser(send, null)
    }

    /** The sound of the videos on this phone; [show] gets the file to share. */
    fun sound(show: (File) -> Unit) = object : VideoSound {
        override suspend fun has(item: GalleryItem): Boolean = orFalse { hasSound(context, Uri.parse(item.phone!!.uri)) }

        override suspend fun share(item: GalleryItem): Boolean = orFalse {
            val phone = item.phone!!
            val file = videoSound(context, Uri.parse(phone.uri), phone.name.substringBeforeLast('.'))
            file?.let(show) != null
        }

        private inline fun orFalse(run: () -> Boolean): Boolean = try {
            run()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    }

    private fun paths(files: Map<String, File>): Map<String, String> = files.mapValues { it.value.path }
}

/** The gallery on Android: the shared screen, with what only this phone can ask or open. */
@Composable
fun GalleryRoute(model: GalleryViewModel = hiltViewModel()) {
    val context = LocalContext.current
    val gate = rememberImportGate()
    // Places: asked for once, from the sheet, until given or put off.
    val prefs = remember { context.getSharedPreferences("gallery", Context.MODE_PRIVATE) }
    val (placesOk, allowPlaces) = rememberPlacesAsk()
    var placesPutOff by remember { mutableStateOf(prefs.getBoolean(PLACES_PUT_OFF, false)) }
    GalleryScreen(
        model,
        GalleryHost(
            gate = gate,
            askPlaces = !placesOk && !placesPutOff,
            onPlaces = allowPlaces,
            onPlacesLater = {
                placesPutOff = true
                prefs.edit().putBoolean(PLACES_PUT_OFF, true).apply()
            },
            share = { items -> model.shareIntent(items)?.let(context::startActivity) },
            sound = remember(model, context) { model.sound { shareSound(context, it, "audio/mp4", it.name) } },
            openMap = { lat, lon -> runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("geo:$lat,$lon?q=$lat,$lon"))) } },
            darkroom = model.darkroom,
            onEdited = { item ->
                Images.forget(item)
                model.library.reload()
            },
        ),
    )
}

private const val PLACES_PUT_OFF = "places_put_off"

/** A copy small enough to redraw every frame of a gesture. */
private fun previewOf(bitmap: Bitmap): ImageBitmap {
    val long = max(bitmap.width, bitmap.height)
    if (long <= EDIT_PREVIEW_PX) return bitmap.asImageBitmap()
    val s = EDIT_PREVIEW_PX.toFloat() / long
    val small = Bitmap.createScaledBitmap(bitmap, (bitmap.width * s).roundToInt(), (bitmap.height * s).roundToInt(), true)
    bitmap.recycle()
    return small.asImageBitmap()
}
