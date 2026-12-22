package com.macedonga.visor.display

import androidx.compose.runtime.Composable
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation3.runtime.NavKey
import com.macedonga.visor.TopicKey
import com.macedonga.visor.band.BandLink
import com.macedonga.visor.band.Bands
import com.macedonga.visor.core.connection.GlassesConnection
import com.macedonga.visor.settings.Topic
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/** The gestures page, answered by the band's link. */
@HiltViewModel
class GesturesPageModel @Inject constructor(private val band: BandLink, bands: Bands, connection: GlassesConnection) : ViewModel(), GesturesModel {
    override val setUp = combine(bands.all, connection.pair) { all, pair -> all.any { it.glasses == pair } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, bands.all.value.any { it.glasses == connection.pair.value })
    override val listening = band.state.map { it.gestures }.stateIn(viewModelScope, SharingStarted.Eagerly, band.state.value.gestures)
    override val gestures = band.gestures
    override fun startLesson() = band.startLesson()
    override fun endLesson() = band.endLesson()
}

@Composable
fun GesturesRoute(open: (NavKey) -> Unit, model: GesturesPageModel = hiltViewModel()) =
    GesturesScreen(model, onBand = { open(TopicKey(Topic.BAND.name)) })
