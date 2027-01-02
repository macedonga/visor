package com.macedonga.visor.core.media

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.util.Size
import android.provider.MediaStore
import java.io.File
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.flow.StateFlow

/**
 * Where an import lands on Android: the pieces in files/staging, the finished capture in the phone's gallery, and what
 * it became in the index.
 */
class PhoneShelf(private val context: Context, albums: Albums) : CaptureShelf {
    /** What each capture brought to this phone became, and its originals. */
    val index = GalleryIndex(context)

    /** Where the phone was when the glasses took something. */
    val places = PlaceLog(context)

    /** Where photos are edited from their originals. */
    val darkroom = Darkroom(context, index)

    /**
     * Whether a video this size came out of the glasses' own two-stage stabilization; any other is steadied on the phone.
     * The app sets it from the glasses' settings; this is their default output.
     */
    @Volatile
    var steadiedOnGlasses: (Int, Int) -> Boolean = { w, h -> minOf(w, h) == 1512 && maxOf(w, h) == 2016 }

    /** Whether videos the glasses did not steady are steadied on the phone; the app sets it from the user's switch. */
    @Volatile
    var steadyOnPhone: () -> Boolean = { true }

    private lateinit var listener: CaptureShelf.Listener

    private val assembly = Assembly(
        context, albums, index, places,
        say = { listener.say(it) },
        onSaved = { listener.saved(it) },
        onFailed = { handle, why -> listener.failed(handle, why) },
        steadyOnPhone = { steadyOnPhone() },
        steadiedOnGlasses = { w, h -> steadiedOnGlasses(w, h) },
    )

    override val kept: StateFlow<Map<String, *>> get() = index.entries
    override val dismissed: StateFlow<Set<String>> get() = index.dismissed
    override val previews = File(context.filesDir, "previews")

    private val pending = PendingStills(File(context.cacheDir, "pending-stills"))

    override fun holdStill(id: String, file: File) = pending.hold(id, file)

    override fun restoreStill(capture: Capture): Boolean {
        if (hasMain(capture.handle)) return false
        val main = capture.still ?: return false
        val file = pending.match(capture) ?: return false
        take(capture, main.id, file)
        return true
    }

    override fun clearHeld(capture: Capture) = pending.remove(capture)

    override fun fullStill(file: File) = hasPhotoResolution(file)

    override fun makePreview(handle: String, file: File): Boolean {
        val uri = index.entries.value[handle]?.uri ?: return false
        val thumb = context.contentResolver.loadThumbnail(Uri.parse(uri), Size(320, 320), null)
        return file.outputStream().use { thumb.compress(Bitmap.CompressFormat.JPEG, 82, it) }
    }

    override fun attach(listener: CaptureShelf.Listener) {
        this.listener = listener
    }

    override fun take(capture: Capture, assetId: String, file: File) = assembly.take(capture, assetId, file)
    override fun saveLoose(file: File, video: Boolean): String = assembly.saveLoose(file, video)
    override fun hasMain(handle: String): Boolean = assembly.hasMain(handle)
    override fun saveStragglers(olderThanMs: Long) {
        pending.expire()
        assembly.saveStragglers(olderThanMs)
    }

    /** To Download/Visor. */
    override fun keepBugReport(file: File): String {
        val name = "Visor_bugreport_" + NAME.format(ZonedDateTime.now()) + ".zip"
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "application/zip")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/Visor")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
            ?: error("Downloads would not take it")
        try {
            checkNotNull(resolver.openOutputStream(uri)).use { out -> file.inputStream().use { it.copyTo(out) } }
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } catch (error: Exception) {
            resolver.delete(uri, null, null)
            throw error
        }
        return "Download/Visor/$name"
    }

    /** [input] steadied or cut as an import would, into [output], with the logs kept for [handle]: for checking by hand. */
    fun finishAgain(input: File, handle: String, output: File, landscape: Boolean, steadiness: Int): String {
        val logs = index.originals(handle)
        val done = finishVideo(context, input, output, File(logs, Assembly.IMU), File(logs, Assembly.FRAMES), steadiness, landscape, { steadyOnPhone() }, steadiedOnGlasses)
        return done?.let { "steadied ${it.steadied}, landscape ${it.landscape}, hyperlapsed ${it.hyperlapsed}" } ?: "nothing to do"
    }

    private companion object {
        val NAME: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss")
    }
}
