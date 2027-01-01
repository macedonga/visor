package com.macedonga.visor.home

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.navigationBarsIgnoringVisibility
import androidx.compose.foundation.layout.tappableElementIgnoringVisibility
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.macedonga.visor.band.BandLink
import com.macedonga.visor.band.Bands
import com.macedonga.visor.connection.GlassesService
import com.macedonga.visor.core.connection.GlassesConnection
import com.macedonga.visor.core.media.Albums
import com.macedonga.visor.core.media.LiveStream
import com.macedonga.visor.core.media.MediaImport
import com.macedonga.visor.core.session.LinkState
import com.macedonga.visor.core.transport.LeKeeper
import com.macedonga.visor.display.DisplayShelf
import com.macedonga.visor.display.DisplayTool
import com.macedonga.visor.gallery.Images
import com.macedonga.visor.gallery.rememberImportGate
import com.macedonga.visor.pairs.Looks
import com.macedonga.visor.pairs.Pairs
import com.macedonga.visor.settings.Need
import com.macedonga.visor.settings.openAppPage
import com.macedonga.visor.ui.allows
import com.macedonga.visor.update.REPO_URL
import com.macedonga.visor.update.StarAsk
import com.macedonga.visor.update.StarSheet
import com.macedonga.visor.update.openLink
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** The home's model on Android: the services the app keeps. */
@HiltViewModel
class HomeViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val albums: Albums,
    private val connection: GlassesConnection,
    liveStream: LiveStream,
    private val media: MediaImport,
    keeper: LeKeeper,
    looksBook: Looks,
    lastSeen: LastSeen,
    private val pairBook: Pairs,
    bandLink: BandLink,
    bands: Bands,
    val star: StarAsk,
) : ViewModel(), HomeModel {
    override val state get() = connection.state
    override val running get() = connection.running
    override val stoppedByUser get() = GlassesService.isOff(context)
    override fun start() = GlassesService.start(context)
    override val current get() = connection.pair

    /** The LE link is up: the glasses are right here, whatever RFCOMM says. */
    override val nearby = keeper.connected
    override val paired: StateFlow<Boolean?> = pairBook.stored.map { it?.isNotEmpty() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, pairBook.stored.value?.isNotEmpty())
    override val keyLost get() = pairBook.keyLost
    override val pairs get() = pairBook.all
    override val peeking get() = pairBook.peeking
    override fun peek(serial: String) = pairBook.peek(serial)
    override fun stopPeek() = pairBook.stopPeek()
    override fun connect(serial: String) = pairBook.connect(serial)

    override val seen: SeenBook = lastSeen
    override val naming get() = true
    override val look = looksBook.look
    override val looks = looksBook.all
    override val pictures = looksBook.pictures
    override val firstName = MutableStateFlow<String?>(null)
    override val live = liveStream.running
    override val band: StateFlow<BandLevel?> = combine(bandLink.state, bands.all, connection.pair) { band, all, pair ->
        val level = band.battery
        if (level != null && all.any { it.serial == band.serial && it.glasses == pair }) BandLevel(level, band.charging == true) else null
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    override val captures get() = media.captures
    override val fresh get() = media.fresh
    override val previews: StateFlow<Map<String, String>> = media.previews.map { files -> files.mapValues { it.value.path } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())
    override val previewPictures = object : PictureSource {
        override fun cached(key: String, px: Int) = Images.cached(Images.previewKey(File(key), px))
        override suspend fun load(key: String, px: Int) = Images.preview(File(key), px)
    }
    override val importing get() = media.importing
    override val importView = MutableStateFlow(ImportView())
    override val problem get() = media.problem
    override val overBluetooth get() = media.overBluetooth
    override fun importAllNew() = media.importAllNew()

    private val shots = MutableStateFlow<List<PhoneShot>>(emptyList())
    override val moments: StateFlow<List<List<Shot>>> = shots.map { all -> moments(all).map { moment -> moment.map { Shot(it.uri.toString(), it.video, it.takenAt) } } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    override val shotPictures = object : PictureSource {
        override fun cached(key: String, px: Int) = Images.cached(Images.thumbKey(Uri.parse(key), px))
        override suspend fun load(key: String, px: Int) = Images.thumb(context, Uri.parse(key), px)
    }
    override val lastShotAt: StateFlow<Long?> = shots.map { it.firstOrNull()?.takenAt }.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    override fun dayWords(at: Long, now: Long) = momentDay(context, at, now)

    init {
        // Whatever is saved shows up here as soon as it lands.
        viewModelScope.launch { media.saved.collect { shots.value = recentShots(context, albums) } }
        viewModelScope.launch {
            var imported = false
            media.importing.collectLatest { on ->
                if (on) {
                    imported = true
                    val set = media.fresh.value
                    val total = set.size.coerceAtLeast(1)
                    importView.value = ImportView(set)
                    // Done captures plus the share of the one in flight, never going back.
                    combine(media.fresh, media.transfers) { fresh, transfers ->
                        val size = transfers.sumOf { it.size }
                        val file = if (size > 0) transfers.sumOf { it.received }.toFloat() / size else 0f
                        (((total - fresh.size).coerceIn(0, total) + file) / total).coerceIn(0f, 1f)
                    }.first { p ->
                        importView.update { it.copy(progress = maxOf(it.progress, p)) }
                        importView.value.progress >= 1f
                    }
                    delay(DONE_HOLD_MS)
                    importView.update { it.copy(finished = true) }
                } else if (imported) {
                    // Importing drops Bluetooth on purpose: until it is back the glasses still count as here.
                    importView.update { it.copy(progress = 0f, finished = false, settling = true) }
                    withTimeoutOrNull(SETTLE_MS) { connection.state.first { it.link == LinkState.READY } }
                    importView.update { it.copy(settling = false) }
                }
            }
        }
    }

    override fun refresh() {
        viewModelScope.launch { shots.value = recentShots(context, albums) }
        viewModelScope.launch { firstName.value = ownerFirstName(context) }
        pairBook.refresh()
    }

    override fun refreshDeviceState() = connection.refreshDeviceState()
}

/** How long after an import the glasses count as here while Bluetooth comes back. */
private const val SETTLE_MS = 25_000L
/** Held at 100% this long, the import is done as far as anyone looking can tell, relinked or not. */
private const val DONE_HOLD_MS = 2_000L

/** The phone owner's own contact card, first word of the name; null without one or without the permission. */
suspend fun ownerFirstName(context: Context): String? = withContext(Dispatchers.IO) {
    if (!context.allows(Manifest.permission.READ_CONTACTS)) return@withContext null
    runCatching {
        context.contentResolver.query(
            ContactsContract.Profile.CONTENT_URI, arrayOf(ContactsContract.Profile.DISPLAY_NAME_PRIMARY), null, null, null,
        )?.use { c -> if (c.moveToFirst()) c.getString(0)?.trim()?.substringBefore(' ')?.takeIf { it.isNotEmpty() } else null }
    }.getOrNull()
}

/** The home on Android: the shared screen, with what only this phone can ask or open. */
@Composable
fun HomeRoute(
    returning: HomeReturn,
    onSetUp: () -> Unit,
    onChangeOwner: (address: String?) -> Unit,
    onMedia: () -> Unit,
    onLive: () -> Unit,
    onMetaAi: () -> Unit,
    onSettings: () -> Unit,
    onDisplayTool: (DisplayTool) -> Unit = {},
    model: HomeViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    HideGestureHandle()
    var allowed by remember { mutableStateOf(context.allows(Manifest.permission.BLUETOOTH_CONNECT)) }
    val activity = LocalActivity.current
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        allowed = context.allows(Manifest.permission.BLUETOOTH_CONNECT)
        // Refused for good, Android asks no more: Visor's own page is the way left.
        val connect = Manifest.permission.BLUETOOTH_CONNECT
        if (!allowed && result[connect] == false && activity?.shouldShowRequestPermissionRationale(connect) == false) openAppPage(context)
    }
    var metaAi by remember { mutableStateOf(metaAiInstalled(context)) }
    // Checked again on the way back, since allowing and uninstalling happen in the system's own pages.
    LifecycleResumeEffect(Unit) {
        allowed = context.allows(Manifest.permission.BLUETOOTH_CONNECT)
        metaAi = metaAiInstalled(context)
        onPauseOrDispose { }
    }
    val gate = rememberImportGate()
    HomeScreen(
        returning, model,
        HomeHost(
            allowed = allowed,
            onAllow = { ask.launch(Need.NEARBY.ask(context)) },
            metaAi = metaAi,
            onRemoveMetaAi = { openAppPage(context, META_AI_PACKAGE) },
            gate = gate,
            shelf = { modifier, display -> DisplayShelf(onDisplayTool, modifier, display) },
        ),
        onSetUp, onChangeOwner, onMedia, onLive, onMetaAi, onSettings,
    )

    // Once in a while, a few seconds into Home, the ask for a star.
    val paired by model.paired.collectAsStateWithLifecycle()
    val starDue by model.star.due.collectAsStateWithLifecycle()
    var starShown by remember { mutableStateOf(false) }
    LaunchedEffect(paired) { if (paired == true) model.star.opened() }
    LaunchedEffect(starDue) {
        if (starDue) {
            delay(STAR_DELAY_MS)
            starShown = true
        }
    }
    if (starShown && starDue) {
        StarSheet(
            onOk = {
                openLink(context, REPO_URL)
                model.star.never()
            },
            onLater = model.star::later,
            onNever = model.star::never,
        )
    }
}

/** The Meta AI app, the other app the glasses take as their owner. */
private const val META_AI_PACKAGE = "com.facebook.stella"

private fun metaAiInstalled(context: Context): Boolean = try {
    context.packageManager.getPackageInfo(META_AI_PACKAGE, 0)
    true
} catch (_: PackageManager.NameNotFoundException) {
    false
}

/** Under gesture navigation the home runs to the bottom edge with no handle; leaving it brings the handle back. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HideGestureHandle() {
    val view = LocalView.current
    val density = LocalDensity.current
    // A bar at the bottom that takes no taps is the gesture handle; the 3-button bar takes them.
    val gestures = WindowInsets.navigationBarsIgnoringVisibility.getBottom(density) > 0 &&
        WindowInsets.tappableElementIgnoringVisibility.getBottom(density) == 0
    LifecycleResumeEffect(view, gestures) {
        val window = (view.context as? Activity)?.window
        val bars = window?.let { WindowCompat.getInsetsController(it, view) }
        if (gestures) {
            bars?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            bars?.hide(WindowInsetsCompat.Type.navigationBars())
        }
        onPauseOrDispose { bars?.show(WindowInsetsCompat.Type.navigationBars()) }
    }
}

private const val STAR_DELAY_MS = 4_000L
