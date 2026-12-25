package com.macedonga.visor.shared

import kotlinx.coroutines.launch
import androidx.compose.ui.graphics.ImageBitmap
import com.macedonga.visor.core.identity.look.GlassesLook
import com.macedonga.visor.core.media.Capture
import com.macedonga.visor.core.media.CaptureType
import com.macedonga.visor.core.media.ImportProblem
import com.macedonga.visor.gallery.GalleryItem
import com.macedonga.visor.gallery.PhoneItem
import com.macedonga.visor.core.session.LinkState
import com.macedonga.visor.home.BandLevel
import com.macedonga.visor.home.HomeModel
import com.macedonga.visor.home.ImportView
import com.macedonga.visor.home.PictureSource
import com.macedonga.visor.home.SeenBook
import com.macedonga.visor.home.SeenMemory
import com.macedonga.visor.home.Shot
import com.macedonga.visor.pairs.KnownPair
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/**
 * The home's model over a [Phone]: the link, the pairs, how Meta has each, what the glasses report, the band's battery,
 * the import of their media and what is saved of it. [momentDay] says when a moment was: "Yesterday, 18:42".
 */
class PhoneHome(private val phone: Phone, scope: CoroutineScope, private val momentDay: (at: Long, now: Long) -> String = { _, _ -> "" }) : HomeModel {
    override val state get() = phone.glasses
    override val running get() = phone.running
    override val stoppedByUser get() = phone.stoppedByUser
    override fun start() = phone.connect()
    override val current get() = phone.pair
    override val nearby: StateFlow<Boolean> = phone.glasses.map { it.link == LinkState.READY }.stateIn(scope, SharingStarted.Eagerly, false)
    override val paired: StateFlow<Boolean?> = phone.pairs.map { it.isNotEmpty() }.stateIn(scope, SharingStarted.Eagerly, phone.pairs.value.isNotEmpty())
    override val keyLost = MutableStateFlow(false)
    override val pairs: StateFlow<List<KnownPair>> =
        phone.pairs.map { all -> all.map { KnownPair(it.serial, "") } }.stateIn(scope, SharingStarted.Eagerly, phone.pairs.value.map { KnownPair(it.serial, "") })
    override val peeking = MutableStateFlow<String?>(null)

    init {
        // Every pair is shown as it is: its look, and Meta's picture of it.
        scope.launch {
            phone.pairs.collect { all ->
                all.forEach { phone.looks.want(it.serial) }
                phone.looks.wantPictures(all.map { it.serial })
            }
        }
    }
    override fun peek(serial: String) = Unit
    override fun stopPeek() = Unit
    override fun connect(serial: String) = phone.choose(serial)

    val memory = phone.seenMemory ?: SeenMemory(scope, phone.glasses, phone.pair, phone.seenKept, phone.settings)
    override val seen: SeenBook get() = memory
    override val naming = true
    override val look get() = phone.looks.look
    override val looks get() = phone.looks.all
    override val pictures get() = phone.looks.pictures
    override val firstName = MutableStateFlow<String?>(null)
    override val live: StateFlow<Boolean> = phone.live?.running ?: MutableStateFlow(false)
    // The band this phone owns for the pair in use, once it has said its battery.
    override val band: StateFlow<BandLevel?> = combine(phone.band.state, phone.band.owned, phone.pair) { band, owned, pair ->
        val level = band.battery
        if (level != null && owned.any { it.serial == band.serial && it.glasses == pair }) BandLevel(level, band.charging == true) else null
    }.stateIn(scope, SharingStarted.Eagerly, null)

    private val media = phone.media
    override val captures: StateFlow<List<Capture>> = media?.captures ?: MutableStateFlow(emptyList())
    override val fresh: StateFlow<List<Capture>> = media?.fresh ?: MutableStateFlow(emptyList())
    override val previews: StateFlow<Map<String, String>> = media?.previews ?: MutableStateFlow(emptyMap())
    override val previewPictures: PictureSource = media?.previewPictures ?: NoPictures
    override val importing: StateFlow<Boolean> = media?.importing ?: MutableStateFlow(false)
    override val importView: StateFlow<ImportView> = media?.importView ?: MutableStateFlow(ImportView())
    override val problem: StateFlow<ImportProblem?> = media?.problem ?: MutableStateFlow(null)
    override val overBluetooth: StateFlow<Boolean> = media?.overBluetooth ?: MutableStateFlow(false)
    override fun importAllNew() = media?.importAllNew() ?: Unit

    // What Visor saved, newest first, as Android's home reads its albums.
    private val saved: StateFlow<List<PhoneItem>> = phone.library.items.map { it.orEmpty().take(RECENT) }
        .stateIn(scope, SharingStarted.Eagerly, emptyList())
    override val moments: StateFlow<List<List<Shot>>> = saved.map { all -> moments(all.map { Shot(it.uri, it.video, it.takenAt) }) }
        .stateIn(scope, SharingStarted.Eagerly, emptyList())
    override val shotPictures: PictureSource = object : PictureSource {
        private fun item(key: String) = saved.value.firstOrNull { it.uri == key }?.let {
            GalleryItem(it.uri, if (it.video) CaptureType.VIDEO else CaptureType.PHOTO, it.takenAt, it, null, null)
        }

        override fun cached(key: String, px: Int) = item(key)?.let(phone.library.pictures::cachedThumb)
        override suspend fun load(key: String, px: Int) = item(key)?.let { phone.library.pictures.thumb(it, null) }
    }
    override val lastShotAt: StateFlow<Long?> = saved.map { it.firstOrNull()?.takenAt }.stateIn(scope, SharingStarted.Eagerly, null)
    override fun dayWords(at: Long, now: Long) = momentDay(at, now)

    override fun refresh() = phone.library.reload()
    override fun refreshDeviceState() = phone.refreshDeviceState()
}

/** Newest-first shots cut into moments wherever more than two hours passed between two, the newest [max], as on Android. */
private fun moments(shots: List<Shot>, max: Int = 5): List<List<Shot>> {
    val out = ArrayList<List<Shot>>()
    var start = 0
    for (i in 1..shots.size) {
        if (i == shots.size || shots[i - 1].takenAt - shots[i].takenAt > MOMENT_GAP_MS) {
            out += shots.subList(start, i)
            if (out.size == max) break
            start = i
        }
    }
    return out
}

private const val RECENT = 80
private const val MOMENT_GAP_MS = 2 * 60 * 60 * 1000L

private object NoPictures : PictureSource {
    override fun cached(key: String, px: Int): ImageBitmap? = null
    override suspend fun load(key: String, px: Int): ImageBitmap? = null
}
