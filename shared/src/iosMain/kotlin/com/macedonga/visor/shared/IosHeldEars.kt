@file:OptIn(ExperimentalForeignApi::class)

package com.macedonga.visor.shared

import com.macedonga.visor.core.media.PhoneAudio
import com.macedonga.visor.metaai.HeldEars
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.get
import platform.AVFAudio.AVAudioEngine
import platform.AVFAudio.AVAudioPCMBuffer
import platform.AVFAudio.AVAudioSession
import platform.AVFAudio.AVAudioSessionCategoryOptionDuckOthers
import platform.AVFAudio.AVAudioSessionCategoryRecord
import platform.AVFAudio.AVAudioSessionModeMeasurement
import platform.AVFAudio.AVAudioTime
import platform.Foundation.NSLocale
import platform.Foundation.localeIdentifier
import platform.Speech.SFSpeechAudioBufferRecognitionRequest
import platform.Speech.SFSpeechRecognitionResult
import platform.Speech.SFSpeechRecognitionTask
import platform.Speech.SFSpeechRecognizer
import platform.darwin.dispatch_after
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue
import platform.darwin.dispatch_time
import platform.darwin.DISPATCH_TIME_NOW
import kotlin.math.sqrt

/**
 * The iPhone's speech recogniser while the composer's mic is held: the phone's microphone through AVAudioEngine into
 * SFSpeechRecognizer, on the phone when it holds the language, as Android's PhoneEars. Main thread only.
 */
internal class IosHeldEars(private val listener: HeldEars.Listener) : HeldEars {
    private var engine: AVAudioEngine? = null
    private var request: SFSpeechAudioBufferRecognitionRequest? = null
    private var task: SFSpeechRecognitionTask? = null
    private var last = ""
    // Which hold the late answers belong to.
    private var hold = 0
    // This hold holds the phone's audio session, to give back once.
    private var holding = false

    override fun start(language: String) {
        cancel()
        val recognizer = recognizerFor(language)?.takeIf { it.isAvailable() } ?: return listener.done(null)
        val session = AVAudioSession.sharedInstance()
        if (!session.setCategory(AVAudioSessionCategoryRecord, AVAudioSessionModeMeasurement, AVAudioSessionCategoryOptionDuckOthers, null)) {
            return listener.done(null)
        }
        if (!PhoneAudio.take()) return listener.done(null)
        holding = true
        val req = SFSpeechAudioBufferRecognitionRequest().apply {
            shouldReportPartialResults = true
            if (recognizer.supportsOnDeviceRecognition) requiresOnDeviceRecognition = true
        }
        val mic = AVAudioEngine()
        val input = mic.inputNode
        val format = input.outputFormatForBus(0u)
        // With no input to read the format is empty, and a tap on it raises an exception that ends the app.
        if (format.sampleRate <= 0.0 || format.channelCount == 0u) {
            letGo()
            return listener.done(null)
        }
        input.installTapOnBus(0u, 1_024u, format) { buffer: AVAudioPCMBuffer?, _: AVAudioTime? ->
            buffer ?: return@installTapOnBus
            req.appendAudioPCMBuffer(buffer)
            val level = level(buffer)
            dispatch_async(dispatch_get_main_queue()) { if (request === req) listener.level(level) }
        }
        mic.prepare()
        if (!mic.startAndReturnError(null)) {
            input.removeTapOnBus(0u)
            letGo()
            return listener.done(null)
        }
        engine = mic
        request = req
        val mine = ++hold
        task = recognizer.recognitionTaskWithRequest(req) { result: SFSpeechRecognitionResult?, error ->
            if (hold != mine) return@recognitionTaskWithRequest
            val text = result?.bestTranscription?.formattedString?.trim().orEmpty()
            if (text.isNotEmpty() && text != last) {
                last = text
                listener.heard(text)
            }
            if (result?.isFinal() == true || error != null) finish(last.ifBlank { null })
        }
        listener.ready()
    }

    override fun stop() {
        val req = request ?: return
        engine?.let {
            it.inputNode.removeTapOnBus(0u)
            it.stop()
        }
        req.endAudio()
        val mine = hold
        dispatch_after(dispatch_time(DISPATCH_TIME_NOW, GIVE_UP_MS * 1_000_000), dispatch_get_main_queue()) {
            if (hold == mine && request != null) finish(last.ifBlank { null })
        }
    }

    override fun cancel() {
        hold++
        task?.cancel()
        task = null
        engine?.let {
            it.inputNode.removeTapOnBus(0u)
            it.stop()
        }
        engine = null
        request = null
        last = ""
        letGo()
    }

    // The session goes inactive only when nothing else, a voice or the headset, still holds it.
    private fun letGo() {
        if (!holding) return
        holding = false
        PhoneAudio.give()
    }

    private fun finish(text: String?) {
        if (request == null) return
        cancel()
        listener.done(text)
    }

    // The buffer's loudness, from 0 to 1, for the mic's ring.
    private fun level(buffer: AVAudioPCMBuffer): Float {
        val ch = buffer.floatChannelData?.get(0) ?: return 0f
        val n = buffer.frameLength.toInt()
        if (n == 0) return 0f
        var sum = 0f
        for (i in 0 until n) sum += ch[i] * ch[i]
        return (sqrt(sum / n) * 8f).coerceIn(0f, 1f)
    }

    private companion object {
        const val GIVE_UP_MS = 3_000L

        /** A recogniser for [language] the phone holds: the tag itself, else one for its language. */
        fun recognizerFor(language: String): SFSpeechRecognizer? {
            val held = SFSpeechRecognizer.supportedLocales().mapNotNull { (it as? NSLocale)?.localeIdentifier?.replace('_', '-') }
            val tag = language.replace('_', '-')
            val pick = held.firstOrNull { it.equals(tag, ignoreCase = true) }
                ?: held.firstOrNull { it.substringBefore('-').equals(tag.substringBefore('-'), ignoreCase = true) }
                ?: return null
            return SFSpeechRecognizer(locale = NSLocale(localeIdentifier = pick))
        }
    }
}
