package com.macedonga.visor.features

import androidx.compose.runtime.Composable
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation3.runtime.NavKey
import com.macedonga.visor.HearingTestKey
import com.macedonga.visor.core.assistant.CorrectionTone
import com.macedonga.visor.core.assistant.FocusStyle
import com.macedonga.visor.core.assistant.Hearing
import com.macedonga.visor.core.settings.SettingsState
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/** The hearing pages, answered by the features' switches and the glasses' hearing app. */
@HiltViewModel
class HearingPagesModel @Inject constructor(private val features: Features, private val service: Hearing) : ViewModel(), HearingModel {
    override val allow = features.state.map(::allowOf).stateIn(viewModelScope, SharingStarted.Eagerly, allowOf(features.state.value))
    override val hearing = service.state
    override val focus = features.focus
    override val focusOnWear = features.focusOnWear
    override val tested = features.tested
    override fun check() = features.check()

    override fun setAllowed(page: HearingPage, on: Boolean) {
        features.set(if (page == HearingPage.FOCUS) Feature.CONVERSATION_FOCUS else Feature.HEARING_CORRECTION, on)
    }

    override fun startFocus() = features.startFocus()
    override fun tuneFocus(style: FocusStyle, volume: Int) = features.tuneFocus(style, volume)
    override fun setFocusOnWear(on: Boolean) = features.setFocusOnWear(on)
    override fun holdStartsFocus(s: SettingsState): Boolean = features.holdStartsFocus(s)

    override fun setHoldStartsFocus(on: Boolean) {
        features.setHoldStartsFocus(on)
    }

    override fun startCorrection() = service.startCorrection()
    override fun tuneCorrection(tone: CorrectionTone) = service.tuneCorrection(tone)
    override fun stop() = service.stop()
    override fun resume() = service.resume()

    private fun allowOf(state: FeaturesState) = HearingAllow(
        focus = state.standings[Feature.CONVERSATION_FOCUS] ?: Standing.UNKNOWN,
        correction = state.standings[Feature.HEARING_CORRECTION] ?: Standing.UNKNOWN,
        busy = state.busy,
        configRead = state.configRead,
    )
}

/** The hearing test of one visit to its screen. */
@HiltViewModel
class HearingTestPageModel @Inject constructor(hearing: Hearing, features: Features) : ViewModel() {
    val test = HearingTest(hearing, viewModelScope, features::hearingTested)

    override fun onCleared() = test.leave()
}

@Composable
fun ConversationFocusRoute(model: HearingPagesModel = hiltViewModel()) = ConversationFocusScreen(model)

@Composable
fun HearingCorrectionRoute(open: (NavKey) -> Unit, model: HearingPagesModel = hiltViewModel()) =
    HearingCorrectionScreen(model, onTest = { open(HearingTestKey) })

@Composable
fun HearingTestRoute(model: HearingTestPageModel = hiltViewModel()) = HearingTestScreen(model.test)
