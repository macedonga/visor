package com.macedonga.visor.shared

import com.macedonga.visor.band.BandErrand
import com.macedonga.visor.band.BandPair
import com.macedonga.visor.band.BandRecord
import com.macedonga.visor.band.BandSetup
import com.macedonga.visor.band.BandState
import com.macedonga.visor.band.PairedBand
import com.macedonga.visor.band.ShareState
import com.macedonga.visor.core.connection.GlassesState
import com.macedonga.visor.core.session.LinkState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/**
 * A band made of nothing. On "band" it is set up here and on the Display's wrist; on "bandpair" the Display has none
 * and the pairing is reaching it; elsewhere there is none yet.
 */
internal class FakeBand(scene: String, override val glasses: StateFlow<GlassesState>, glassesSerial: String) : BandModel {
    private val owns = scene == "band"
    override val pair: StateFlow<String?> = MutableStateFlow(glassesSerial)
    override val paired = MutableStateFlow<List<PairedBand>?>(if (owns) listOf(PairedBand(connected = true)) else emptyList())
    override val pairing = MutableStateFlow<BandPair.Status>(if (scene == "bandpair") BandPair.Status.Running(BandPair.Step.BAND) else BandPair.Status.Idle)
    override val setup = MutableStateFlow<BandSetup.Status>(BandSetup.Status.Idle)
    override val owned = MutableStateFlow(if (owns) listOf(BandRecord(SERIAL, "band", null, glassesSerial)) else emptyList())
    override val state = MutableStateFlow(
        if (owns) BandState(SERIAL, LinkState.READY, battery = 64, charging = false, leftHanded = false, protocol = 2, firmware = 72025890058000080) else BandState(),
    )
    override val shared = MutableStateFlow(false)
    override val sharing = MutableStateFlow<ShareState>(ShareState.Off)

    override suspend fun refresh() = Unit
    override fun pairBand() {
        pairing.value = BandPair.Status.Running(BandPair.Step.SETUP)
    }

    override fun resetPair() {
        if (pairing.value !is BandPair.Status.Running) pairing.value = BandPair.Status.Idle
    }

    override fun setUp() = Unit
    override fun share(on: Boolean) {
        shared.value = on
        sharing.value = if (on) ShareState.On else ShareState.Off
    }

    override suspend fun setWrist(left: Boolean): BandErrand {
        state.update { it.copy(leftHanded = left) }
        return BandErrand.DONE
    }

    override suspend fun vibrate(): BandErrand = BandErrand.DONE

    private companion object {
        const val SERIAL = "1B0000000000BB"
    }
}
