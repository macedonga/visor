package com.macedonga.visor.shared

import com.macedonga.visor.band.BandBook
import com.macedonga.visor.band.BandErrand
import com.macedonga.visor.band.BandLink
import com.macedonga.visor.band.BandPair
import com.macedonga.visor.band.BandPeers
import com.macedonga.visor.band.BandRecord
import com.macedonga.visor.band.BandSetup
import com.macedonga.visor.band.BandState
import com.macedonga.visor.band.PairedBand
import com.macedonga.visor.band.ShareState
import com.macedonga.visor.core.connection.GlassesConnection
import com.macedonga.visor.core.connection.GlassesState
import com.macedonga.visor.core.protocol.Band
import com.macedonga.visor.display.GesturesModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/** The Neural Band as its rows and its setup step see it: the Display's hold on it, and the phone's own. */
interface BandModel {
    val glasses: StateFlow<GlassesState>
    val pair: StateFlow<String?>

    /** The bands the Display has paired, null until it has said. */
    val paired: StateFlow<List<PairedBand>?>
    val pairing: StateFlow<BandPair.Status>
    val setup: StateFlow<BandSetup.Status>

    /** The bands this phone owns. */
    val owned: StateFlow<List<BandRecord>>
    val state: StateFlow<BandState>
    val shared: StateFlow<Boolean>
    val sharing: StateFlow<ShareState>

    /** Asks the Display again which bands it has paired. */
    suspend fun refresh()
    fun pairBand()
    fun resetPair()
    fun setUp()
    fun share(on: Boolean)
    suspend fun setWrist(left: Boolean): BandErrand
    suspend fun vibrate(): BandErrand
}

/** [BandModel] over the band's common code, which both phones run. */
class LinkedBand(
    private val connection: GlassesConnection,
    private val link: BandLink,
    private val pairs: BandPair,
    private val setups: BandSetup,
    private val peers: BandPeers,
    bands: BandBook,
) : BandModel {
    override val glasses: StateFlow<GlassesState> = connection.state
    override val pair: StateFlow<String?> = connection.pair
    override val paired: StateFlow<List<PairedBand>?> = peers.bands
    override val pairing: StateFlow<BandPair.Status> = pairs.status
    override val setup: StateFlow<BandSetup.Status> = setups.status
    override val owned: StateFlow<List<BandRecord>> = bands.all
    override val state: StateFlow<BandState> = link.state
    override val shared: StateFlow<Boolean> = link.shared
    override val sharing: StateFlow<ShareState> = link.shareState

    override suspend fun refresh() {
        peers.refresh()
    }

    override fun pairBand() = pairs.start()
    override fun resetPair() = pairs.reset()
    override fun setUp() = setups.start()
    override fun share(on: Boolean) = link.share(on)
    override suspend fun setWrist(left: Boolean): BandErrand = link.setWrist(left)
    override suspend fun vibrate(): BandErrand = link.vibrate()
}

/** The gestures page over the band's link: the band comes to the phone while a lesson is open. */
class LinkedGestures(private val link: BandLink, bands: BandBook, pair: StateFlow<String?>, scope: CoroutineScope) : GesturesModel {
    override val setUp: StateFlow<Boolean> = combine(bands.all, pair) { all, p -> all.any { it.glasses == p } }
        .stateIn(scope, SharingStarted.Eagerly, bands.all.value.any { it.glasses == pair.value })
    override val listening: StateFlow<Boolean> = link.state.map { it.gestures }.stateIn(scope, SharingStarted.Eagerly, link.state.value.gestures)
    override val gestures: Flow<Band.Gesture> = link.gestures
    override fun startLesson() = link.startLesson()
    override fun endLesson() = link.endLesson()
}
