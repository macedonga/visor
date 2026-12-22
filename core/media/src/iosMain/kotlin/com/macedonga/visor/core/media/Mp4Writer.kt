@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)

package com.macedonga.visor.core.media

import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCObjectVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import platform.AVFoundation.AVAssetWriter
import platform.AVFoundation.AVAssetWriterInput
import platform.AVFoundation.AVAssetWriterStatusCompleted
import platform.AVFoundation.AVAssetWriterStatusWriting
import platform.AVFoundation.AVFileTypeMPEG4
import platform.AVFoundation.AVMediaTypeAudio
import platform.AVFoundation.AVMediaTypeVideo
import platform.CoreAudioTypes.AudioStreamBasicDescription
import platform.CoreAudioTypes.AudioStreamPacketDescription
import platform.CoreAudioTypes.kAudioFormatMPEG4AAC
import platform.CoreFoundation.CFRelease
import platform.CoreMedia.CMAudioFormatDescriptionCreate
import platform.CoreMedia.CMAudioSampleBufferCreateReadyWithPacketDescriptions
import platform.CoreMedia.CMFormatDescriptionRef
import platform.CoreMedia.CMFormatDescriptionRefVar
import platform.CoreMedia.CMSampleBufferRef
import platform.CoreMedia.CMSampleBufferRefVar
import platform.CoreMedia.CMTimeMake
import platform.CoreMedia.kCMSampleAttachmentKey_NotSync
import platform.Foundation.NSError
import platform.Foundation.NSURL
import platform.posix.usleep

/**
 * One MP4 written with AVAssetWriter as the frames come: the glasses' video as it is (HEVC or H.264), the audio as
 * AAC, both as they came. Audio before the first video frame is dropped, and everything is timed from that frame. In
 * [realTime] a sample the writer has no room for is dropped; otherwise it waits its turn.
 */
class Mp4Writer(val file: DiskFile, config: ByteArray, audio: AacFormat?, private val realTime: Boolean) {
    private val codec = configCodec(config)
    private val pictures: CMFormatDescriptionRef = checkNotNull(videoFormat(config)) { "the stream's parameter sets do not parse" }
    private val sound: CMFormatDescriptionRef? = audio?.let(::aacDescription)
    private val writer: AVAssetWriter
    private val videoIn: AVAssetWriterInput
    private var audioIn: AVAssetWriterInput? = null
    private var firstPts = -1L
    private var lastPts = 0L
    private var lastAudioPts = -1L

    init {
        try {
            file.delete()
            writer = memScoped {
                val error = alloc<ObjCObjectVar<NSError?>>()
                AVAssetWriter.assetWriterWithURL(NSURL.fileURLWithPath(file.getPath()), fileType = AVFileTypeMPEG4!!, error = error.ptr)
                    ?: error(error.value?.localizedDescription ?: "no writer for ${file.getName()}")
            }
            videoIn = AVAssetWriterInput.assetWriterInputWithMediaType(AVMediaTypeVideo!!, outputSettings = null, sourceFormatHint = pictures)
            videoIn.expectsMediaDataInRealTime = realTime
            check(writer.canAddInput(videoIn)) { "the writer takes no ${codec.label} track" }
            writer.addInput(videoIn)
            audioIn = sound?.let { AVAssetWriterInput.assetWriterInputWithMediaType(AVMediaTypeAudio!!, outputSettings = null, sourceFormatHint = it) }
                ?.takeIf { writer.canAddInput(it) }
                ?.also {
                    it.expectsMediaDataInRealTime = realTime
                    writer.addInput(it)
                }
            check(writer.startWriting()) { writer.error?.localizedDescription ?: "the writer did not start" }
        } catch (e: Throwable) {
            release()
            file.delete()
            throw e
        }
    }

    fun video(frame: VideoFrame) {
        if (firstPts < 0) {
            if (!frame.isKey) return
            firstPts = frame.ptsUs
            writer.startSessionAtSourceTime(CMTimeMake(0, US))
        }
        if (frame.ptsUs < lastPts) return
        val marks = if (frame.isKey) emptyList() else listOf(kCMSampleAttachmentKey_NotSync)
        val sample = frameSample(pictures, frame.codec, frame.data, frame.ptsUs - firstPts, marks) ?: return
        try {
            append(videoIn, sample)
        } finally {
            CFRelease(sample)
        }
        lastPts = frame.ptsUs
    }

    fun audio(packet: AudioPacket) {
        val input = audioIn ?: return
        val format = sound ?: return
        if (firstPts < 0 || packet.ptsUs < firstPts || packet.ptsUs <= lastAudioPts) return
        val sample = aacSample(format, packet.data, packet.ptsUs - firstPts) ?: return
        try {
            append(input, sample)
        } finally {
            CFRelease(sample)
        }
        lastAudioPts = packet.ptsUs
    }

    private fun append(input: AVAssetWriterInput, sample: CMSampleBufferRef) {
        if (writer.status != AVAssetWriterStatusWriting) return
        if (!realTime) {
            var waited = 0
            while (!input.readyForMoreMediaData && waited++ < WAIT_MS) usleep(1_000u)
        }
        if (input.readyForMoreMediaData) input.appendSampleBuffer(sample)
    }

    /** Closes the file; true when it holds a frame. A recording with no frame in it is deleted instead. */
    suspend fun finish(): Boolean {
        val writing = writer.status == AVAssetWriterStatusWriting
        if (firstPts < 0 || !writing) {
            if (writing) writer.cancelWriting()
            release()
            file.delete()
            return false
        }
        videoIn.markAsFinished()
        audioIn?.markAsFinished()
        suspendCoroutine { done -> writer.finishWritingWithCompletionHandler { done.resume(Unit) } }
        release()
        val kept = writer.status == AVAssetWriterStatusCompleted
        if (!kept) file.delete()
        return kept
    }

    private var released = false

    private fun release() {
        if (released) return
        released = true
        CFRelease(pictures)
        sound?.let { CFRelease(it) }
    }

    private companion object {
        const val US = 1_000_000
        // How long a sample waits for room when not in real time.
        const val WAIT_MS = 2_000
    }
}

/** The format of the glasses' AAC, its configuration in the esds form Core Audio keeps for MPEG-4 audio. */
private fun aacDescription(format: AacFormat): CMFormatDescriptionRef? = memScoped {
    val d = alloc<AudioStreamBasicDescription>()
    d.mSampleRate = format.sampleRate.toDouble()
    d.mFormatID = kAudioFormatMPEG4AAC
    d.mFormatFlags = 0u
    d.mBytesPerPacket = 0u
    d.mFramesPerPacket = 1024u
    d.mBytesPerFrame = 0u
    d.mChannelsPerFrame = format.channels.convert()
    d.mBitsPerChannel = 0u
    d.mReserved = 0u
    val cookie = esds(format.asc)
    val out = alloc<CMFormatDescriptionRefVar>()
    val status = cookie.usePinned { CMAudioFormatDescriptionCreate(null, d.ptr, 0u, null, cookie.size.convert(), it.addressOf(0), null, out.ptr) }
    if (status == 0) out.value else null
}

// An ES descriptor around a DecoderConfig (MPEG-4 audio, an audio stream) around the AudioSpecificConfig.
private fun esds(asc: ByteArray): ByteArray {
    fun descriptor(tag: Int, body: ByteArray): ByteArray {
        val n = body.size
        return byteArrayOf(
            tag.toByte(), (0x80 or ((n shr 21) and 0x7F)).toByte(), (0x80 or ((n shr 14) and 0x7F)).toByte(), (0x80 or ((n shr 7) and 0x7F)).toByte(), (n and 0x7F).toByte(),
        ) + body
    }
    val decoder = byteArrayOf(0x40, 0x15, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0) + descriptor(0x05, asc)
    return descriptor(0x03, byteArrayOf(0, 0, 0) + descriptor(0x04, decoder))
}

/** One AAC access unit as a sample of [format] at [ptsUs]. The caller releases it. */
private fun aacSample(format: CMFormatDescriptionRef, data: ByteArray, ptsUs: Long): CMSampleBufferRef? = memScoped {
    val block = blockOf(data) ?: return null
    try {
        val packet = alloc<AudioStreamPacketDescription>()
        packet.mStartOffset = 0
        packet.mVariableFramesInPacket = 0u
        packet.mDataByteSize = data.size.convert()
        val sample = alloc<CMSampleBufferRefVar>()
        if (CMAudioSampleBufferCreateReadyWithPacketDescriptions(null, block, format, 1, CMTimeMake(ptsUs, 1_000_000), packet.ptr, sample.ptr) != 0) return null
        sample.value
    } finally {
        CFRelease(block)
    }
}
