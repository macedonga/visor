package com.macedonga.visor.core.assistant

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * [ms] of the glasses' microphone as a Bluetooth headset (SCO or LE audio), 16 kHz 16-bit mono PCM, with each buffer's
 * peak to [peak]; null when the glasses at [address] are no headset to this phone, the call mic does not reach them,
 * or it stays silent. Never the phone's own microphone.
 */
@SuppressLint("MissingPermission")
internal suspend fun headsetTake(context: Context, address: String?, ms: Long, say: (String) -> Unit, peak: (Int) -> Unit): ByteArray? = withContext(Dispatchers.IO) {
    if (address == null) return@withContext null
    val am = context.getSystemService(AudioManager::class.java)
    val glasses = am.availableCommunicationDevices.firstOrNull { it.isHeadset() && it.address.equals(address, ignoreCase = true) }
    if (glasses == null) {
        say("the glasses are no Bluetooth headset to this phone (${am.availableCommunicationDevices.joinToString { "${it.type}:${it.productName}" }})")
        return@withContext null
    }
    val mode = am.mode
    am.mode = AudioManager.MODE_IN_COMMUNICATION
    try {
        if (!am.setCommunicationDevice(glasses)) {
            say("could not route the call mic to ${glasses.productName}")
            return@withContext null
        }
        val min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = runCatching {
            AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, RATE * 2))
        }.getOrElse { say("no headset recorder: ${it.message}"); return@withContext null }
        // A recorder that comes up uninitialised silently records nothing (seen once in the log), so say so instead.
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            rec.release()
            say("the headset recorder came up uninitialized")
            return@withContext null
        }
        try {
            rec.setPreferredDevice(am.getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull { it.type == glasses.type && it.address.equals(address, ignoreCase = true) })
            rec.startRecording()
            val out = ByteArrayOutputStream()
            val buf = ByteArray(3_200)
            // The headset link takes a second or two to come up, and until it does the recorder is still on the phone's
            // own microphone: nothing read before the route arrives is kept, however loud, so wait for the route, and
            // then for the first sound, or give up.
            val opened = System.currentTimeMillis()
            var routedAfter = -1L
            var waited = -1L
            var routed: AudioDeviceInfo? = null
            var failure = 0
            while (System.currentTimeMillis() - opened < LIVE_WAIT_MS) {
                ensureActive()
                val before = rec.routedDevice
                val n = rec.read(buf, 0, buf.size)
                if (n < 0) {
                    failure = n
                    break
                }
                val device = rec.routedDevice
                // The route can move during a read, and the buffer then holds a mix of the glasses and the phone: keep
                // only the reads that began and ended on the glasses.
                if (!before.isGlasses(glasses, address) || !device.isGlasses(glasses, address)) continue
                routed = device
                if (routedAfter < 0) routedAfter = System.currentTimeMillis() - opened
                if ((0 until n).any { buf[it].toInt() != 0 }) {
                    waited = System.currentTimeMillis() - opened
                    out.write(buf, 0, n)
                    break
                }
            }
            if (failure < 0) {
                say("the headset recorder failed ($failure)")
                return@withContext null
            }
            val reached = routed
            if (reached == null) {
                say("the call mic went to ${rec.routedDevice.describe()} after ${System.currentTimeMillis() - opened} ms, not the glasses")
                return@withContext null
            }
            if (waited < 0) {
                say("headset from ${glasses.productName} stayed silent for $LIVE_WAIT_MS ms")
                return@withContext null
            }
            var loudest = peakOf(buf, out.size())
            val end = System.currentTimeMillis() + ms
            while (System.currentTimeMillis() < end) {
                ensureActive()
                val before = rec.routedDevice
                val n = rec.read(buf, 0, buf.size)
                if (n < 0) {
                    say("the headset recorder failed ($n)")
                    break
                }
                if (n == 0) continue
                val device = rec.routedDevice
                // A call or another app can take the route mid-take, and a take is never worth keeping if any part of
                // it came from the phone's own microphone.
                if (!before.isGlasses(glasses, address) || !device.isGlasses(glasses, address)) {
                    say("the call mic left the glasses mid-take (${before.describe()}, then ${device.describe()})")
                    return@withContext null
                }
                out.write(buf, 0, n)
                val p = peakOf(buf, n)
                peak(p)
                loudest = maxOf(loudest, p)
            }
            val pcm = out.toByteArray()
            say("headset take from ${glasses.productName} (type ${glasses.type}, routed to ${reached.productName}): ${pcm.size / CustomWakeWord.BYTES_PER_MS} ms, peak $loudest, routed after $routedAfter ms, live after $waited ms")
            pcm
        } finally {
            runCatching { rec.stop() }
            rec.release()
        }
    } finally {
        am.clearCommunicationDevice()
        am.mode = mode
    }
}

/**
 * The glasses' microphone as a Bluetooth headset, 16 kHz 16-bit mono PCM to [onPcm] in chunks of 100 ms, until
 * cancelled. Never the phone's own microphone: a recording Android moves off the glasses is routed back, and nothing
 * from elsewhere reaches [onPcm]. Returns why it could not start or go on.
 */
@SuppressLint("MissingPermission")
suspend fun headsetListen(context: Context, address: String?, onPcm: (ShortArray) -> Unit): String = withContext(Dispatchers.IO) {
    if (address == null) return@withContext "the glasses are not connected over Bluetooth"
    val am = context.getSystemService(AudioManager::class.java)
    val glasses = am.availableCommunicationDevices.firstOrNull { it.isHeadset() && it.address.equals(address, ignoreCase = true) }
        ?: return@withContext "the glasses are no Bluetooth headset to this phone"
    val mode = am.mode
    am.mode = AudioManager.MODE_IN_COMMUNICATION
    try {
        if (!am.setCommunicationDevice(glasses)) return@withContext "could not route the call mic to the glasses"
        val min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = runCatching {
            AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, RATE * 2))
        }.getOrElse { return@withContext "no headset recorder: ${it.message}" }
        try {
            rec.setPreferredDevice(am.getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull { it.type == glasses.type && it.address.equals(address, ignoreCase = true) })
            rec.startRecording()
            val chunk = ShortArray(RATE / 10)
            var checked = System.currentTimeMillis()
            var read = 0
            while (read >= 0) {
                ensureActive()
                read = rec.read(chunk, 0, chunk.size)
                val onGlasses = rec.routedDevice?.isHeadset() == true
                // Another user of the call mic, such as a call, can take the route: ask for it back now and then.
                val now = System.currentTimeMillis()
                if (!onGlasses && now - checked > ROUTE_CHECK_MS) {
                    checked = now
                    am.setCommunicationDevice(glasses)
                }
                if (onGlasses && read > 0) onPcm(chunk.copyOf(read))
            }
            "the headset recorder failed ($read)"
        } finally {
            runCatching { rec.stop() }
            rec.release()
        }
    } finally {
        am.clearCommunicationDevice()
        am.mode = mode
    }
}

private fun AudioDeviceInfo.isHeadset() = type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || type == AudioDeviceInfo.TYPE_BLE_HEADSET

/** Whether this input, if any, is the headset at [address]: never the phone's own microphone. */
private fun AudioDeviceInfo?.isGlasses(glasses: AudioDeviceInfo, address: String) =
    this != null && isHeadset() && type == glasses.type && this.address.equals(address, ignoreCase = true)

/** What this input is, for a note: its name and type, or that there was none. No address: people share the log. */
private fun AudioDeviceInfo?.describe() = this?.let { "${it.productName} (type ${it.type})" } ?: "nothing"

/** The loudest of the first [n] bytes of 16-bit little-endian PCM. */
private fun peakOf(pcm: ByteArray, n: Int): Int {
    var peak = 0
    for (k in 0 until n / 2) peak = maxOf(peak, kotlin.math.abs((pcm[k * 2].toInt() and 0xFF) or (pcm[k * 2 + 1].toInt() shl 8)))
    return peak
}

private const val RATE = 16_000
private const val LIVE_WAIT_MS = 4_000L
private const val ROUTE_CHECK_MS = 2_000L
