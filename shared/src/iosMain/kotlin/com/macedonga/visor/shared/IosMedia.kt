package com.macedonga.visor.shared

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import com.macedonga.visor.core.connection.GlassesConnection
import com.macedonga.visor.core.connection.GlassesWifi
import com.macedonga.visor.core.connection.SessionHostFactory
import com.macedonga.visor.core.identity.IdentityStore
import com.macedonga.visor.core.media.AirshipReceiver
import com.macedonga.visor.core.media.CaptureFolder
import com.macedonga.visor.core.media.CaptureLibrary
import com.macedonga.visor.core.media.DiskFile
import com.macedonga.visor.core.media.ImportEngine
import com.macedonga.visor.core.media.ImportProblem
import com.macedonga.visor.core.media.LibraryShelf
import com.macedonga.visor.core.media.WifiAsk
import com.macedonga.visor.core.media.WifiLadder
import com.macedonga.visor.core.media.head
import com.macedonga.visor.home.ImportView
import com.macedonga.visor.home.PictureSource
import com.macedonga.visor.media.ImportAlone
import com.macedonga.visor.media.PhoneMedia
import com.macedonga.visor.media.followImport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Image

/**
 * The glasses' photos and videos on an iPhone: the import both phones run, over the networks an iPhone can be on with
 * the glasses, into the app's own library.
 */
class IosMedia(
    connection: GlassesConnection,
    store: IdentityStore,
    hosts: SessionHostFactory,
    airship: AirshipReceiver,
    /** The import's own library, and the gallery its captures go to. */
    library: CaptureLibrary,
    gallery: CaptureFolder,
    private val scope: CoroutineScope,
) : PhoneMedia {
    /** The networks an iPhone can be on with the glasses; the Live climbs them too. */
    val ladder = WifiLadder(connection, GlassesWifi(connection), accessoryJoin())
    internal val shelf = LibraryShelf(library, gallery)
    internal val engine = ImportEngine(connection, airship, store, hosts, ladder, shelf)

    override val captures get() = engine.captures
    override val fresh get() = engine.fresh
    override val previews: StateFlow<Map<String, String>> = engine.previews.map { files -> files.mapValues { it.value.getPath() } }
        .stateIn(scope, SharingStarted.Eagerly, emptyMap())
    override val importing get() = engine.importing
    override val importView = MutableStateFlow(ImportView())
    internal val byItself = IosImportAlone(connection, engine, ladder, scope)
    override val alone: ImportAlone get() = byItself

    // The person did not start an import that began on its own, so how it failed is only in the log.
    private var unasked: ImportProblem? = null
    override val problem: StateFlow<ImportProblem?> = combine(engine.problem, byItself.running) { problem, running ->
        if (running) unasked = problem
        problem.takeUnless { running || it === unasked }
    }.stateIn(scope, SharingStarted.Eagerly, null)
    override val overBluetooth get() = engine.overBluetooth
    override fun importAllNew() {
        ladder.unattended = false
        engine.importAllNew()
    }

    override val wifiAsk: StateFlow<WifiAsk?> get() = ladder.ask
    override fun useNetwork(name: String, password: String) = ladder.home(name, password)
    override fun useGlassesNetwork() = ladder.glassesNetwork()

    /** Runs with each stop the person asks for, so a Live waiting on the ladder's question stops too. */
    var onStop: () -> Unit = {}

    override fun stopImport() {
        scope.launch { engine.stop() }
        onStop()
    }

    /** The import's own account of what it does, for the event log. */
    val notes get() = engine.notes

    /** Forget what the import kept for the pair [serial]. */
    fun forget(serial: String) = ladder.forget(serial)

    // The glasses' small JPEGs, decoded once each. Read and written on the main thread only.
    private val decoded = HashMap<String, ImageBitmap>()

    override val previewPictures = object : PictureSource {
        override fun cached(key: String, px: Int): ImageBitmap? = decoded[key]

        override suspend fun load(key: String, px: Int): ImageBitmap? {
            decoded[key]?.let { return it }
            val picture = withContext(Dispatchers.IO) {
                runCatching { DiskFile(key).let { Image.makeFromEncoded(it.head(it.length().toInt())).toComposeImageBitmap() } }.getOrNull()
            } ?: return null
            decoded[key] = picture
            return picture
        }
    }

    init {
        scope.launch { followImport(engine.importing, engine.fresh, engine.transfers, connection.state, importView) }
    }
}
