package com.macedonga.visor.settings

import com.macedonga.visor.core.assistant.Assistant
import com.macedonga.visor.core.assistant.AssistantPhase
import com.macedonga.visor.core.assistant.Prefs
import com.macedonga.visor.core.settings.GlassesSettings
import com.macedonga.visor.core.settings.SettingsBook
import com.macedonga.visor.core.settings.asBool
import com.macedonga.visor.res.Res
import com.macedonga.visor.res.features_not_read
import com.macedonga.visor.res.live_problem_not_connected
import com.macedonga.visor.res.ww_failed_body
import com.macedonga.visor.res.ww_no_link
import com.macedonga.visor.settings.WakeWordModel.Companion.TAKES
import com.macedonga.visor.settings.WakeWordModel.Companion.validPhrase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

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

    private val _phrase = MutableStateFlow(_enrolled.value.orEmpty())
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
        prefs.edit().putString(WAKE_WORD_ENROLLED, name).remove(MUSE_GIVEN).apply()
        assistant.customWakePhrase = name
        _enrolled.value = name
        // What the glasses turned on with it; [keepMuseWithWakeWord] waits for the read.
        settings.read()
    }

    override fun delete() {
        if (deletion?.isActive == true) return
        deletion = lasting.async { deleteFromGlasses() }.also(::follow)
    }

    private fun follow(going: Deferred<WakeStep>) {
        _step.value = WakeStep.Deleting
        scope.launch {
            val end = going.await()
            if (end == WakeStep.Deleted) {
                _enrolled.value = null
                _phrase.value = ""
            }
            _step.value = end
        }
    }

    private suspend fun deleteFromGlasses(): WakeStep {
        // Muse first: with it on, the glasses turn the phrase's switch back on by themselves.
        prefs.edit().putBoolean(MUSE_GIVEN, true).apply()
        val muse = asBool(settings.value(MUSE_KEY))
        if (muse && settings.write(MUSE_KEY, "false")) {
            withTimeoutOrNull(SWITCH_MS) { settings.state.first { MUSE_KEY !in it.pending } }
        }
        // The switch stays on for now: without it the glasses may refuse their own wake word back.
        val on = asBool(settings.value(CWW_KEY))
        val result = assistant.wakeWord.clear()
        if (result?.success != true && !(on && turnedOff())) {
            // The phrase stays, and still needs it.
            if (muse) prefs.edit().remove(MUSE_GIVEN).apply()
            settings.read()
            val linked = assistant.phase.value != AssistantPhase.OFF && assistant.phase.value != AssistantPhase.WAITING
            return WakeStep.NotDeleted(result?.error?.ifEmpty { null }, if (linked) Res.string.features_not_read else Res.string.live_problem_not_connected)
        }
        if (asBool(settings.value(CWW_KEY))) settings.write(CWW_KEY, "false")
        prefs.edit().remove(WAKE_WORD_ENROLLED).apply()
        assistant.customWakePhrase = null
        return WakeStep.Deleted
    }

    /** Whether a fresh read finds the phrase's switch off: the glasses turn it off when they delete the phrase. */
    private suspend fun turnedOff(): Boolean {
        val before = settings.state.value.readAt
        settings.read()
        return withTimeoutOrNull(SWITCH_MS) { settings.state.first { it.readAt != before } } != null && !asBool(settings.value(CWW_KEY))
    }

    override fun enter() {
        clips.clear()
        deletion?.takeIf { it.isActive }?.let(::follow) ?: run { _step.value = WakeStep.Phrase }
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
        const val SWITCH_MS = 8_000L

        // Goes on without the page; the next visit follows it.
        var deletion: Deferred<WakeStep>? = null
        val lasting = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val marking = Mutex()
    }
}

/** Where a pair's enrolled phrase is kept: the pair's own "wake_word" settings, under this key. */
const val WAKE_WORD_PREFS = "wake_word"
const val WAKE_WORD_ENROLLED = "enrolled"

// Muse has been on for the phrase now on the pair.
private const val MUSE_GIVEN = "muse_given"

const val CWW_KEY = "custom_wake_word_enabled"

/**
 * Newer firmware wakes on a custom phrase only with hatch_enabled on, so each phrase gets it, once. With it on, the glasses
 * turn the phrase's own switch on by themselves: given again after each read, neither would ever stay off (#275).
 */
fun keepMuseWithWakeWord(scope: CoroutineScope, settings: GlassesSettings, prefs: (serial: String?) -> Prefs, note: (String) -> Unit) {
    scope.launch {
        settings.state.map { it.readAt }.distinctUntilChanged().collect { readAt ->
            val state = settings.state.value
            if (readAt == null || !asBool(settings.value(CWW_KEY)) || MUSE_KEY in state.pending || MUSE_KEY in state.kept) return@collect
            val pair = prefs(state.pair)
            val given = pair.getBoolean(MUSE_GIVEN, false)
            if (asBool(settings.value(MUSE_KEY))) {
                if (!given) pair.edit().putBoolean(MUSE_GIVEN, true).apply()
            } else if (!given && settings.writeQuietly(MUSE_KEY, "true")) {
                note("turning on the glasses' Muse switch, which newer firmware wants for it. With it on, the glasses leave notifications to the phone's voice")
            }
        }
    }
}
