package com.macedonga.visor.setup

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.macedonga.visor.band.BandErrand
import com.macedonga.visor.band.BandPair
import com.macedonga.visor.core.design.Visor
import com.macedonga.visor.res.*
import com.macedonga.visor.res.Res
import com.macedonga.visor.settings.Pills
import com.macedonga.visor.settings.Spinner
import com.macedonga.visor.settings.WidePill
import com.macedonga.visor.settings.errandProblem
import com.macedonga.visor.settings.pairWords
import com.macedonga.visor.shared.BandModel
import com.macedonga.visor.ui.asHeading
import com.macedonga.visor.ui.stringResource
import kotlinx.coroutines.launch

/** The Display's band in the setup: owned by this phone, paired with the glasses, then the wrist. Later leaves it for Settings. */
@Composable
fun BandStep(band: BandModel, finish: () -> Unit, modifier: Modifier) {
    val colors = Visor.colors
    val status by band.pairing.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var wrist by remember { mutableStateOf<Boolean?>(null) }
    var wristBusy by remember { mutableStateOf(false) }
    var wristProblem by remember { mutableStateOf<BandErrand?>(null) }
    Column(modifier, verticalArrangement = Arrangement.Bottom) {
        when (val s = status) {
            BandPair.Status.Done -> {
                Text(stringResource(Res.string.onboard_band_done), style = Visor.type.title, color = colors.textPrimary, modifier = Modifier.asHeading())
                Text(stringResource(Res.string.onboard_band_wrist), style = Visor.type.body, color = colors.textSecondary, modifier = Modifier.padding(top = 10.dp))
                fun pick(left: Boolean) {
                    if (wristBusy) return
                    wristBusy = true
                    wristProblem = null
                    scope.launch {
                        val outcome = band.setWrist(left)
                        if (outcome == BandErrand.DONE) wrist = left else wristProblem = outcome
                        wristBusy = false
                    }
                }
                Row(Modifier.padding(top = 18.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Pills(listOf(true to stringResource(Res.string.band_left), false to stringResource(Res.string.band_right)), wrist, on = Visor.colors.raised) { left -> pick(left) }
                    if (wristBusy) Spinner()
                }
                errandProblem(wristProblem)?.let {
                    Text(it, style = Visor.type.label, color = colors.textTertiary, modifier = Modifier.padding(top = 10.dp))
                }
                Spacer(Modifier.height(32.dp))
                WidePill(stringResource(Res.string.onboard_open), finish, Modifier.fillMaxWidth(), enabled = !wristBusy)
            }
            is BandPair.Status.Failed -> {
                Text(stringResource(Res.string.onboard_band_failed), style = Visor.type.title, color = colors.textPrimary, modifier = Modifier.asHeading())
                Text(pairWords(s).orEmpty(), style = Visor.type.body, color = colors.textSecondary, modifier = Modifier.padding(top = 10.dp))
                Spacer(Modifier.height(32.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    WidePill(stringResource(Res.string.onboard_band_later), finish, quiet = true)
                    Spacer(Modifier.width(12.dp))
                    WidePill(stringResource(Res.string.try_again), band::pairBand, Modifier.weight(1f))
                }
            }
            is BandPair.Status.Running -> {
                Text(stringResource(Res.string.onboard_band_title), style = Visor.type.title, color = colors.textPrimary, modifier = Modifier.asHeading())
                Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Spinner()
                    Text(pairWords(s).orEmpty(), style = Visor.type.body, color = colors.textSecondary, modifier = Modifier.padding(start = 12.dp))
                }
                Text(stringResource(Res.string.onboard_band_keep_close), style = Visor.type.label, color = colors.textTertiary, modifier = Modifier.padding(top = 14.dp))
            }
            BandPair.Status.Idle -> {
                Text(stringResource(Res.string.onboard_band_title), style = Visor.type.title, color = colors.textPrimary, modifier = Modifier.asHeading())
                Text(stringResource(Res.string.onboard_band_body), style = Visor.type.body, color = colors.textSecondary, modifier = Modifier.padding(top = 10.dp))
                Spacer(Modifier.height(32.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    WidePill(stringResource(Res.string.onboard_band_later), finish, quiet = true)
                    Spacer(Modifier.width(12.dp))
                    WidePill(stringResource(Res.string.onboard_band_pair), band::pairBand, Modifier.weight(1f))
                }
            }
        }
    }
}
