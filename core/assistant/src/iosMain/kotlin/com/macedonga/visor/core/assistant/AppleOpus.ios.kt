@file:OptIn(ExperimentalForeignApi::class)

package com.macedonga.visor.core.assistant

import kotlinx.cinterop.CPointer
import kotlinx.cinterop.CPointerVar
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.StableRef
import kotlinx.cinterop.UIntVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.asStableRef
import kotlinx.cinterop.convert
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.nativeHeap
import kotlinx.cinterop.plus
import kotlinx.cinterop.pointed
import kotlinx.cinterop.ptr
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.staticCFunction
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.value
import platform.AudioToolbox.AudioConverterDispose
import platform.AudioToolbox.AudioConverterFillComplexBuffer
import platform.AudioToolbox.AudioConverterNew
import platform.AudioToolbox.AudioConverterRef
import platform.AudioToolbox.AudioConverterRefVar
import platform.AudioToolbox.AudioConverterSetProperty
import platform.AudioToolbox.kAudioConverterEncodeBitRate
import platform.CoreAudioTypes.AudioBufferList
import platform.CoreAudioTypes.AudioStreamBasicDescription
import platform.CoreAudioTypes.AudioStreamPacketDescription
import platform.CoreAudioTypes.kAudioFormatFlagIsPacked
import platform.CoreAudioTypes.kAudioFormatFlagIsSignedInteger
import platform.CoreAudioTypes.kAudioFormatLinearPCM
import platform.CoreAudioTypes.kAudioFormatOpus
import platform.posix.memcpy

// Opus through the phone's own codec, AudioToolbox's kAudioFormatOpus (iOS 11 and later): bare packets in or out, as
// MediaCodec gives them on Android, at 48 kHz mono.

private const val RATE = 48_000
// Any status but 0 ends a fill with what is out so far; the converter asks again on the next one.
private const val NOT_YET = 0x6e6f7479

private fun AudioStreamBasicDescription.pcm() {
    mSampleRate = RATE.toDouble()
    mFormatID = kAudioFormatLinearPCM
    mFormatFlags = kAudioFormatFlagIsSignedInteger or kAudioFormatFlagIsPacked
    mBytesPerPacket = 2u
    mFramesPerPacket = 1u
    mBytesPerFrame = 2u
    mChannelsPerFrame = 1u
    mBitsPerChannel = 16u
}

private fun AudioStreamBasicDescription.opus(frames: Int) {
    mSampleRate = RATE.toDouble()
    mFormatID = kAudioFormatOpus
    mFramesPerPacket = frames.toUInt()
    mChannelsPerFrame = 1u
}

/** The input for one fill: the bytes stay put until the converter asks again, as AudioToolbox wants. */
private class Feed {
    var data: CPointer<ByteVar>? = null
    private var capacity = 0
    private var bytes = 0
    private var packets = 0
    private var described = false
    var end = false
    /** The converter asked again after taking everything: it is done with [data]. */
    var asked = false
    private val description = nativeHeap.alloc<AudioStreamPacketDescription>()

    fun load(input: ByteArray, packets: Int, described: Boolean, end: Boolean) {
        if (input.size > capacity) {
            data?.let { nativeHeap.free(it.rawValue) }
            data = nativeHeap.allocArray<ByteVar>(input.size)
            capacity = input.size
        }
        if (input.isNotEmpty()) input.usePinned { memcpy(data, it.addressOf(0), input.size.convert()) }
        bytes = input.size
        this.packets = packets
        this.described = described
        this.end = end
        asked = false
    }

    fun give(ioPackets: CPointer<UIntVar>, ioData: CPointer<AudioBufferList>, descriptions: CPointer<CPointerVar<AudioStreamPacketDescription>>?): Int {
        if (packets == 0) {
            asked = true
            ioPackets.pointed.value = 0u
            return if (end) 0 else NOT_YET
        }
        val list = ioData.pointed
        list.mNumberBuffers = 1u
        list.mBuffers[0].mData = data
        list.mBuffers[0].mDataByteSize = bytes.toUInt()
        list.mBuffers[0].mNumberChannels = 1u
        ioPackets.pointed.value = packets.toUInt()
        if (described) {
            description.mStartOffset = 0
            description.mVariableFramesInPacket = 0u
            description.mDataByteSize = bytes.toUInt()
            descriptions?.pointed?.value = description.ptr
        }
        packets = 0
        return 0
    }

    fun free() {
        data?.let { nativeHeap.free(it.rawValue) }
        data = null
        nativeHeap.free(description.rawPtr)
    }
}

private val supply = staticCFunction {
        _: AudioConverterRef?, ioPackets: CPointer<UIntVar>?, ioData: CPointer<AudioBufferList>?,
        descriptions: CPointer<CPointerVar<AudioStreamPacketDescription>>?, user: COpaquePointer? ->
    user!!.asStableRef<Feed>().get().give(ioPackets!!, ioData!!, descriptions)
}

/** One AudioConverter, from [from] to [to]; throws when the phone has no such codec. */
private class Converter(from: AudioStreamBasicDescription.() -> Unit, to: AudioStreamBasicDescription.() -> Unit) {
    private val converter: AudioConverterRef = memScoped {
        val a = alloc<AudioStreamBasicDescription>().apply(from)
        val b = alloc<AudioStreamBasicDescription>().apply(to)
        val out = alloc<AudioConverterRefVar>()
        val status = AudioConverterNew(a.ptr, b.ptr, out.ptr)
        check(status == 0) { "the phone's Opus codec did not open (status $status)" }
        checkNotNull(out.value) { "the phone's Opus codec did not open" }
    }
    private val feed = Feed()
    private val ref = StableRef.create(feed)

    fun bitRate(bps: Int) = memScoped {
        val v = alloc<UIntVar>().apply { value = bps.toUInt() }
        AudioConverterSetProperty(converter, kAudioConverterEncodeBitRate, 4u, v.ptr)
    }

    /**
     * [input], [packets] packets of it ([described] for a compressed one), until the converter has taken it all: out
     * come packets of at most [maxBytes], [atOnce] a fill, split by their descriptions when [split]. [end] drains.
     */
    fun convert(input: ByteArray, packets: Int, described: Boolean, atOnce: Int, maxBytes: Int, split: Boolean, end: Boolean = false): List<ByteArray> {
        feed.load(input, packets, described, end)
        val out = ArrayList<ByteArray>()
        memScoped {
            val size = atOnce * maxBytes
            val buffer = allocArray<ByteVar>(size)
            val list = alloc<AudioBufferList>()
            val descriptions = if (split) allocArray<AudioStreamPacketDescription>(atOnce) else null
            val count = alloc<UIntVar>()
            var fills = 0
            while (fills++ < MAX_FILLS) {
                list.mNumberBuffers = 1u
                list.mBuffers[0].mNumberChannels = 1u
                list.mBuffers[0].mData = buffer
                list.mBuffers[0].mDataByteSize = size.toUInt()
                count.value = atOnce.toUInt()
                val status = AudioConverterFillComplexBuffer(converter, supply, ref.asCPointer(), count.ptr, list.ptr, descriptions)
                val n = count.value.toInt()
                if (n > 0) collect(out, buffer, list, descriptions, n)
                if (status != 0 && status != NOT_YET) error("the phone's Opus codec failed (status $status)")
                if (n == 0 || (feed.asked && !end)) break
            }
        }
        return out
    }

    private fun collect(
        out: MutableList<ByteArray>, buffer: CPointer<ByteVar>, list: AudioBufferList,
        descriptions: CPointer<AudioStreamPacketDescription>?, n: Int,
    ) {
        if (descriptions == null) {
            out += buffer.readBytes(list.mBuffers[0].mDataByteSize.toInt())
            return
        }
        for (i in 0 until n) {
            val d = descriptions[i]
            out += (buffer + d.mStartOffset)!!.readBytes(d.mDataByteSize.toInt())
        }
    }

    fun close() {
        AudioConverterDispose(converter)
        ref.dispose()
        feed.free()
    }

    private companion object {
        const val MAX_FILLS = 64
    }
}

/** The microphone's Opus to 16 kHz mono, through the phone's own decoder. */
internal class AppleOpusDecoder : OpusDecoder {
    // Opus says how long each packet plays; the converter is made for one length and made again when it changes.
    private var frames = FRAME
    private var converter: Converter? = Converter({ opus(FRAME) }, { pcm() })

    override fun decode(packet: ByteArray, ptsUs: Long, onDropped: () -> Unit): List<ShortArray> = synchronized(this) {
        if (packet.isEmpty()) return emptyList()
        val n = (opusDurationUs(packet) * RATE / 1_000_000).toInt()
        // A packet that plays nothing, as a code-3 packet of no frames, is skipped: a converter for none cannot be made.
        if (n <= 0) return emptyList()
        if (n != frames) {
            // Made before the old one is closed: the phone refuses some lengths, and the old one then stays in use.
            val next = Converter({ opus(n) }, { pcm() })
            converter?.close()
            converter = next
            frames = n
        }
        val codec = converter ?: return emptyList()
        codec.convert(packet, 1, described = true, atOnce = MAX_FRAMES, maxBytes = 2, split = false)
            .map { to16k(bytesToPcm(it)) }.filter { it.isNotEmpty() }
    }

    override fun drain(ptsUs: Long, onPcm: (ShortArray) -> Unit) = Unit

    override fun format(): String = "48000 Hz, 1 ch, 16-bit"

    override fun close(): Unit = synchronized(this) {
        converter?.close()
        converter = null
    }

    // Each 16 kHz sample is the mean of the three it covers, as on Android.
    private fun to16k(pcm: ShortArray): ShortArray = ShortArray(pcm.size / 3) { k ->
        ((pcm[3 * k] + pcm[3 * k + 1] + pcm[3 * k + 2]) / 3).toShort()
    }

    private companion object {
        // 120 ms at 48 kHz, the longest an Opus packet plays.
        const val MAX_FRAMES = 5_760
    }
}

/** Speech to 20 ms 48 kHz mono Opus packets at 32 kbit/s, as on Android, through the phone's own encoder. */
internal class AppleOpusEncoder(fromRate: Int) : OpusEncoder {
    private val resampler = PcmResampler(fromRate, RATE)
    private var pending = ShortArray(0)
    private var converter: Converter? = Converter({ pcm() }, { opus(FRAME) }).also { it.bitRate(32_000) }

    override fun encode(samples: ShortArray): List<OpusPacket> = synchronized(this) {
        val codec = converter ?: return emptyList()
        if (samples.isEmpty()) return emptyList()
        pending += resampler.push(samples)
        val packets = ArrayList<OpusPacket>()
        var at = 0
        while (pending.size - at >= FRAME) {
            packets += frame(codec, pending.copyOfRange(at, at + FRAME))
            at += FRAME
        }
        if (at > 0) pending = pending.copyOfRange(at, pending.size)
        packets
    }

    override fun finish(): List<OpusPacket> = synchronized(this) {
        val codec = converter ?: return emptyList()
        pending += resampler.flush()
        val packets = ArrayList<OpusPacket>()
        var at = 0
        while (at < pending.size) {
            // The last piece is made whole with silence.
            packets += frame(codec, pending.copyOfRange(at, minOf(at + FRAME, pending.size)).copyOf(FRAME))
            at += FRAME
        }
        pending = ShortArray(0)
        packets += codec.convert(ByteArray(0), 0, described = false, atOnce = 4, maxBytes = MAX_PACKET, split = true, end = true).toPackets()
        packets
    }

    private fun frame(codec: Converter, pcm: ShortArray): List<OpusPacket> =
        codec.convert(pcmToBytes(pcm), FRAME, described = false, atOnce = 4, maxBytes = MAX_PACKET, split = true).toPackets()

    private fun List<ByteArray>.toPackets() = filter { it.isNotEmpty() }.map { OpusPacket(it, opusDurationUs(it)) }

    override fun close(): Unit = synchronized(this) {
        converter?.close()
        converter = null
    }

    private companion object {
        // The longest an Opus packet can be.
        const val MAX_PACKET = 1_500
    }
}

// 20 ms at 48 kHz.
private const val FRAME = 960

/** All of [pcm] as Opus packets. */
internal fun appleOpus(pcm: SpeechPcm): List<OpusPacket> {
    val encoder = AppleOpusEncoder(pcm.rate)
    return try {
        encoder.encode(pcm.samples) + encoder.finish()
    } finally {
        encoder.close()
    }
}
