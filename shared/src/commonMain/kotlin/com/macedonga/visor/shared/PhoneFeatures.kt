package com.macedonga.visor.shared

import com.macedonga.visor.core.assistant.CorrectionTone
import com.macedonga.visor.core.assistant.FocusStyle
import com.macedonga.visor.core.assistant.Hearing
import com.macedonga.visor.core.connection.GlassesState
import com.macedonga.visor.core.session.LinkState
import com.macedonga.visor.core.settings.SettingsBook
import com.macedonga.visor.core.settings.SettingsState
import com.macedonga.visor.core.settings.same
import com.macedonga.visor.features.HOLD_KEY
import com.macedonga.visor.features.HearingAllow
import com.macedonga.visor.features.HearingModel
import com.macedonga.visor.features.HearingPage
import com.macedonga.visor.features.Standing
import com.macedonga.visor.features.keepFocusOnWear
import com.macedonga.visor.pairs.Kept
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * The hearing pages over the glasses' hearing app and their settings, with each pair's sound, switch and test in a
 * phone's [kept] notes. Conversation focus is allowed by the setting this phone writes; what else the glasses ask
 * for, they say when they start.
 */
class PhoneHearing(
    private val service: Hearing,
    private val settings: SettingsBook,
    private val glasses: StateFlow<GlassesState>,
    private val pair: StateFlow<String?>,
    private val kept: Kept,
    scope: CoroutineScope,
) : HearingModel {
    override val allow: StateFlow<HearingAllow> =
        settings.state.map(::allowOf).stateIn(scope, SharingStarted.Eagerly, allowOf(settings.state.value))
    override val hearing = service.state

    private val _focus = MutableStateFlow(loadFocus())
    override val focus: StateFlow<Pair<FocusStyle, Int>> = _focus.asStateFlow()
    private val _onWear = MutableStateFlow(flag(FOCUS_ON_WEAR))
    override val focusOnWear: StateFlow<Boolean> = _onWear.asStateFlow()
    private val _tested = MutableStateFlow(flag(HEARING_TESTED))
    override val tested: StateFlow<Boolean> = _tested.asStateFlow()

    init {
        // Another pair has its own sound and test.
        scope.launch {
            pair.collect {
                _focus.value = loadFocus()
                _onWear.value = flag(FOCUS_ON_WEAR)
                _tested.value = flag(HEARING_TESTED)
            }
        }
        keepFocusOnWear(scope, glasses, service, wanted = { _onWear.value }, start = ::startFocus, log = {})
    }

    private val ready: Boolean get() = glasses.value.link == LinkState.READY

    override fun check() = settings.read()

    override fun setAllowed(page: HearingPage, on: Boolean) {
        if (page != HearingPage.FOCUS || !ready) return
        val want = if (on) "true" else settings.catalogue[SETUP_KEY]?.default ?: return
        if (!same(settings.catalogue[SETUP_KEY]?.kind, settings.value(SETUP_KEY), want)) settings.write(SETUP_KEY, want)
    }

    override fun startFocus() = service.start(_focus.value.first)

    override fun tuneFocus(style: FocusStyle, volume: Int) {
        val v = volume.coerceIn(Hearing.MIN_VOLUME, Hearing.MAX_VOLUME)
        _focus.value = style to v
        put(FOCUS_STYLE, style.ordinal.toString())
        put(FOCUS_VOLUME, v.toString())
        if (ready) service.tune(style, v)
    }

    override fun setFocusOnWear(on: Boolean) {
        _onWear.value = on
        put(FOCUS_ON_WEAR, on.toString())
    }

    /** A hearing test made hearing correction's profile. */
    fun hearingTested() {
        _tested.value = true
        put(HEARING_TESTED, "true")
    }

    override fun holdStartsFocus(s: SettingsState): Boolean =
        same(settings.catalogue[HOLD_KEY]?.kind, s.pending[HOLD_KEY] ?: s.stored[HOLD_KEY] ?: settings.catalogue[HOLD_KEY]?.default, HOLD_FOCUS)

    override fun setHoldStartsFocus(on: Boolean) {
        val now = settings.value(HOLD_KEY)
        if (on) {
            if (now != null && now != HOLD_FOCUS) put(HOLD_BEFORE, now)
            settings.write(HOLD_KEY, HOLD_FOCUS)
        } else {
            settings.write(HOLD_KEY, kept.text(key(HOLD_BEFORE))?.takeIf { it != HOLD_FOCUS } ?: HOLD_ASSISTANT)
        }
    }

    override fun startCorrection() = service.startCorrection()
    override fun tuneCorrection(tone: CorrectionTone) = service.tuneCorrection(tone)
    override fun stop() = service.stop()
    override fun resume() = service.resume()

    private fun allowOf(s: SettingsState) = HearingAllow(
        focus = when {
            SETUP_KEY in s.pending -> Standing.SENDING
            SETUP_KEY in s.kept -> Standing.REFUSED
            same(settings.catalogue[SETUP_KEY]?.kind, s.stored[SETUP_KEY] ?: settings.catalogue[SETUP_KEY]?.default, "true") -> Standing.ON
            else -> Standing.OFF
        },
        correction = Standing.ON,
        configRead = true,
        held = setOf(HearingPage.FOCUS),
    )

    private fun key(name: String) = pair.value?.let { "$name.$it" } ?: name
    private fun put(name: String, text: String) = kept.put(key(name), text)
    private fun flag(name: String) = kept.text(key(name)) == "true"

    private fun loadFocus(): Pair<FocusStyle, Int> =
        FocusStyle.entries.getOrElse(kept.text(key(FOCUS_STYLE))?.toIntOrNull() ?: 0) { FocusStyle.STANDARD } to
            (kept.text(key(FOCUS_VOLUME))?.toIntOrNull() ?: Hearing.DEFAULT_VOLUME)

    private companion object {
        // Conversation focus's own setup, which the glasses ask for before they start it.
        const val SETUP_KEY = "hearing_boost_nux_completed"
        const val HOLD_FOCUS = "7"
        const val HOLD_ASSISTANT = "2"
        const val HOLD_BEFORE = "hold_before"
        const val FOCUS_STYLE = "focus_style"
        const val FOCUS_VOLUME = "focus_volume"
        const val FOCUS_ON_WEAR = "focus_on_wear"
        const val HEARING_TESTED = "hearing_tested"
    }
}
