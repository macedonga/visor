package com.macedonga.visor.core.assistant

/** What a fulfilment request says about the camera. */
internal class Visual(
    // UnderstandingResult.visualContext (2.4): the image itself, when it is small enough to ship inline.
    val inline: ByteArray?,
    val imageUuid: String,
    val captureHandle: String,
    // The glasses decided this question needs the camera (visualContext.requiresImageCapture,
    // UnderstandingResult.imageCaptureConfirmation, OnDeviceIntent.multimodalInvocationConfirmed).
    val glassesWantImage: Boolean,
) {
    val glassesCaptured: Boolean get() = inline != null || imageUuid.isNotEmpty() || captureHandle.isNotEmpty()

    companion object {
        val NONE = Visual(null, "", "", false)

        // Such as IN:DESCRIBE_IMAGE, IN:IMPLICIT_TRANSLATE_IMAGE or IN:EXPLICIT_CAPTURE_SCAN_QR: about what is in view.
        // Not IN:TAKE_PHOTO, which keeps one, IN:IMAGINE_IMAGE, which makes one, nor those about an earlier image.
        private val IMAGE_INTENT = Regex("(DESCRIBE_IMAGE|CAPTION_IMAGE|TRANSLATE_IMAGE|CAPTURE_COPY_TEXT|CAPTURE_SHARE_TEXT|CAPTURE_SCAN_QR)$")

        /** [intent] is what the glasses understood, empty when their understanding does not count. */
        fun from(request: Map<Int, Any?>, intent: String): Visual {
            val understanding = request[2].asStruct()
            val context = understanding[4].asStruct()
            val onDevice = request[55].asStruct()
            val inline = context[4].asBytes().takeIf { it.size > 100 } ?: context[16].asBytes().takeIf { it.size > 100 }
            return Visual(
                inline = inline,
                imageUuid = context[3].asText(),
                captureHandle = context[8].asText(),
                glassesWantImage = context[20] == true || understanding[5] == true || onDevice[8] == true || IMAGE_INTENT.containsMatchIn(intent),
            )
        }
    }
}

/** A question that is about what the wearer is looking at. */
internal fun soundsVisual(transcript: String): Boolean = VISUAL.containsMatchIn(transcript.lowercase())

private val VISUAL_WORDS = listOf(
    "look", "looking", "see", "seeing", "read this", "read that", "read the", "describe", "what is this", "what's this",
    "what is that", "what's that", "in front of me", "identify", "what am i", "which is this", "how much is this",
    "translate this", "picture", "pictures", "photo", "photos",
    "guarda", "vedi", "vedo", "leggi", "leggimi", "descrivi", "descrivimi", "cos'è questo", "cos'è quello", "che cos'è", "cosa c'è",
    "davanti a me", "foto", "cosa sto",
    "nhìn thấy", "đang nhìn", "trước mặt", "cái gì đây", "đây là gì", "cái này là gì", "đọc giúp", "đọc cái", "mô tả",
    "dịch cái này", "tấm ảnh", "bức ảnh",
)

// Whole words only, so "seems" or "outlook" do not count; "inquadr" takes any ending.
private val VISUAL = Regex("(?<!\\p{L})(" + VISUAL_WORDS.joinToString("|") { Regex.escape(it) } + "|inquadr\\p{L}*)(?!\\p{L})")
