package com.macedonga.visor.shared

import com.macedonga.visor.core.assistant.CorrectionTone
import com.macedonga.visor.core.assistant.FocusStyle
import com.macedonga.visor.core.assistant.HearingMode
import com.macedonga.visor.core.assistant.HearingRun
import com.macedonga.visor.core.assistant.HearingState
import com.macedonga.visor.core.connection.CaptionLine
import com.macedonga.visor.core.connection.CaptionsMode
import com.macedonga.visor.core.connection.CaptionsPhase
import com.macedonga.visor.core.connection.CaptionsState
import com.macedonga.visor.core.connection.GlassesState
import com.macedonga.visor.core.connection.PrompterLook
import com.macedonga.visor.core.connection.PrompterState
import com.macedonga.visor.core.identity.language.LANGUAGE_FEATURE
import com.macedonga.visor.core.identity.language.PackOffer
import com.macedonga.visor.core.protocol.Band
import com.macedonga.visor.core.settings.SettingsState
import com.macedonga.visor.display.CaptionsChoice
import com.macedonga.visor.display.CaptionsModel
import com.macedonga.visor.display.GesturesModel
import com.macedonga.visor.display.PackWork
import com.macedonga.visor.display.PrompterModel
import com.macedonga.visor.display.SavedCaptions
import com.macedonga.visor.features.HearingAllow
import com.macedonga.visor.features.HearingModel
import com.macedonga.visor.features.HearingPage
import com.macedonga.visor.features.HearingTestModel
import com.macedonga.visor.features.Standing
import com.macedonga.visor.features.TestStep
import com.macedonga.visor.language.GlassesLanguage
import com.macedonga.visor.language.GlassesVoice
import com.macedonga.visor.language.LanguageModel
import com.macedonga.visor.language.LanguageWork
import com.macedonga.visor.language.PackOffers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow

/** The feature screens of the phone made of nothing: each as it stands in use, with a change kept at once. */
internal class FakeTools(glasses: StateFlow<GlassesState>) : PhoneTools {
    override val prompter: PrompterModel = object : PrompterModel {
        override val text = MutableStateFlow("Good evening, and thank you all for coming.\n\nTonight is about the people who made this year what it was.")
        override val look = MutableStateFlow(PrompterLook())
        override val state = MutableStateFlow(PrompterState())
        override val glasses = glasses
        override fun setText(text: String) { this.text.value = text }
        override fun setLook(look: PrompterLook) { this.look.value = look }
        override fun show(text: String, look: PrompterLook) = Unit
        override fun close() = Unit
    }

    override val captions: CaptionsModel = object : CaptionsModel {
        override val choice = MutableStateFlow(CaptionsChoice())
        override val state = MutableStateFlow(
            CaptionsState(
                phase = CaptionsPhase.LIVE,
                lines = listOf(
                    CaptionLine("1", "Is this seat taken?", null, true, 0),
                    CaptionLine("2", "No, go ahead. The train leaves in ten minutes.", null, true, 0),
                    CaptionLine("3", "Thank you. Do you know which platform", null, false, 0),
                ),
                session = 0,
            ),
        )
        override val glasses = glasses
        override val installed = MutableStateFlow(setOf("live_captions_en"))
        override val offers = MutableStateFlow(emptyMap<String, PackOffer>())
        override val work = MutableStateFlow<PackWork>(PackWork.Idle)
        override val saved = MutableStateFlow(emptyList<SavedCaptions>())
        override fun choose(choice: CaptionsChoice) { this.choice.value = choice }
        override fun start(mode: CaptionsMode, self: String, other: String) = Unit
        override fun stop() = Unit
        override fun look(feature: String) = Unit
        override fun install(feature: String) = Unit
        override fun cancel() = Unit
    }

    override val gestures: GesturesModel = object : GesturesModel {
        override val setUp = MutableStateFlow(true)
        override val listening = MutableStateFlow(true)
        override val gestures: Flow<Band.Gesture> = emptyFlow()
        override fun startLesson() = Unit
        override fun endLesson() = Unit
    }

    override val hearing: HearingModel = object : HearingModel {
        override val allow = MutableStateFlow(HearingAllow(focus = Standing.ON, correction = Standing.ON, configRead = true))
        override val hearing = MutableStateFlow(
            HearingState(run = HearingRun.ON, style = FocusStyle.STANDARD, volume = 1, mode = HearingMode.FOCUS, fitted = true, correction = CorrectionTone(volume = 1)),
        )
        override val focus = MutableStateFlow(FocusStyle.STANDARD to 1)
        override val focusOnWear = MutableStateFlow(false)
        override val tested = MutableStateFlow(true)
        override fun check() = Unit
        override fun setAllowed(page: HearingPage, on: Boolean) = Unit
        override fun startFocus() = Unit
        override fun tuneFocus(style: FocusStyle, volume: Int) { focus.value = style to volume }
        override fun setFocusOnWear(on: Boolean) { focusOnWear.value = on }
        override fun holdStartsFocus(s: SettingsState) = false
        override fun setHoldStartsFocus(on: Boolean) = Unit
        override fun startCorrection() = Unit
        override fun tuneCorrection(tone: CorrectionTone) = Unit
        override fun stop() = Unit
        override fun resume() = Unit
    }

    override val hearingTest: HearingTestModel = object : HearingTestModel {
        override val step = MutableStateFlow<TestStep>(TestStep.Tone(1, 45))
        override fun answer(rating: Int) = Unit
        override fun begin() = Unit
        override fun nudge(up: Boolean) = Unit
        override fun loudest() = Unit
        override fun next() = Unit
        override fun retry() = Unit
        override fun enter() = Unit
        override fun leave() = Unit
    }

    override val language: LanguageModel = object : LanguageModel {
        override val glasses = glasses
        override val work = MutableStateFlow<LanguageWork>(LanguageWork.Idle)
        override val installed = MutableStateFlow(setOf("en_US", "it_IT"))
        override val offers = MutableStateFlow<PackOffers>(
            PackOffers.Found(
                listOf("en_gb" to 172, "fr_fr" to 181, "de_de" to 178, "es_es" to 184, "pl_pl" to 169, "tr_tr" to 175)
                    .associate { (pack, mb) -> pack to PackOffer(LANGUAGE_FEATURE + pack, "$pack-language_resource", "1", "", mb * 1_000_000L, "") },
            ),
        )
        override val voicePhotos = true
        override fun allowVoicePhotos() = Unit
        override fun refreshOffers() = Unit
        override fun install(language: GlassesLanguage) = Unit
        override fun use(voice: GlassesVoice) = Unit
        override fun cancel() = Unit
        override fun dismiss() = Unit
    }
}
