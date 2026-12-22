@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)

package com.macedonga.visor.core.media

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.pointed
import kotlinx.cinterop.ptr
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import platform.AVFAudio.AVAudioCompressedBuffer
import platform.AVFAudio.AVAudioConverter
import platform.AVFAudio.AVAudioConverterInputStatus_HaveData
import platform.AVFAudio.AVAudioConverterInputStatus_NoDataNow
import platform.AVFAudio.AVAudioEngine
import platform.AVFAudio.AVAudioEngineConfigurationChangeNotification
import platform.AVFAudio.AVAudioFormat
import platform.AVFAudio.AVAudioPCMBuffer
import platform.AVFAudio.AVAudioPlayerNode
import platform.AVFAudio.AVAudioSession
import platform.AVFAudio.AVAudioSessionCategoryPlayback
import platform.CoreAudioTypes.AudioStreamBasicDescription
import platform.CoreAudioTypes.kAudioFormatMPEG4AAC
import platform.Foundation.NSData
import platform.Foundation.NSNotificationCenter
import platform.Foundation.create
import platform.posix.memcpy

/** The glasses' AAC in the iPhone's speaker while [listening]: a converter to PCM and a player node. One per audio format. */
class AacSpeaker(format: AacFormat) {
    private val engine = AVAudioEngine()
    private val player = AVAudioPlayerNode()
    private val pcm = AVAudioFormat(standardFormatWithSampleRate = format.sampleRate.toDouble(), channels = format.channels.convert())
    private val aac: AVAudioFormat = memScoped {
        val d = alloc<AudioStreamBasicDescription>()
        d.mSampleRate = format.sampleRate.toDouble()
        d.mFormatID = kAudioFormatMPEG4AAC
        d.mFormatFlags = 0u
        d.mBytesPerPacket = 0u
        d.mFramesPerPacket = FRAMES.convert()
        d.mBytesPerFrame = 0u
        d.mChannelsPerFrame = format.channels.convert()
        d.mBitsPerChannel = 0u
        d.mReserved = 0u
        AVAudioFormat(streamDescription = d.ptr)
    }
    private val converter = AVAudioConverter(fromFormat = aac, toFormat = pcm)

    var listening = false
        set(value) {
            field = value
            if (value) start() else player.pause()
        }

    init {
        converter.magicCookie = format.asc.usePinned { NSData.create(bytes = it.addressOf(0), length = format.asc.size.convert()) }
        engine.attachNode(player)
        engine.connect(player, to = engine.mainMixerNode, format = pcm)
    }

    // A new route (headphones in or out, a call) stops the engine; it starts again on the new one.
    private val routeChange = NSNotificationCenter.defaultCenter.addObserverForName(AVAudioEngineConfigurationChangeNotification, engine, null) { _ ->
        if (listening) start()
    }

    // Held from the first listen to the release, given back once.
    private var holding = false

    private fun start() {
        AVAudioSession.sharedInstance().setCategory(AVAudioSessionCategoryPlayback, error = null)
        if (!holding) holding = PhoneAudio.take()
        // A player whose engine did not start throws; the next route change tries again.
        if (!engine.running && !engine.startAndReturnError(null)) return
        player.play()
    }

    /** One access unit in; its PCM goes to the speaker. Called from one thread. */
    fun feed(packet: AudioPacket) {
        val size = packet.data.size
        if (size == 0) return
        val compressed = AVAudioCompressedBuffer(format = aac, packetCapacity = 1u, maximumPacketSize = size.convert())
        packet.data.usePinned { memcpy(compressed.data, it.addressOf(0), size.convert()) }
        compressed.byteLength = size.convert()
        compressed.packetCount = 1u
        compressed.packetDescriptions?.get(0)?.let {
            it.mStartOffset = 0
            it.mVariableFramesInPacket = 0u
            it.mDataByteSize = size.convert()
        }
        val out = AVAudioPCMBuffer(pCMFormat = pcm, frameCapacity = FRAMES.convert())
        var given = false
        converter.convertToBuffer(out, error = null) { _, status ->
            if (given) {
                status?.pointed?.value = AVAudioConverterInputStatus_NoDataNow
                null
            } else {
                given = true
                status?.pointed?.value = AVAudioConverterInputStatus_HaveData
                compressed
            }
        }
        if (listening && out.frameLength > 0u && engine.running) player.scheduleBuffer(out, completionHandler = null)
    }

    fun release() {
        NSNotificationCenter.defaultCenter.removeObserver(routeChange)
        player.stop()
        engine.stop()
        if (holding) PhoneAudio.give()
        holding = false
    }

    private companion object {
        // Samples in one AAC-LC access unit.
        const val FRAMES = 1024
    }
}
