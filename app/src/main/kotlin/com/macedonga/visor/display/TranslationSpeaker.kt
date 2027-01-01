package com.macedonga.visor.display

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.speech.tts.TextToSpeech
import com.macedonga.visor.core.connection.Captions
import com.macedonga.visor.core.connection.CaptionsMode
import com.macedonga.visor.core.connection.CaptionsPhase
import com.macedonga.visor.core.connection.GlassesConnection
import com.macedonga.visor.core.connection.GlassesLink
import com.macedonga.visor.core.connection.isDisplayBuild
import com.macedonga.visor.log.EventLog
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Live translation heard, not read: on glasses with no display, each finished turn is said in the wearer's language
 * with the phone's own voice, over the glasses' media audio. The glasses recognise and translate as they do for a
 * Display; whether they also say the translation themselves is not known, so [CaptionsChoice.speakAloud] turns this
 * off. A turn is said once, when it finishes: nothing from before the session, or from while this was off, is caught
 * up. Nothing is said while the glasses are not the phone's media output, so a translation never lands on the
 * phone's speaker or another headset.
 */
@Singleton
class TranslationSpeaker @Inject constructor(
    @ApplicationContext private val context: Context,
    captions: Captions,
    choices: CaptionsChoices,
    private val connection: GlassesConnection,
    private val log: EventLog,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var tts: TextToSpeech? = null
    private var ready = false
    private val waiting = ArrayDeque<Pair<String, String>>()
    private var session = 0L
    private val finished = mutableSetOf<String>()
    private var saidNoRoute = false

    init {
        scope.launch {
            combine(captions.state, choices.choice, connection.state) { state, choice, glasses -> Triple(state, choice, glasses) }
                .collect { (state, choice, glasses) ->
                    if (state.session != session) {
                        session = state.session
                        finished.clear()
                        saidNoRoute = false
                    }
                    val speak = state.phase == CaptionsPhase.LIVE && state.mode == CaptionsMode.TRANSLATION &&
                        choice.speakAloud && !isDisplayBuild(glasses.info?.build)
                    if (!speak) {
                        // Mark what finished meanwhile as done with, so turning this on never replays a backlog.
                        state.lines.filter { it.done }.forEach { finished += it.id }
                        if (state.phase == CaptionsPhase.IDLE || state.phase == CaptionsPhase.STOPPING || !choice.speakAloud) hush()
                        return@collect
                    }
                    for (line in state.lines) {
                        if (!line.done || !finished.add(line.id)) continue
                        val text = line.text.trim()
                        if (text.isEmpty() || text == "...") continue
                        if (!glassesAreMediaOutput()) {
                            if (!saidNoRoute) {
                                saidNoRoute = true
                                log.add("Translation: the glasses are not the phone's media output, so translations are not said aloud")
                            }
                            continue
                        }
                        say(text, choice.self)
                    }
                }
        }
    }

    /** Whether media audio goes to this pair, by its classic address; the link's address stands in until that is known. */
    private fun glassesAreMediaOutput(): Boolean {
        val state = connection.state.value
        val address = state.info?.btcAddress?.ifEmpty { null }
            ?: (state.target?.link as? GlassesLink.Bluetooth)?.address
            ?: return false
        val audio = context.getSystemService(AudioManager::class.java) ?: return false
        val route = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            audio.getAudioDevicesForAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build())
        } else {
            audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList()
        }
        return route.any {
            (it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || it.type == AudioDeviceInfo.TYPE_BLE_HEADSET) &&
                it.address.equals(address, ignoreCase = true)
        }
    }

    private fun say(text: String, language: String) {
        val engine = tts ?: TextToSpeech(context) { status -> scope.launch {
            ready = status == TextToSpeech.SUCCESS
            if (ready) {
                tts?.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                )
                while (waiting.isNotEmpty()) {
                    val (words, lang) = waiting.removeFirst()
                    utter(words, lang)
                }
            } else {
                waiting.clear()
                log.add("Translation: the phone has no working text to speech, so translations are not said aloud")
            }
        } }.also { tts = it }
        if (ready) utter(text, language, engine) else waiting += text to language
    }

    private fun utter(text: String, language: String, engine: TextToSpeech? = tts) {
        val voice = engine ?: return
        val locale = Locale.forLanguageTag(language)
        if (voice.isLanguageAvailable(locale) >= TextToSpeech.LANG_AVAILABLE) voice.language = locale
        // Queued, never flushed: a turn waits for the one before it instead of talking over it.
        voice.speak(text, TextToSpeech.QUEUE_ADD, null, "translation-${text.hashCode()}")
    }

    private fun hush() {
        waiting.clear()
        tts?.stop()
    }
}
