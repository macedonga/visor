package com.macedonga.visor.core.media

import com.macedonga.visor.core.protocol.Monitor
import com.macedonga.visor.core.protocol.currentTimeMillis
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import platform.Foundation.NSApplicationSupportDirectory
import platform.Foundation.NSCachesDirectory
import platform.Foundation.NSDate
import platform.Foundation.NSDateFormatter
import platform.Foundation.NSDocumentDirectory
import platform.Foundation.NSSearchPathForDirectoriesInDomains
import platform.Foundation.NSUserDomainMask

/**
 * The iPhone's own library of what came from the glasses, in the app's Application Support: a folder for each capture
 * under `captures`, named by its handle, holding the photo or video as the glasses sent it, a live photo's clip, the
 * two sensor logs and what the capture is. Every folder and name of it is here, the gallery's among them, for whoever
 * reads the library.
 */
class CaptureLibrary(private val root: DiskFile = DiskFile(home(NSApplicationSupportDirectory))) {
    private val monitor = Monitor()
    private val captures = DiskFile(root, "captures")
    private val dismissedFile = DiskFile(root, "dismissed")

    /** Pieces of captures still arriving, as [Staging] keeps them. */
    val staging = DiskFile(root, "staging")

    /** The glasses' own small pictures, one JPEG for each asset id. */
    val previews = DiskFile(root, "previews")

    /** The glasses' bug reports. */
    val bugReports = DiskFile(root, "bugreports")

    private val _kept = MutableStateFlow(read())

    /** What is in the library, by capture handle. */
    val kept: StateFlow<Map<String, StagedMeta>> = _kept.asStateFlow()

    private val _dismissed = MutableStateFlow(
        if (dismissedFile.exists()) dismissedFile.text().lines().filter { it.isNotBlank() }.toSet() else emptySet(),
    )

    /** Captures the person deleted from the phone: their copy on the glasses is not offered again. */
    val dismissed: StateFlow<Set<String>> = _dismissed.asStateFlow()

    /** The folder of the capture [handle]. */
    fun folder(handle: String): DiskFile = DiskFile(captures, handle)

    /** [handle]'s folder is whole: it is in the library from now on. */
    fun put(handle: String, meta: StagedMeta) {
        DiskFile(folder(handle), META).put(meta.json())
        _kept.update { it + (handle to meta) }
    }

    /** [handle] leaves the library and is not offered again. */
    fun dismiss(handle: String) = monitor.locked {
        folder(handle).removeAll()
        _kept.update { it - handle }
        _dismissed.update { it + handle }
        root.mkdirs()
        dismissedFile.put(_dismissed.value.joinToString("\n"))
    }

    private fun read(): Map<String, StagedMeta> = captures.children().mapNotNull { dir ->
        runCatching { dir.getName() to StagedMeta.parse(DiskFile(dir, META).text()) }.getOrNull()
    }.toMap()

    companion object {
        /** In a capture's folder: the photo, or the video; a live photo's clip; the sensor logs; what the capture is. */
        const val PHOTO = "photo.heic"
        const val VIDEO = "video.mp4"
        const val CLIP = "clip.mp4"
        const val IMU = Staging.IMU
        const val FRAMES = Staging.FRAMES
        const val META = Staging.META

        /** Where airship spools a file while it arrives. */
        fun spool(): DiskFile = DiskFile(DiskFile(home(NSCachesDirectory)), "airship")

        /** Where the gallery's copy of a capture is made before it moves into the gallery. */
        fun scratch(): DiskFile = DiskFile(DiskFile(home(NSCachesDirectory)), "develop")

        /** The gallery: the copy of each capture a person sees, in the app's documents, as Android's album holds them. */
        fun gallery(): DiskFile = DiskFile(DiskFile(home(NSDocumentDirectory)), CaptureFolder.NAME)

        /** What the import recorded of each file it put in the [gallery], beside the library, as Android's gallery.json. */
        fun galleryRecords(): DiskFile = DiskFile(DiskFile(home(NSApplicationSupportDirectory)), "gallery.json")

        /** A gallery photo as it was before the darkroom first changed it. */
        fun unedited(): DiskFile = DiskFile(DiskFile(home(NSApplicationSupportDirectory)), "Unedited")

        private fun home(directory: ULong): String =
            NSSearchPathForDirectoriesInDomains(directory, NSUserDomainMask, true).firstOrNull() as? String ?: "."
    }
}

/**
 * Where an import lands on an iPhone: the pieces in staging, the capture as the glasses sent it in the [library], and
 * what the [gallery] shows, as Android's Assembly makes it.
 */
class LibraryShelf(private val library: CaptureLibrary, private val gallery: CaptureFolder? = null) : CaptureShelf {
    private lateinit var listener: CaptureShelf.Listener

    private val staged = Staging(
        library.staging,
        isKept = { it in library.kept.value },
        say = { listener.say(it) },
        onFailed = { handle, why -> listener.failed(handle, why) },
        finish = ::keep,
    )

    override val kept: StateFlow<Map<String, *>> get() = library.kept
    override val dismissed: StateFlow<Set<String>> get() = library.dismissed
    override val previews: DiskFile get() = library.previews

    override fun attach(listener: CaptureShelf.Listener) {
        this.listener = listener
    }

    override fun take(capture: Capture, assetId: String, file: DiskFile) = staged.take(capture, assetId, file)
    override fun hasMain(handle: String): Boolean = staged.hasMain(handle)
    override fun saveStragglers(olderThanMs: Long) = staged.saveStragglers(olderThanMs)

    /** A capture's pieces move into its folder of the library, each as it came. */
    private fun keep(dir: DiskFile) {
        val handle = dir.getName()
        val meta = StagedMeta.parse(DiskFile(dir, Staging.META).text())
        val folder = library.folder(handle).apply { mkdirs() }
        val video = meta.type == CaptureType.VIDEO
        val main = DiskFile(folder, if (video) CaptureLibrary.VIDEO else CaptureLibrary.PHOTO)
        DiskFile(dir, Staging.MAIN).moveOver(main)
        val clip = DiskFile(dir, Staging.MOTION).takeIf { !video && it.exists() }
        val savedClip = clip?.let { DiskFile(folder, CaptureLibrary.CLIP).also(it::moveOver) }
        for (log in listOf(Staging.IMU, Staging.FRAMES)) DiskFile(dir, log).takeIf { it.exists() }?.moveOver(DiskFile(folder, log))
        // A live photo whose clip never came is a photo.
        val type = if (meta.type == CaptureType.LIVE && clip == null) CaptureType.PHOTO else meta.type
        library.put(handle, StagedMeta(type, meta.takenAt, meta.landscape, meta.steadiness))
        dir.removeAll()
        val what = when (type) {
            CaptureType.VIDEO -> "video"
            CaptureType.LIVE -> "live photo"
            else -> "photo"
        }
        var keyFrameUs = -1L
        val shown = gallery?.let {
            runCatching {
                val (name, keyUs) = toGallery(it, handle, folder, type, meta)
                keyFrameUs = keyUs
                name
            }.getOrElse { e -> listener.say("The gallery did not take ${handle.take(8)}: ${e.message}"); null }
        }
        listener.say("Saved a $what: " + (shown ?: "captures/$handle"))
        listener.saved(handle)
        inPhotos(main, video, meta.takenAt, clip = savedClip.takeIf { type == CaptureType.LIVE }, keyFrameUs = keyFrameUs)
    }

    /**
     * The gallery's copy, as Android's Assembly makes it: a Motion Photo for a live photo, a JPEG for a photo, the MP4
     * for a video; and its record, with where in the clip the photo was taken. Gives the copy's name.
     */
    private fun toGallery(gallery: CaptureFolder, handle: String, folder: DiskFile, type: CaptureType, meta: StagedMeta): Pair<String, Long> {
        fun add(name: String, write: (DiskFile) -> Unit): String = add(gallery, name, meta.takenAt, write)
        if (type == CaptureType.VIDEO) {
            val name = add("$handle.mp4") { DiskFile(folder, CaptureLibrary.VIDEO).copyOver(it) }
            gallery.record(Kept(handle, name, type, meta.takenAt))
            return name to -1L
        }
        val still = DiskFile(folder, CaptureLibrary.PHOTO)
        val clip = DiskFile(folder, CaptureLibrary.CLIP).takeIf { type == CaptureType.LIVE && it.exists() }
        val frames = DiskFile(folder, CaptureLibrary.FRAMES).takeIf { it.exists() }?.let { frameRecords(it.head(it.length().toInt())) }.orEmpty()
        val developed = runCatching { checkNotNull(developStill(still, clip, meta.landscape, meta.takenAt)) { "ImageIO could not read it" } }.getOrElse { error ->
            // A photo this phone cannot develop still goes to the gallery, as the glasses' own HEIC.
            listener.say("Could not develop ${handle.take(8)} (${error.message}): saving the HEIC as it came")
            val name = add("$handle.heic") { still.copyOver(it) }
            gallery.record(Kept(handle, name, CaptureType.PHOTO, meta.takenAt))
            return name to -1L
        }
        val keyUs = developed.key?.second ?: -1L
        // The frame log has one record per clip frame, or a still's one record.
        val shutterNs = when {
            developed.key != null -> frames.getOrNull(developed.key.first)?.timeNs ?: 0
            frames.size == 1 -> frames[0].timeNs
            else -> 0
        }
        val clipBytes = clip?.let { it.head(it.length().toInt()) }
        val name = add("$handle.jpg") { file ->
            val sink = FileSink(file)
            try {
                sink.write(if (clipBytes != null) motionPhoto(developed.jpeg, clipBytes, keyUs) else developed.jpeg)
            } finally {
                sink.close()
            }
        }
        gallery.record(
            Kept(
                handle, name, if (clipBytes != null) CaptureType.LIVE else CaptureType.PHOTO, meta.takenAt,
                clipBytes = clipBytes?.size?.toLong() ?: 0, keyFrameUs = keyUs, shutterNs = shutterNs,
            ),
        )
        return name to keyUs
    }

    /** A file [write] makes, moved into [gallery] as taken at [takenAt]; its name there. */
    private fun add(gallery: CaptureFolder, name: String, takenAt: Long, write: (DiskFile) -> Unit): String {
        val made = DiskFile(CaptureLibrary.scratch().apply { mkdirs() }, name)
        try {
            write(made)
            return checkNotNull(gallery.add(made.getPath(), takenAt)) { "the file could not be moved" }
        } finally {
            if (made.exists()) made.delete()
        }
    }

    /** The phone's own gallery gets a copy, as on Android. */
    private fun inPhotos(file: DiskFile, video: Boolean, takenAt: Long, clip: DiskFile? = null, keyFrameUs: Long = -1L) =
        copyToPhotos(file, video, takenAt, clip, keyFrameUs, onNote = { listener.say("Photos: $it") }) { why ->
            if (why != null) listener.say("Photos did not take ${file.getPath().substringAfter("captures/")}: $why")
        }

    override fun saveLoose(file: DiskFile, video: Boolean): String {
        val now = currentTimeMillis()
        val handle = "loose-$now"
        val folder = library.folder(handle).apply { mkdirs() }
        val main = DiskFile(folder, if (video) CaptureLibrary.VIDEO else CaptureLibrary.PHOTO)
        file.copyOver(main)
        val type = if (video) CaptureType.VIDEO else CaptureType.PHOTO
        library.put(handle, StagedMeta(type, now, landscape = false, steadiness = 0))
        inPhotos(main, video, now)
        // As it came, as Android saves one.
        val shown = gallery?.let { g ->
            runCatching { add(g, handle + if (video) ".mp4" else ".heic", now) { main.copyOver(it) }.also { g.record(Kept(handle, it, type, now)) } }.getOrNull()
        }
        return shown ?: "captures/$handle"
    }

    /** Hears each bug report kept, with its file. */
    var onBugReport: ((DiskFile) -> Unit)? = null

    override fun keepBugReport(file: DiskFile): String {
        val name = "Visor_bugreport_" + NSDateFormatter().apply { dateFormat = "yyyyMMdd_HHmmss" }.stringFromDate(NSDate()) + ".zip"
        library.bugReports.mkdirs()
        val kept = DiskFile(library.bugReports, name)
        file.copyOver(kept)
        onBugReport?.invoke(kept)
        return "bugreports/$name"
    }
}
