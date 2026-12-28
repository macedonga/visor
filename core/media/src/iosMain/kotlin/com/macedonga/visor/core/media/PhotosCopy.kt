@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)

package com.macedonga.visor.core.media

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.COpaquePointerVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.readValue
import kotlinx.cinterop.set
import kotlinx.cinterop.value
import platform.AVFoundation.AVAssetReader
import platform.AVFoundation.AVAssetReaderStatusFailed
import platform.AVFoundation.AVAssetReaderTrackOutput
import platform.AVFoundation.AVAssetTrack
import platform.AVFoundation.AVAssetWriter
import platform.AVFoundation.AVAssetWriterInput
import platform.AVFoundation.AVAssetWriterInputMetadataAdaptor
import platform.AVFoundation.AVAssetWriterStatusCompleted
import platform.AVFoundation.AVFileTypeQuickTimeMovie
import platform.AVFoundation.AVMediaTypeAudio
import platform.AVFoundation.AVMediaTypeMetadata
import platform.AVFoundation.AVMediaTypeVideo
import platform.AVFoundation.AVMetadataKeySpaceQuickTimeMetadata
import platform.AVFoundation.AVMutableMetadataItem
import platform.AVFoundation.AVTimedMetadataGroup
import platform.AVFoundation.AVURLAsset
import platform.AVFoundation.formatDescriptions
import platform.AVFoundation.mediaType
import platform.AVFoundation.preferredTransform
import platform.AVFoundation.setKey
import platform.AVFoundation.setKeySpace
import platform.AVFoundation.tracksWithMediaType
import platform.AVFoundation.transform
import platform.CoreFoundation.CFArrayCreate
import platform.CoreFoundation.CFDictionaryCreateMutable
import platform.CoreFoundation.CFDictionaryCreateMutableCopy
import platform.CoreFoundation.CFDictionaryGetValue
import platform.CoreFoundation.CFDictionaryRef
import platform.CoreFoundation.CFDictionarySetValue
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFRetain
import platform.CoreFoundation.CFStringCreateWithCString
import platform.CoreFoundation.CFStringRef
import platform.CoreFoundation.CFURLRef
import platform.CoreFoundation.kCFStringEncodingUTF8
import platform.CoreFoundation.kCFTypeArrayCallBacks
import platform.CoreFoundation.kCFTypeDictionaryKeyCallBacks
import platform.CoreFoundation.kCFTypeDictionaryValueCallBacks
import platform.CoreMedia.CMFormatDescriptionRef
import platform.CoreMedia.CMMetadataFormatDescriptionCreateWithMetadataSpecifications
import platform.CoreMedia.CMMetadataFormatDescriptionRefVar
import platform.CoreMedia.CMTimeCompare
import platform.CoreMedia.CMTimeMake
import platform.CoreMedia.CMTimeRangeMake
import platform.CoreMedia.kCMMetadataBaseDataType_SInt8
import platform.CoreMedia.kCMMetadataBaseDataType_UTF8
import platform.CoreMedia.kCMMetadataFormatDescriptionMetadataSpecificationKey_DataType
import platform.CoreMedia.kCMMetadataFormatDescriptionMetadataSpecificationKey_Identifier
import platform.CoreMedia.kCMMetadataFormatType_Boxed
import platform.CoreMedia.kCMTimeZero
import platform.Foundation.CFBridgingRelease
import platform.Foundation.CFBridgingRetain
import platform.Foundation.NSDate
import platform.Foundation.NSNumber
import platform.Foundation.NSString
import platform.Foundation.NSURL
import platform.Foundation.NSUUID
import platform.Foundation.create
import platform.Foundation.dateWithTimeIntervalSince1970
import platform.ImageIO.CGImageDestinationAddImageFromSource
import platform.ImageIO.CGImageDestinationCreateWithURL
import platform.ImageIO.CGImageDestinationFinalize
import platform.ImageIO.CGImageSourceCopyPropertiesAtIndex
import platform.ImageIO.CGImageSourceCreateWithURL
import platform.ImageIO.CGImageSourceGetType
import platform.ImageIO.kCGImagePropertyMakerAppleDictionary
import platform.Photos.PHAccessLevelAddOnly
import platform.Photos.PHAssetCreationRequest
import platform.Photos.PHAssetResourceTypePairedVideo
import platform.Photos.PHAssetResourceTypePhoto
import platform.Photos.PHAssetResourceTypeVideo
import platform.Photos.PHAuthorizationStatusAuthorized
import platform.Photos.PHAuthorizationStatusLimited
import platform.Photos.PHPhotoLibrary
import platform.darwin.DISPATCH_QUEUE_PRIORITY_DEFAULT
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_global_queue
import platform.darwin.dispatch_group_create
import platform.darwin.dispatch_group_enter
import platform.darwin.dispatch_group_leave
import platform.darwin.dispatch_group_notify
import platform.darwin.dispatch_queue_create

/**
 * A copy of a capture in the iPhone's Photos, taken at [takenAtMs], as Android puts each in the phone's gallery.
 * When [clip] is given for a photo, pairs it as a native Apple Live Photo and falls back to the static photo on error.
 * iOS asks the person once whether Visor may add to Photos. [done] hears null, or why Photos did not take it.
 */
fun copyToPhotos(
    file: DiskFile,
    video: Boolean,
    takenAtMs: Long,
    clip: DiskFile? = null,
    keyFrameUs: Long = -1L,
    onNote: (String) -> Unit = {},
    done: (String?) -> Unit,
) {
    PHPhotoLibrary.requestAuthorizationForAccessLevel(PHAccessLevelAddOnly) { status ->
        if (status != PHAuthorizationStatusAuthorized && status != PHAuthorizationStatusLimited) {
            done("Visor is not allowed to add to Photos")
            return@requestAuthorizationForAccessLevel
        }
        if (video || clip == null || !clip.exists()) {
            saveSingle(file, video, takenAtMs, done)
            return@requestAuthorizationForAccessLevel
        }
        dispatch_async(dispatch_get_global_queue(DISPATCH_QUEUE_PRIORITY_DEFAULT.toLong(), 0u)) {
            saveLivePhoto(file, clip, takenAtMs, keyFrameUs, onNote, done)
        }
    }
}

private fun saveSingle(file: DiskFile, video: Boolean, takenAtMs: Long, done: (String?) -> Unit) {
    PHPhotoLibrary.sharedPhotoLibrary().performChanges({
        val request = PHAssetCreationRequest.creationRequestForAsset()
        // Photos copies the file: the library's own stays where it is.
        request.addResourceWithType(
            if (video) PHAssetResourceTypeVideo else PHAssetResourceTypePhoto,
            fileURL = NSURL.fileURLWithPath(file.getPath()),
            options = null,
        )
        request.creationDate = NSDate.dateWithTimeIntervalSince1970(takenAtMs / 1000.0)
    }) { saved, error -> done(if (saved) null else error?.localizedDescription ?: "no reason given") }
}

private fun saveLivePhoto(
    photo: DiskFile,
    clip: DiskFile,
    takenAtMs: Long,
    keyFrameUs: Long,
    onNote: (String) -> Unit,
    done: (String?) -> Unit,
) {
    val assetId = NSUUID().UUIDString
    val scratch = CaptureLibrary.scratch().apply { mkdirs() }
    val taggedPhoto = DiskFile(scratch, "live-$assetId.heic")
    val taggedVideo = DiskFile(scratch, "live-$assetId.mov")
    fun cleanup() {
        if (taggedPhoto.exists()) taggedPhoto.delete()
        if (taggedVideo.exists()) taggedVideo.delete()
    }
    if (!tagLiveStill(photo, taggedPhoto, assetId)) {
        onNote("Live Photo still tagging failed; saving static photo")
        cleanup()
        saveSingle(photo, video = false, takenAtMs, done)
        return
    }
    remuxLiveClip(clip, taggedVideo, assetId, keyFrameUs) { remuxErr ->
        if (remuxErr != null || !taggedVideo.exists()) {
            onNote("Live Photo clip remux failed (${remuxErr ?: "no output"}); saving static photo")
            cleanup()
            saveSingle(photo, video = false, takenAtMs, done)
            return@remuxLiveClip
        }
        PHPhotoLibrary.sharedPhotoLibrary().performChanges({
            val request = PHAssetCreationRequest.creationRequestForAsset()
            request.addResourceWithType(
                PHAssetResourceTypePhoto,
                fileURL = NSURL.fileURLWithPath(taggedPhoto.getPath()),
                options = null,
            )
            request.addResourceWithType(
                PHAssetResourceTypePairedVideo,
                fileURL = NSURL.fileURLWithPath(taggedVideo.getPath()),
                options = null,
            )
            request.creationDate = NSDate.dateWithTimeIntervalSince1970(takenAtMs / 1000.0)
        }) { saved, error ->
            cleanup()
            if (saved) {
                done(null)
            } else {
                onNote("Live Photo rejected by Photos (${error?.localizedDescription ?: "unknown"}); saving static photo")
                saveSingle(photo, video = false, takenAtMs, done)
            }
        }
    }
}

/**
 * Writes a copy of [src] at [dst] with MakerApple key "17" set to [assetId], preserving existing metadata.
 */
private fun tagLiveStill(src: DiskFile, dst: DiskFile, assetId: String): Boolean {
    @Suppress("UNCHECKED_CAST")
    val srcUrl = CFBridgingRetain(NSURL.fileURLWithPath(src.getPath())) as CFURLRef? ?: return false
    val source = CGImageSourceCreateWithURL(srcUrl, null)
    CFRelease(srcUrl)
    if (source == null) return false
    try {
        val uti = CGImageSourceGetType(source) ?: return false
        @Suppress("UNCHECKED_CAST")
        val dstUrl = CFBridgingRetain(NSURL.fileURLWithPath(dst.getPath())) as CFURLRef? ?: return false
        val dest = CGImageDestinationCreateWithURL(dstUrl, uti, 1u, null)
        CFRelease(dstUrl)
        if (dest == null) return false
        try {
            val props = CGImageSourceCopyPropertiesAtIndex(source, 0u, null)
            val updatedProps = if (props != null) {
                CFDictionaryCreateMutableCopy(null, 0, props)
            } else {
                CFDictionaryCreateMutable(null, 0, kCFTypeDictionaryKeyCallBacks.ptr, kCFTypeDictionaryValueCallBacks.ptr)
            }
            @Suppress("UNCHECKED_CAST")
            val existingMaker = updatedProps?.let {
                CFDictionaryGetValue(it, kCGImagePropertyMakerAppleDictionary) as CFDictionaryRef?
            }
            val maker = if (existingMaker != null) {
                CFDictionaryCreateMutableCopy(null, 0, existingMaker)
            } else {
                CFDictionaryCreateMutable(null, 0, kCFTypeDictionaryKeyCallBacks.ptr, kCFTypeDictionaryValueCallBacks.ptr)
            }
            val key17 = CFStringCreateWithCString(null, "17", kCFStringEncodingUTF8)
            val idStr = CFStringCreateWithCString(null, assetId, kCFStringEncodingUTF8)
            try {
                if (updatedProps == null || maker == null || key17 == null || idStr == null) return false
                CFDictionarySetValue(maker, key17, idStr)
                CFDictionarySetValue(updatedProps, kCGImagePropertyMakerAppleDictionary, maker)
                CGImageDestinationAddImageFromSource(dest, source, 0u, updatedProps)
                return CGImageDestinationFinalize(dest)
            } finally {
                idStr?.let(::CFRelease)
                key17?.let(::CFRelease)
                maker?.let(::CFRelease)
                updatedProps?.let(::CFRelease)
                props?.let(::CFRelease)
            }
        } finally {
            CFRelease(dest)
        }
    } finally {
        CFRelease(source)
    }
}

private const val CONTENT_ID_KEY = "com.apple.quicktime.content.identifier"
private const val STILL_TIME_KEY = "com.apple.quicktime.still-image-time"

private fun cfString(ref: CFStringRef?): String? =
    ref?.let { CFBridgingRelease(CFRetain(it)) as? String }

/**
 * Remuxes [src] into a QuickTime .mov at [dst] without re-encoding, adding the Live Photo content identifier
 * and a still-image-time timed metadata track at [keyFrameUs]. [done] hears null on success or an error reason.
 */
private fun remuxLiveClip(src: DiskFile, dst: DiskFile, assetId: String, keyFrameUs: Long, done: (String?) -> Unit) {
    val asset = AVURLAsset(uRL = NSURL.fileURLWithPath(src.getPath()), options = null)
    val reader = runCatching { AVAssetReader(asset = asset, error = null) }.getOrNull()
        ?: return done("could not create AVAssetReader")
    val writer = runCatching {
        AVAssetWriter(uRL = NSURL.fileURLWithPath(dst.getPath()), fileType = AVFileTypeQuickTimeMovie, error = null)
    }.getOrNull() ?: return done("could not create AVAssetWriter")

    val contentIdItem = AVMutableMetadataItem().apply {
        setKey(NSString.create(string = CONTENT_ID_KEY))
        setKeySpace(AVMetadataKeySpaceQuickTimeMetadata)
        setValue(NSString.create(string = assetId))
        setDataType(cfString(kCMMetadataBaseDataType_UTF8))
    }
    writer.metadata = listOf(contentIdItem)

    val pairs = ArrayList<Pair<AVAssetReaderTrackOutput, AVAssetWriterInput>>()
    val videoTracks = asset.tracksWithMediaType(AVMediaTypeVideo).filterIsInstance<AVAssetTrack>()
    if (videoTracks.isEmpty()) return done("clip has no video track")
    val audioTracks = asset.tracksWithMediaType(AVMediaTypeAudio).filterIsInstance<AVAssetTrack>()

    for (track in videoTracks + audioTracks) {
        val output = AVAssetReaderTrackOutput(track = track, outputSettings = null).apply {
            alwaysCopiesSampleData = false
        }
        if (!reader.canAddOutput(output)) continue
        @Suppress("UNCHECKED_CAST")
        val hint = track.formatDescriptions.firstOrNull()?.let { CFBridgingRetain(it) as CMFormatDescriptionRef? }
        val input = AVAssetWriterInput(mediaType = track.mediaType, outputSettings = null, sourceFormatHint = hint).apply {
            expectsMediaDataInRealTime = false
            if (track.mediaType == AVMediaTypeVideo) transform = track.preferredTransform
        }
        hint?.let(::CFRelease)
        if (!writer.canAddInput(input)) continue
        reader.addOutput(output)
        writer.addInput(input)
        pairs += output to input
    }
    if (pairs.isEmpty()) return done("no readable tracks")

    val (metaFormat, metaStatus) = stillImageTimeFormat()
    if (metaFormat == null) return done("could not create metadata format (status=$metaStatus)")
    val metaInput = AVAssetWriterInput(mediaType = AVMediaTypeMetadata, outputSettings = null, sourceFormatHint = metaFormat).apply {
        expectsMediaDataInRealTime = false
    }
    CFRelease(metaFormat)
    val metaAdaptor = AVAssetWriterInputMetadataAdaptor(assetWriterInput = metaInput)
    if (!writer.canAddInput(metaInput)) return done("writer rejected metadata track")
    writer.addInput(metaInput)

    if (!writer.startWriting()) return done("writer.startWriting: ${writer.error?.localizedDescription ?: "failed"}")
    if (!reader.startReading()) return done("reader.startReading: ${reader.error?.localizedDescription ?: "failed"}")
    writer.startSessionAtSourceTime(kCMTimeZero.readValue())

    val rawStill = if (keyFrameUs >= 0L) CMTimeMake(keyFrameUs, 1_000_000) else CMTimeMake(0, 600)
    val stillTime = if (CMTimeCompare(rawStill, asset.duration) < 0) rawStill else kCMTimeZero.readValue()
    val stillItem = AVMutableMetadataItem().apply {
        setKey(NSString.create(string = STILL_TIME_KEY))
        setKeySpace(AVMetadataKeySpaceQuickTimeMetadata)
        setValue(NSNumber(char = 0))
        setDataType(cfString(kCMMetadataBaseDataType_SInt8))
    }
    val stillGroup = AVTimedMetadataGroup(
        items = listOf(stillItem),
        timeRange = CMTimeRangeMake(start = stillTime, duration = CMTimeMake(1, 600)),
    )
    if (!metaAdaptor.appendTimedMetadataGroup(stillGroup)) {
        return done("appendTimedMetadataGroup: ${writer.error?.localizedDescription ?: "failed"}")
    }
    metaInput.markAsFinished()

    val queue = dispatch_queue_create("com.macedonga.visor.livephoto.remux", null)
    val group = dispatch_group_create()
    for ((output, input) in pairs) {
        dispatch_group_enter(group)
        var finished = false
        input.requestMediaDataWhenReadyOnQueue(queue) {
            if (finished) return@requestMediaDataWhenReadyOnQueue
            while (input.isReadyForMoreMediaData()) {
                val sample = output.copyNextSampleBuffer()
                if (sample != null) {
                    val ok = input.appendSampleBuffer(sample)
                    CFRelease(sample)
                    if (!ok) {
                        finished = true
                        input.markAsFinished()
                        dispatch_group_leave(group)
                        return@requestMediaDataWhenReadyOnQueue
                    }
                } else {
                    finished = true
                    input.markAsFinished()
                    dispatch_group_leave(group)
                    return@requestMediaDataWhenReadyOnQueue
                }
            }
        }
    }
    dispatch_group_notify(group, queue) {
        writer.finishWritingWithCompletionHandler {
            val err = when {
                writer.status != AVAssetWriterStatusCompleted ->
                    "writer status=${writer.status} err=${writer.error?.localizedDescription ?: "none"}"
                reader.status == AVAssetReaderStatusFailed ->
                    "reader failed err=${reader.error?.localizedDescription ?: "none"}"
                else -> null
            }
            done(err)
        }
    }
}

private fun stillImageTimeFormat(): Pair<CMFormatDescriptionRef?, Int> = memScoped {
    val spec = CFDictionaryCreateMutable(null, 2, kCFTypeDictionaryKeyCallBacks.ptr, kCFTypeDictionaryValueCallBacks.ptr)
        ?: return null to -1
    val idVal = CFStringCreateWithCString(null, "mdta/$STILL_TIME_KEY", kCFStringEncodingUTF8)
    try {
        if (idVal == null) return null to -2
        CFDictionarySetValue(spec, kCMMetadataFormatDescriptionMetadataSpecificationKey_Identifier, idVal)
        CFDictionarySetValue(spec, kCMMetadataFormatDescriptionMetadataSpecificationKey_DataType, kCMMetadataBaseDataType_SInt8)
        val values = allocArray<COpaquePointerVar>(1)
        values[0] = spec
        val specsRef = CFArrayCreate(null, values, 1, kCFTypeArrayCallBacks.ptr) ?: return null to -3
        val out = alloc<CMMetadataFormatDescriptionRefVar>()
        val status = CMMetadataFormatDescriptionCreateWithMetadataSpecifications(
            allocator = null,
            metadataType = kCMMetadataFormatType_Boxed,
            metadataSpecifications = specsRef,
            formatDescriptionOut = out.ptr,
        )
        CFRelease(specsRef)
        return (if (status == 0) out.value else null) to status
    } finally {
        idVal?.let(::CFRelease)
        CFRelease(spec)
    }
}
