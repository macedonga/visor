@file:OptIn(KitInternal::class)

package com.macedonga.visor.computers

import com.macedonga.visor.band.BandBook
import com.macedonga.visor.band.BandRecord
import com.macedonga.visor.core.connection.CAMERA_VIDEO_STARTED
import com.macedonga.visor.core.connection.GlassesConnection
import com.macedonga.visor.core.connection.GlassesInput as GlassesTouch
import com.macedonga.visor.core.connection.GlassesState
import com.macedonga.visor.core.connection.HINGE_CLOSED
import com.macedonga.visor.core.connection.Shutter
import com.macedonga.visor.core.connection.VideoKind as GlassesVideoKind
import com.macedonga.visor.core.connection.isDisplayProduct
import com.macedonga.visor.core.connection.parseBuild
import com.macedonga.visor.core.connection.productId
import com.macedonga.visor.core.connection.productName
import com.macedonga.visor.core.identity.look.GlassesLook as MetaLook
import com.macedonga.visor.core.media.Capture as GlassesCapture
import com.macedonga.visor.core.media.CaptureType as GlassesCaptureType
import com.macedonga.visor.core.media.ImportEngine
import com.macedonga.visor.core.media.Kept
import com.macedonga.visor.core.media.LiveStream
import com.macedonga.visor.core.protocol.currentTimeMillis
import com.macedonga.visor.core.session.LinkState
import com.macedonga.visor.home.PairSeen
import com.macedonga.visor.home.SeenBook
import com.macedonga.visor.kit.KitException
import com.macedonga.visor.kit.protocol.Capture
import com.macedonga.visor.kit.protocol.CaptureFailure
import com.macedonga.visor.kit.protocol.CaptureProgress
import com.macedonga.visor.kit.protocol.CaptureType
import com.macedonga.visor.kit.protocol.ErrorCode
import com.macedonga.visor.kit.protocol.Failure
import com.macedonga.visor.kit.protocol.GlassesInput
import com.macedonga.visor.kit.protocol.GlassesLook
import com.macedonga.visor.kit.protocol.GlassesPair
import com.macedonga.visor.kit.protocol.GlassesStatus
import com.macedonga.visor.kit.protocol.InputAction
import com.macedonga.visor.kit.protocol.InputSource
import com.macedonga.visor.kit.protocol.KitInternal
import com.macedonga.visor.kit.protocol.Link
import com.macedonga.visor.kit.protocol.ThermalLevel
import com.macedonga.visor.kit.protocol.VideoKind
import com.macedonga.visor.kit.server.Caller
import com.macedonga.visor.pairs.KnownPair
import com.macedonga.visor.pairs.LookBook
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull

/** The pairs a phone keeps, as the kit's routes ask for them. */
interface PairShelf {
    /** Every pair set up, a debug build's demo pair too. */
    val all: StateFlow<List<KnownPair>>

    /** Reads the pairs if the phone has not yet; quick when it has. */
    suspend fun read()

    /** Makes [serial] the pair the phone connects to. */
    fun connect(serial: String)
}

/**
 * What the VDK's glasses, camera and capture routes answer, the same on both phones: the state, the pairs, the
 * shutter and the import. [kept] is a capture in the phone's gallery by handle; [wake] asks the link to come back.
 */
open class GlassesAnswers(
    private val connection: GlassesConnection,
    private val shutter: Shutter,
    private val media: ImportEngine,
    private val live: LiveStream?,
    private val seen: SeenBook,
    private val pairs: PairShelf,
    private val looks: LookBook,
    private val bands: BandBook,
    private val kept: (String) -> Kept?,
    private val wake: () -> Unit,
) {
    /** The state once Visor knows whether it has glasses: just after a start, its store is still being read. */
    suspend fun known(): GlassesState =
        withTimeoutOrNull(READ_MS) { connection.state.first { it.target != null || it.noGlasses } } ?: connection.state.value

    fun status(state: GlassesState): GlassesStatus {
        val target = state.target ?: return GlassesStatus(paired = false, link = Link.DISCONNECTED)
        val device = state.device
        val battery = device?.battery
        val product = productId(state.info?.build) ?: seen.product.value
        return GlassesStatus(
            paired = true,
            link = kitLink(state.link),
            // The name Meta sells it under; the codename the glasses give only for a model with none known.
            model = productName(product) ?: state.info?.model?.ifEmpty { null },
            name = seen.seen.value[target.serial]?.name,
            serial = target.serial,
            firmware = parseBuild(state.info?.build)?.firmware?.ifEmpty { null },
            display = product?.let(::isDisplayProduct),
            battery = battery?.percent?.toInt(),
            charging = battery?.charging,
            worn = device?.worn,
            folded = device?.hinge?.let { it == HINGE_CLOSED },
            recording = device?.camera?.let { it == CAMERA_VIDEO_STARTED },
            caseBattery = device?.case?.takeIf { it.known && it.present }?.percent,
            thermal = device?.thermal?.health?.takeIf { it != "UNKNOWN" }?.let { ThermalLevel(it.lowercase()) },
            throttling = device?.thermal?.throttling,
        )
    }

    // Not before Visor has read its store: until then, no pair reads the same as none set up.
    // The name and the product are read from the store, not from the state: a rename tells on its own.
    fun statusChanges(): Flow<GlassesStatus> =
        combine(connection.state.filter { it.target != null || it.noGlasses }, seen.seen, seen.product) { state, _, _ ->
            status(state)
        }.distinctUntilChanged()

    // Visor reads its pairs from the identity store when its home first asks; after a fresh start, the kit asks.
    suspend fun readPairs() = pairs.read()

    suspend fun pairsNow(): List<GlassesPair> {
        readPairs()
        val pair = connection.pair.value
        val link = connection.state.value.link
        return pairs.all.value.filterNot { it.demo }.map {
            pair(it, pair, link, seen.seen.value[it.serial], looks.all.value[it.serial], bands.all.value)
        }
    }

    fun pairChanges(): Flow<List<GlassesPair>> {
        val active = combine(connection.pair, connection.state.map { it.link }) { pair, link -> pair to link }
        return combine(pairs.all, seen.seen, looks.all, bands.all, active) { all, seen, looks, bands, (pair, link) ->
            all.filterNot { it.demo }.map { pair(it, pair, link, seen[it.serial], looks[it.serial], bands) }
        }.onStart { readPairs() }.distinctUntilChanged()
    }

    private fun pair(pair: KnownPair, active: String?, link: LinkState, seen: PairSeen?, look: MetaLook?, bands: List<BandRecord>) = GlassesPair(
        serial = pair.serial,
        name = seen?.name,
        active = pair.serial == active,
        link = if (pair.serial == active) kitLink(link) else Link.DISCONNECTED,
        product = seen?.product,
        display = seen?.product?.let(::isDisplayProduct),
        look = look?.let { GlassesLook(it.style, it.styleName, it.color, it.colorName, it.lens, it.lensName, it.size) },
        battery = seen?.glasses,
        caseBattery = seen?.case,
        lastSeen = seen?.at?.takeIf { it > 0 },
        band = bands.firstOrNull { it.glasses == pair.serial }?.serial,
    )

    /** Makes [serial] the active pair, as the person's pick on the home does, and answers once Visor has switched. */
    suspend fun select(serial: String): GlassesPair {
        readPairs()
        if (pairs.all.value.none { it.serial == serial && !it.demo }) {
            throw KitException(ErrorCode.INVALID_PARAMS, "Visor has no pair $serial set up.", reason = "not_found")
        }
        if (serial != connection.pair.value) {
            if (live?.usingWifi == true || media.importing.value) throw KitException(ErrorCode.BUSY, "A Live view or an import holds the glasses.")
            pairs.connect(serial)
            withTimeoutOrNull(SWITCH_MS) { connection.pair.first { it == serial } }
                ?: throw KitException(ErrorCode.TIMEOUT, "Visor did not switch to $serial.")
        }
        return pairsNow().first { it.serial == serial }
    }

    /** Waits for the glasses when they are not connected, as Developer mode's intents do; not for long. */
    suspend fun ready() {
        if (connection.state.value.link == LinkState.READY) return
        runCatching { wake() }
        withTimeoutOrNull(WAKE_MS) { connection.state.first { it.link == LinkState.READY } }
            ?: throw KitException(ErrorCode.NOT_CONNECTED, "The glasses are not connected.")
    }

    suspend fun videoStart(kind: VideoKind) {
        val wanted = GlassesVideoKind.entries.firstOrNull { it.wire == kind.id }
            ?: throw KitException(ErrorCode.INVALID_PARAMS, "The glasses film ${VideoKind.VIDEO} or ${VideoKind.HYPERLAPSE}, not $kind.")
        ready()
        if (!shutter.video(wanted)) throw KitException(ErrorCode.TIMEOUT, "The glasses did not start the video.")
    }

    suspend fun videoStop() {
        ready()
        if (!shutter.stop()) throw KitException(ErrorCode.TIMEOUT, "The glasses did not stop the video.")
    }

    suspend fun photo(caller: Caller, import: Boolean): Capture {
        ready()
        if (connection.state.value.device?.camera == CAMERA_VIDEO_STARTED) throw KitException(ErrorCode.BUSY, "The glasses are recording a video.")
        val known = media.captures.value.mapTo(HashSet()) { it.handle }
        val taken = coroutineScope {
            // Watching before the shutter, so a quick photo is not missed.
            val listed = async(start = CoroutineStart.UNDISPATCHED) {
                media.captures.map { list -> list.firstOrNull { it.handle !in known && it.isMedia } }.filterNotNull().first()
            }
            if (!shutter.photo()) {
                listed.cancel()
                throw KitException(ErrorCode.TIMEOUT, "The glasses did not take the photo.")
            }
            withTimeoutOrNull(LIST_MS) { listed.await() } ?: run {
                listed.cancel()
                throw KitException(ErrorCode.TIMEOUT, "The photo did not show up on the glasses.")
            }
        }
        return if (import) import(caller, taken.handle) else capture(caller, taken)
    }

    suspend fun captures(caller: Caller): List<Capture> {
        ready()
        return media.captures.value.filter { it.isNew && it.isMedia }.map { capture(caller, it) }
    }

    suspend fun import(caller: Caller, id: String): Capture {
        val kept = kept(id)
        val listed = media.captures.value.firstOrNull { it.handle == id }
        if (kept != null && listed?.isNew != true) return capture(caller, kept)
        ready()
        val capture = listed ?: run {
            // Just connected, or just taken: the list may not have it yet.
            media.refresh()
            withTimeoutOrNull(LIST_MS) { media.captures.map { list -> list.firstOrNull { it.handle == id } }.filterNotNull().first() }
        }
        if (capture == null || !capture.isMedia) throw KitException(ErrorCode.FAILED, "The glasses have no capture $id.", reason = "not_found")
        val done = withTimeoutOrNull(IMPORT_MS) {
            coroutineScope {
                val imported = async(start = CoroutineStart.UNDISPATCHED) { media.imported.first { it == id } }
                val failed = async(start = CoroutineStart.UNDISPATCHED) { media.problem.filterNotNull().first { id in it.handles } }
                media.import(listOf(capture))
                select {
                    imported.onAwait { null }
                    failed.onAwait { it }
                }.also {
                    imported.cancel()
                    failed.cancel()
                }
            }?.let { problem -> throw KitException(ErrorCode.FAILED, "The import of $id failed.", reason = problem.kind.name.lowercase()) }
            kept(id)
        } ?: throw KitException(ErrorCode.TIMEOUT, "The import of $id did not finish in time.")
        return capture(caller, done)
    }

    fun available(caller: Caller): Flow<Capture> = flow {
        val told = HashSet<String>()
        media.captures.collect { list ->
            for (capture in list) if (capture.isNew && capture.isMedia && told.add(capture.handle)) emit(capture(caller, capture))
        }
    }

    fun progress(): Flow<CaptureProgress> = flow {
        val shown = HashMap<String, Int>()
        media.transfers.collect { transfers ->
            for (t in transfers) {
                // The photo or the video itself; the pieces that come with it are small.
                val capture = media.captures.value.firstOrNull { it.main?.id == t.uuid } ?: continue
                val percent = if (t.size > 0) (t.received * 100 / t.size).toInt() else 0
                if (shown.put(capture.handle, percent) != percent) emit(CaptureProgress(capture.handle, t.received, t.size))
            }
        }
    }

    fun imported(caller: Caller): Flow<Capture> = media.imported.mapNotNull { kept(it)?.let { kept -> capture(caller, kept) } }

    fun failures(): Flow<CaptureFailure> = flow {
        val told = HashSet<String>()
        media.problem.collect { problem ->
            // Each import starts without a problem: what fails in it is new.
            if (problem == null) return@collect told.clear()
            for (handle in problem.handles) {
                if (!told.add(handle)) continue
                val failure = Failure(ErrorCode.FAILED, "The import of $handle failed.", reason = problem.kind.name.lowercase())
                emit(CaptureFailure(handle, failure))
            }
        }
    }

    private fun capture(caller: Caller, capture: GlassesCapture): Capture =
        kept(capture.handle)?.takeUnless { capture.isNew }?.let { capture(caller, it) }
            ?: Capture(capture.handle, kitType(capture.type), capture.takenAtMillis, capture.main?.size)

    /** A capture in the gallery, which the caller may now read. */
    private fun capture(caller: Caller, kept: Kept): Capture {
        share(caller, kept)
        return Capture(kept.handle, kitType(kept.type), kept.takenAt, uri = kept.uri)
    }

    /** Lets [caller], an app on this phone, read [kept] without a permission of its own. */
    protected open fun share(caller: Caller, kept: Kept) = Unit

    private fun kitType(type: GlassesCaptureType) = when (type) {
        GlassesCaptureType.PHOTO -> CaptureType.PHOTO
        GlassesCaptureType.LIVE -> CaptureType.LIVE
        GlassesCaptureType.VIDEO -> CaptureType.VIDEO
        GlassesCaptureType.OTHER -> CaptureType("other")
    }

    private companion object {
        const val WAKE_MS = 20_000L
        const val SWITCH_MS = 5_000L
        const val READ_MS = 3_000L
        const val LIST_MS = 15_000L
        const val IMPORT_MS = 10 * 60_000L
    }
}

fun kitLink(link: LinkState) = when (link) {
    LinkState.READY -> Link.CONNECTED
    LinkState.DISCONNECTED, LinkState.LOST -> Link.DISCONNECTED
    else -> Link.CONNECTING
}

/** A press or touch the glasses pushed on svc28, as the kit names it. */
fun kitInput(input: GlassesTouch): GlassesInput {
    val source = when (input.source) {
        "captouch" -> InputSource.TOUCHPAD
        "capture_button" -> InputSource.CAPTURE_BUTTON
        else -> InputSource.ACTION_BUTTON
    }
    val action = when (input.action) {
        "SINGLE_TAP" -> InputAction.TAP
        "PRESENCE_TOUCHED" -> InputAction.TOUCH
        "PRESENCE_CLEAR", "SHORT_PRESS_UP" -> InputAction.RELEASE
        "SHORT_PRESS_DOWN" -> InputAction.PRESS
        "LONG_PRESS_UP" -> InputAction.LONG_RELEASE
        "VERY_VERY_LONG_PRESS_UP" -> InputAction("very_very_long_release")
        else -> InputAction(input.action.lowercase())
    }
    return GlassesInput(source, action, currentTimeMillis())
}
