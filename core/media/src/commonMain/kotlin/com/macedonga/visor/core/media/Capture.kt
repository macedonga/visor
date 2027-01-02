package com.macedonga.visor.core.media

internal const val KIND_VIDEO = 1
internal const val KIND_STILL = 2
internal const val KIND_IMU = 3
internal const val KIND_FRAMES = 4
private val PLAUSIBLE_MILLIS = 1_577_836_800_000..4_102_444_800_000 // 2020 to 2100

// The Display's kinds are the wire CaptureType plus 0xC00 (inferred). Any other kind is classed by its assets.
private const val CAPTURE_VIDEO = 3074L
private const val ASSET_DELIVERED = 0x100000L

data class Asset(val id: String, val typeCode: Long, val size: Long) {
    /** The low byte: 1 video, 2 still, 3 IMU log, 4 frame log. The rest are flags. */
    val kind: Int get() = (typeCode and 0xFF).toInt()

    /** Set once the glasses have handed the asset to a phone. */
    val delivered: Boolean get() = typeCode and ASSET_DELIVERED != 0L

    fun asDelivered() = copy(typeCode = typeCode or ASSET_DELIVERED)
}

/** What a capture is, read from its kind and, where the kind says nothing, from its assets. */
enum class CaptureType { PHOTO, LIVE, VIDEO, OTHER }

/**
 * One entry of the glasses' list. A photo carries a thumbnail, the HEIC still and two sensor logs; a live photo
 * (kind 0) carries a short HEVC clip as well; a video carries the video, one poster still and the logs.
 */
data class Capture(
    val handle: String,
    val kindCode: Long,
    val assets: List<Asset>,
    val timestampNs: Long,
    // Taken with the media orientation at landscape: the glasses keep the portrait frame, the phone crops it.
    val landscape: Boolean = false,
    // The video stabilization it was taken with: 0 Auto-select, 1 High, 2 Medium, 3 Low.
    val steadiness: Int = 0,
) {
    private val stills: List<Asset> get() = assets.filter { it.kind == KIND_STILL }.sortedBy { it.size }

    /** The full-resolution still. A video's only still is its poster, not a photo. */
    val still: Asset? get() = if (kindCode == CAPTURE_VIDEO || stills.size < 2) null else stills.last()

    val type: CaptureType
        get() = when {
            kindCode == CAPTURE_VIDEO -> CaptureType.VIDEO
            still != null -> if (assets.any { it.kind == KIND_VIDEO }) CaptureType.LIVE else CaptureType.PHOTO
            assets.any { it.kind == KIND_VIDEO } -> CaptureType.VIDEO
            else -> CaptureType.OTHER
        }

    val isVideo: Boolean get() = type == CaptureType.VIDEO
    val isMedia: Boolean get() = type != CaptureType.OTHER

    /** The video, or the photo's still. */
    val main: Asset?
        get() = when (type) {
            CaptureType.VIDEO -> assets.filter { it.kind == KIND_VIDEO }.maxByOrNull { it.size }
            CaptureType.PHOTO, CaptureType.LIVE -> still
            CaptureType.OTHER -> null
        }

    /** A live photo's clip. */
    val motion: Asset? get() = if (type == CaptureType.LIVE) assets.filter { it.kind == KIND_VIDEO }.maxByOrNull { it.size } else null

    val imu: Asset? get() = assets.firstOrNull { it.kind == KIND_IMU }
    val frames: Asset? get() = assets.firstOrNull { it.kind == KIND_FRAMES }

    /** Everything an import keeps: the photo or video, a live photo's clip, and the two sensor logs. */
    val wanted: List<Asset> get() = if (isMedia) listOfNotNull(main, motion, imu, frames) else emptyList()

    /** Old firmware lists every asset at 0 bytes, so nothing here tells a photo's still from its thumbnail for sure (#152). */
    val unsized: Boolean get() = assets.isNotEmpty() && assets.all { it.size == 0L }

    /** The small JPEG the glasses make of every capture: a photo's thumbnail, a video's poster. */
    val preview: Asset? get() = stills.firstOrNull()

    // Gen 1 can list several zero-sized stills. The JPEG pushed over Bluetooth
    // may be a different still from the one guessed by size.
    fun <T : Any> cachedPreview(files: Map<String, T>): T? =
        preview?.let { files[it.id] } ?: assets.firstNotNullOfOrNull {
            if (it.kind == KIND_STILL) files[it.id] else null
        } ?: files[handle]

    // A zero-size list gives no reliable ordering. Keep the guessed main ID as the
    // transfer slot, but allow another full still from this capture to fill it.
    internal val ambiguousStill: Boolean get() = unsized && still != null

    internal fun stillCandidates() = assets.filter { it.kind == KIND_STILL }

    /** The main asset has not gone to any phone yet. */
    val isNew: Boolean get() = main?.delivered == false

    val takenAtMillis: Long? get() = (timestampNs / 1_000_000).takeIf { it in PLAUSIBLE_MILLIS }
}
