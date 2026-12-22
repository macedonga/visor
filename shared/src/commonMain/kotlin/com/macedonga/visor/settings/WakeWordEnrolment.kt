package com.macedonga.visor.settings

import com.macedonga.visor.core.assistant.Assistant
import com.macedonga.visor.core.assistant.AssistantPhase
import com.macedonga.visor.core.assistant.Prefs
import com.macedonga.visor.core.settings.SettingsBook
import com.macedonga.visor.res.Res
import com.macedonga.visor.res.ww_failed_body
import com.macedonga.visor.res.ww_no_link
import com.macedonga.visor.settings.WakeWordModel.Companion.TAKES
import com.macedonga.visor.settings.WakeWordModel.Companion.validPhrase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** The enrolment over the assistant's wake word service, with the phrase kept in the pair's [prefs]; [scope] lives as long as the page. */
class WakeWordEnrolment(
    private val assistant: Assistant,
    private val settings: SettingsBook,
    private val prefs: Prefs,
    private val scope: CoroutineScope,
) : WakeWordModel {

    private val _enrolled = MutableStateFlow(prefs.getString(WAKE_WORD_ENROLLED, null)?.ifBlank { null })
    override val enrolled: StateFlow<String?> = _enrolled.asStateFlow()

    private val _step = MutableStateFlow<WakeStep>(WakeStep.Phrase)
    override val step: StateFlow<WakeStep> = _step.asStateFlow()

    private val _phrase = MutableStateFlow("")
    override val phrase: StateFlow<String> = _phrase.asStateFlow()

    override val level: StateFlow<Float> = assistant.wakeWord.level
    override val phase: StateFlow<AssistantPhase> = assistant.phase

    private val clips = mutableListOf<ByteArray>()
    private var session: String? = null
    private var starting: Job? = null

    init {
        // A success that comes after the wait gave up still counts, here and on the screen.
        scope.launch {
            assistant.wakeWord.results.collect { r ->
                if (!r.success) return@collect
                val name = r.wakeword.ifEmpty { _phrase.value }
                // The Meta AI row's own model has no phrase of its own.
                if (name.isBlank()) return@collect
                keep(name)
                if (_step.value is WakeStep.Failed || _step.value is WakeStep.Enrolling) _step.value = WakeStep.Enrolled(name)
            }
        }
    }

    private fun keep(name: String) {
        prefs.edit().putString(WAKE_WORD_ENROLLED, name).apply()
        assistant.customWakePhrase = name
        _enrolled.value = name
    }

    override fun turnOff() {
        settings.write(CWW_KEY, "false")
    }

    override fun enter() {
        clips.clear()
        _step.value = WakeStep.Phrase
        // A session left open (the app killed, a reinstall) keeps the glasses from waking on "Hey Meta".
        (prefs.getStringSet(OPEN, null).orEmpty() - setOfNotNull(session)).forEach(::close)
    }

    override fun leave() {
        val open = session ?: return
        session = null
        close(open)
    }

    // Not on the page's scope: leaving ends it, and the close must still go out. One that did not stays listed.
    private fun close(id: String) {
        lasting.launch {
            if (assistant.wakeWord.end(id)) mark(id, open = false)
        }
    }

    private suspend fun mark(id: String, open: Boolean) = marking.withLock {
        val ids = prefs.getStringSet(OPEN, null).orEmpty()
        prefs.edit().putStringSet(OPEN, if (open) ids + id else ids - id).apply()
    }

    override fun setPhrase(text: String) {
        _phrase.value = text.trim()
    }

    override fun begin() {
        val text = _phrase.value
        if (!validPhrase(text) || starting?.isActive == true) return
        clips.clear()
        leave()
        starting = scope.launch {
            session = assistant.wakeWord.begin(text)?.also { mark(it, open = true) } ?: run {
                _step.value = WakeStep.Failed(null, Res.string.ww_no_link)
                return@launch
            }
            _step.value = WakeStep.Take(0)
        }
    }

    override fun record() {
        val take = _step.value as? WakeStep.Take ?: return
        if (take.recording) return
        _step.value = take.copy(recording = true, missed = false)
        scope.launch {
            val clip = assistant.wakeWord.record()
            if (clip == null || clip.size < MIN_BYTES) {
                _step.value = take.copy(recording = false, missed = true)
                return@launch
            }
            clips += clip
            if (clips.size < TAKES) _step.value = WakeStep.Take(clips.size) else enroll()
        }
    }

    private suspend fun enroll() {
        _step.value = WakeStep.Enrolling
        val text = _phrase.value
        val result = assistant.wakeWord.enroll(text, clips.toList())
        leave()
        if (result?.success == true) {
            val name = result.wakeword.ifEmpty { text }
            keep(name)
            _step.value = WakeStep.Enrolled(name)
        } else if (_step.value is WakeStep.Enrolling) {
            _step.value = WakeStep.Failed(result?.error?.ifEmpty { null }, Res.string.ww_failed_body)
        }
    }

    override fun retry() {
        leave()
        clips.clear()
        _step.value = WakeStep.Phrase
    }

    private companion object {
        // A quarter second of 16 kHz 16-bit audio: anything shorter is no phrase.
        const val MIN_BYTES = 8_000
        const val OPEN = "open_sessions"
        val lasting = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val marking = Mutex()
    }
}

/** Where a pair's enrolled phrase is kept: the pair's own "wake_word" settings, under this key. */
const val WAKE_WORD_PREFS = "wake_word"
const val WAKE_WORD_ENROLLED = "enrolled"

const val CWW_KEY = "custom_wake_word_enabled"
