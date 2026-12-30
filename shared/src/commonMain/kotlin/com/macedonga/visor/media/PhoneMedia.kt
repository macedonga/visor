package com.macedonga.visor.media

import com.macedonga.visor.core.connection.GlassesState
import com.macedonga.visor.core.media.Capture
import com.macedonga.visor.core.media.ImportProblem
import com.macedonga.visor.core.media.Transfer
import com.macedonga.visor.core.media.WifiAsk
import com.macedonga.visor.core.session.LinkState
import com.macedonga.visor.home.ImportView
import com.macedonga.visor.home.PictureSource
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull

/** The glasses' photos and videos as a phone brings them: what the home shows of an import, and what the import asks. */
interface PhoneMedia {
    val captures: StateFlow<List<Capture>>

    /** The captures this phone has not got. */
    val fresh: StateFlow<List<Capture>>

    /** Each preview's file, by its asset. */
    val previews: StateFlow<Map<String, String>>
    val previewPictures: PictureSource
    val importing: StateFlow<Boolean>
    val importView: StateFlow<ImportView>
    val problem: StateFlow<ImportProblem?>
    val overBluetooth: StateFlow<Boolean>
    fun importAllNew()

    /** What the import waits on the person for; null while it needs nothing. */
    val wifiAsk: StateFlow<WifiAsk?>

    /** The answer to [WifiAsk.Home]: the network this phone is on, open when [password] is empty. */
    fun useNetwork(name: String, password: String)

    /** The other answer to [WifiAsk.Home]: the glasses' own network. */
    fun useGlassesNetwork()

    /** Ends the import under way. */
    fun stopImport()

    /** The import that starts on its own, and what stays on the glasses; null where another page has them. */
    val alone: ImportAlone? get() = null
}

/** What an import that starts on its own still needs. */
enum class AloneNeeds { NOTHING, ONE_BY_HAND, SAME_WIFI }

/** Imports with Visor open and the glasses charging, which ask the person nothing, and whether captures stay on the glasses. */
interface ImportAlone {
    val on: StateFlow<Boolean>
    val keep: StateFlow<Boolean>
    val running: StateFlow<Boolean>
    fun set(on: Boolean)
    fun setKeep(on: Boolean)
    fun needs(): AloneNeeds

    /** Whether the home or the gallery is on screen: under a settings page the rows would lock while it runs. */
    var welcome: Boolean
}

/**
 * Keeps [view] as the home shows an import: what was waiting when it began, how far it is, a moment at the end, and
 * the wait for Bluetooth after. Runs until cancelled.
 */
suspend fun followImport(
    importing: StateFlow<Boolean>,
    fresh: StateFlow<List<Capture>>,
    transfers: StateFlow<List<Transfer>>,
    glasses: StateFlow<GlassesState>,
    view: MutableStateFlow<ImportView>,
) {
    var imported = false
    importing.collectLatest { on ->
        if (on) {
            imported = true
            val set = fresh.value
            val total = set.size.coerceAtLeast(1)
            view.value = ImportView(set)
            // Done captures plus the share of the one in flight, never going back.
            combine(fresh, transfers) { waiting, moving ->
                val size = moving.sumOf { it.size }
                val file = if (size > 0) moving.sumOf { it.received }.toFloat() / size else 0f
                (((total - waiting.size).coerceIn(0, total) + file) / total).coerceIn(0f, 1f)
            }.first { p ->
                view.update { it.copy(progress = maxOf(it.progress, p)) }
                view.value.progress >= 1f
            }
            delay(DONE_HOLD_MS)
            view.update { it.copy(finished = true) }
        } else if (imported) {
            // Importing drops Bluetooth on purpose: until it is back the glasses still count as here.
            view.update { it.copy(progress = 0f, finished = false, settling = true) }
            withTimeoutOrNull(SETTLE_MS) { glasses.first { it.link == LinkState.READY } }
            view.update { it.copy(settling = false) }
        }
    }
}

private const val SETTLE_MS = 25_000L
private const val DONE_HOLD_MS = 2_000L
