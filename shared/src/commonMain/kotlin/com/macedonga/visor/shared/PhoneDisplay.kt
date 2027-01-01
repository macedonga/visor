package com.macedonga.visor.shared

import com.macedonga.visor.core.connection.Captions
import com.macedonga.visor.core.connection.CaptionsMode
import com.macedonga.visor.core.connection.CaptionsPhase
import com.macedonga.visor.core.connection.GlassesState
import com.macedonga.visor.core.connection.PrompterLook
import com.macedonga.visor.core.connection.Teleprompter
import com.macedonga.visor.core.protocol.Band
import com.macedonga.visor.display.CaptionPackInstall
import com.macedonga.visor.display.CaptionsChoice
import com.macedonga.visor.display.CaptionsChoiceStore
import com.macedonga.visor.display.CaptionsModel
import com.macedonga.visor.display.GesturesModel
import com.macedonga.visor.display.PrompterModel
import com.macedonga.visor.display.SavedTranscripts
import com.macedonga.visor.pairs.Kept
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** The teleprompter's page over a phone's [kept] notes: the one script and how it shows, and the glasses' teleprompter. */
class PhonePrompter(private val kept: Kept, private val prompter: Teleprompter, override val glasses: StateFlow<GlassesState>) : PrompterModel {
    private val _text = MutableStateFlow(kept.text(TEXT).orEmpty())
    override val text: StateFlow<String> = _text.asStateFlow()
    private val _look = MutableStateFlow(
        PrompterLook().let { d ->
            PrompterLook(
                sizeSp = kept.text(SIZE)?.toDoubleOrNull() ?: d.sizeSp,
                speed = kept.text(SPEED)?.toDoubleOrNull() ?: d.speed,
                paged = kept.text(PAGED)?.toBooleanStrictOrNull() ?: d.paged,
            )
        },
    )
    override val look: StateFlow<PrompterLook> = _look.asStateFlow()
    override val state = prompter.state

    override fun setText(text: String) {
        _text.value = text
        kept.put(TEXT, text)
    }

    override fun setLook(look: PrompterLook) {
        _look.value = look
        kept.put(SIZE, look.sizeSp.toString())
        kept.put(SPEED, look.speed.toString())
        kept.put(PAGED, look.paged.toString())
    }

    override fun show(text: String, look: PrompterLook) = prompter.show(text, look)
    override fun close() = prompter.close()

    private companion object {
        const val TEXT = "text"
        const val SIZE = "size"
        const val SPEED = "speed"
        const val PAGED = "paged"
    }
}

/** Captions or translation and the languages, in a phone's [kept] notes. */
class KeptCaptionsChoice(private val kept: Kept) : CaptionsChoiceStore {
    private val _choice = MutableStateFlow(
        CaptionsChoice(
            runCatching { CaptionsMode.valueOf(kept.text(MODE).orEmpty()) }.getOrDefault(CaptionsMode.CAPTIONS),
            kept.text(SELF) ?: "en",
            kept.text(OTHER) ?: "es",
            kept.text(SPEAK)?.toBooleanStrictOrNull() ?: true,
        ),
    )
    override val choice: StateFlow<CaptionsChoice> = _choice.asStateFlow()

    override fun choose(choice: CaptionsChoice) {
        _choice.value = choice
        kept.put(MODE, choice.mode.name)
        kept.put(SELF, choice.self)
        kept.put(OTHER, choice.other)
        kept.put(SPEAK, choice.speakAloud.toString())
    }

    private companion object {
        const val MODE = "mode"
        const val SELF = "self"
        const val OTHER = "other"
        const val SPEAK = "speak_aloud"
    }
}

/** The captions page over the glasses' captions, the packs and the kept transcripts; [scope] is the page's. */
class PhoneCaptions(
    private val choices: CaptionsChoiceStore,
    private val captions: Captions,
    override val glasses: StateFlow<GlassesState>,
    private val packs: CaptionPackInstall,
    transcripts: SavedTranscripts,
    private val scope: CoroutineScope,
    override val speakAloudSupported: Boolean = false,
) : CaptionsModel {
    override val choice = choices.choice
    override val state = captions.state
    override val installed = packs.installed
    override val offers = packs.offers
    override val work = packs.work
    override val saved = transcripts.saved
    private var restart: Job? = null

    override fun choose(choice: CaptionsChoice) {
        val before = choices.choice.value
        choices.choose(choice)
        // Only what the glasses were started with needs a restart; saying translations aloud is the phone's own.
        if (before.mode == choice.mode && before.self == choice.self && before.heard == choice.heard) return
        if (restart?.isActive == true || captions.state.value.phase != CaptionsPhase.LIVE) return
        restart = scope.launch {
            captions.stop()
            captions.state.first { it.phase == CaptionsPhase.IDLE }
            val now = choices.choice.value
            captions.start(now.mode, now.self, now.heard)
        }
    }

    override fun start(mode: CaptionsMode, self: String, other: String) = captions.start(mode, self, other)
    override fun stop() = captions.stop()
    override fun look(feature: String) = packs.look(feature)
    override fun install(feature: String) = packs.install(feature)
    override fun cancel() = packs.cancel()
}

/** The gestures page of a phone with no band set up. */
class PhoneGestures : GesturesModel {
    override val setUp: StateFlow<Boolean> = MutableStateFlow(false)
    override val listening: StateFlow<Boolean> = MutableStateFlow(false)
    override val gestures: Flow<Band.Gesture> = emptyFlow()
    override fun startLesson() = Unit
    override fun endLesson() = Unit
}
