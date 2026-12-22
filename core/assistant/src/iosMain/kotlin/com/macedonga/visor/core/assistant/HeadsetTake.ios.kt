@file:OptIn(ExperimentalForeignApi::class)

package com.macedonga.visor.core.assistant

import com.macedonga.visor.core.media.PhoneAudio
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import platform.AVFAudio.AVAudioEngine
import platform.AVFAudio.AVAudioPCMBuffer
import platform.AVFAudio.AVAudioSession
import platform.AVFAudio.AVAudioSessionCategoryOptionAllowBluetooth
import platform.AVFAudio.AVAudioSessionCategoryPlayAndRecord
import platform.AVFAudio.AVAudioSessionModeVoiceChat
import platform.AVFAudio.AVAudioSessionPortBluetoothHFP
import platform.AVFAudio.AVAudioSessionPortDescription
import platform.AVFAudio.AVAudioSessionRouteChangeNotification
import platform.AVFAudio.AVAudioTime
import platform.AVFAudio.availableInputs
import platform.AVFAudio.currentRoute
import platform.Foundation.NSNotificationCenter

/**
 * [ms] of the glasses' microphone as the iPhone's Bluetooth headset (HFP), 16 kHz 16-bit mono PCM, each buffer's peak to
 * [peak], as Android's headsetTake; null when the glasses are no headset to this iPhone or stay silent. Never the
 * iPhone's own microphone: only buffers taken while the route is the headset are kept.
 */
internal suspend fun headsetTake(ms: Long, note: (String) -> Unit, peak: (Int) -> Unit): ByteArray? {
    val session = AVAudioSession.sharedInstance()
    if (!session.setCategory(AVAudioSessionCategoryPlayAndRecord, AVAudioSessionModeVoiceChat, AVAudioSessionCategoryOptionAllowBluetooth, null)) {
        note("the iPhone would not open a call's audio")
        return null
    }
    if (!PhoneAudio.take()) {
        note("the iPhone would not start its audio")
        return null
    }
    var engine: AVAudioEngine? = null
    try {
        val glasses = session.availableInputs?.mapNotNull { it as? AVAudioSessionPortDescription }
            ?.firstOrNull { it.portType == AVAudioSessionPortBluetoothHFP }
        if (glasses == null) {
            note("the glasses are no Bluetooth headset to this iPhone")
            return null
        }
        if (!routedTo(session, glasses)) {
            note("the iPhone did not take the glasses' microphone")
            return null
        }
        // Made once the route is the headset, so its input has the headset's format.
        val mic = AVAudioEngine().also { engine = it }
        val input = mic.inputNode
        val format = input.outputFormatForBus(0u)
        // With no input to read the format is empty, and a tap on it raises an exception that ends the app.
        if (format.sampleRate <= 0.0 || format.channelCount == 0u) {
            note("the glasses' microphone gave no format")
            return null
        }
        val resampler = PcmResampler(format.sampleRate.toInt(), RATE)
        val kept = ArrayList<ShortArray>()
        input.installTapOnBus(0u, 3_200u, format) { buffer: AVAudioPCMBuffer?, _: AVAudioTime? ->
            val samples = buffer?.samples()
            if (onHeadset(session) && samples != null && samples.isNotEmpty()) {
                val pcm = resampler.push(samples)
                peak(pcm.maxOfOrNull { kotlin.math.abs(it.toInt()) } ?: 0)
                synchronized(kept) { kept += pcm }
            }
        }
        mic.prepare()
        if (!mic.startAndReturnError(null)) {
            input.removeTapOnBus(0u)
            note("the headset recorder did not start")
            return null
        }
        delay(ms)
        input.removeTapOnBus(0u)
        val all = synchronized(kept) { kept.flatMap { it.asIterable() }.toShortArray() }
        if (all.none { it.toInt() != 0 }) {
            note("the headset stayed silent")
            return null
        }
        return pcmToBytes(all)
    } finally {
        engine?.stop()
        PhoneAudio.give()
    }
}

private fun onHeadset(session: AVAudioSession): Boolean =
    session.currentRoute.inputs.any { (it as? AVAudioSessionPortDescription)?.portType == AVAudioSessionPortBluetoothHFP }

/** Whether the input is [port] now, or once iOS has moved the route to it, which takes up to [ROUTE_MS]. */
private suspend fun routedTo(session: AVAudioSession, port: AVAudioSessionPortDescription): Boolean {
    if (onHeadset(session)) return true
    val moved = CompletableDeferred<Unit>()
    val center = NSNotificationCenter.defaultCenter
    val watch = center.addObserverForName(AVAudioSessionRouteChangeNotification, session, null) { _ ->
        if (onHeadset(session)) moved.complete(Unit)
    }
    try {
        if (!session.setPreferredInput(port, null)) return false
        if (onHeadset(session)) return true
        return withTimeoutOrNull(ROUTE_MS) { moved.await() } != null || onHeadset(session)
    } finally {
        center.removeObserver(watch)
    }
}

private const val RATE = 16_000
private const val ROUTE_MS = 4_000L
