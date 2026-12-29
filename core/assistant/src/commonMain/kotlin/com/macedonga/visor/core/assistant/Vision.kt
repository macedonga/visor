package com.macedonga.visor.core.assistant

import com.macedonga.visor.core.protocol.Thrift
import kotlin.io.encoding.Base64

/** What a fulfilment request says about the camera. */
internal class Visual(
    // UnderstandingResult.visualContext (2.4): the image itself, when it is small enough to ship inline.
    val inline: ByteArray?,
    val imageUuid: String,
    val captureHandle: String,
    // The glasses decided this question needs the camera (visualContext.requiresImageCapture,
    // UnderstandingResult.imageCaptureConfirmation, OnDeviceIntent.multimodalInvocationConfirmed).
    val glassesWantImage: Boolean,
    // The text the glasses read in the photo (visualContext.ocrText), when it came with the question.
    val ocr: String = "",
    // visualContext.requiresOcr; null when they do not say.
    val requiresOcr: Boolean? = null,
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
                // As in ev65, or plain; a gzip that does not open is no text.
                ocr = context[1].asText().let { glassesOcr(it) ?: it.takeUnless { t -> t.startsWith("H4sI") }.orEmpty() }.trim(),
                requiresOcr = context[10] as? Boolean,
            )
        }
    }
}

/**
 * The glasses' OCR as text, line by line; null when [encoded] is not one. It is base64 of a gzipped struct: {1 lines,
 * each {1 box, 2 word indices}, 2 words, each {2 text}}, lines top to bottom.
 */
internal fun glassesOcr(encoded: String): String? = runCatching {
    val ocr = Thrift.loads(gunzip(Base64.withPadding(Base64.PaddingOption.PRESENT_OPTIONAL).decode(encoded)))
    val words = (ocr[2] as? List<*>).orEmpty().map { it.asStruct()[2].asText() }
    (ocr[1] as? List<*>).orEmpty().map { line ->
        (line.asStruct()[2] as? List<*>).orEmpty().mapNotNull { words.getOrNull((it as? Long)?.toInt() ?: -1) }.joinToString(" ")
    }.filter { it.isNotBlank() }.joinToString("\n")
}.getOrNull()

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
    "qué es esto", "qué es eso", "qué estoy viendo", "qué ves", "delante de mí", "léeme", "lee esto", "traduce esto", "imagen",
    "qu'est-ce que c'est", "c'est quoi", "que vois-tu", "qu'est-ce que je", "devant moi", "décris", "lis ça", "lis-moi", "traduis ça", "image",
    "что это такое", "что это за", "что я вижу", "что ты видишь", "передо мной", "посмотри", "опиши", "прочитай", "прочти", "переведи это", "фото", "фотографию",
)

/** Phrases of languages without spaces between words, or that end a word with more letters: found anywhere. */
private val VISUAL_PARTS = listOf(
    "这是什么", "那是什么", "这个是什么", "那个是什么", "这是啥", "眼前", "面前", "看看这", "看一下这", "看下这", "看到什么", "看到了什么", "看见什么",
    "描述一下", "识别", "读一下", "读出来", "翻译这", "翻译一下这", "这个多少钱", "拍照", "拍张照", "照片",
    "這是什麼", "那是什麼", "看到什麼", "看看這", "翻譯這", "翻譯一下這", "識別", "讀一下",
    "이게 뭐", "이거 뭐", "저게 뭐", "저거 뭐", "이것은 무엇", "눈앞", "내 앞에", "뭐가 보", "무엇이 보", "묘사해", "읽어 줘", "읽어줘", "이거 번역", "사진",
    "これは何", "これはなに", "これ何", "あれは何", "目の前", "何が見え", "読んで", "これを訳", "これを翻訳", "写真",
)

// Whole words only, so "seems" or "outlook" do not count; "inquadr" takes any ending, and "что это" counts only as
// the end of the question: "что это значит" asks for a meaning.
private val VISUAL = Regex("(?<!\\p{L})(" + VISUAL_WORDS.joinToString("|") { Regex.escape(it) } + "|inquadr\\p{L}*|что это(?=\\P{L}*$))(?!\\p{L})|" + VISUAL_PARTS.joinToString("|") { Regex.escape(it) })
