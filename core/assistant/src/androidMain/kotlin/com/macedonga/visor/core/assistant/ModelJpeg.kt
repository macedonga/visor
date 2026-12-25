package com.macedonga.visor.core.assistant

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.media.ExifInterface
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

/**
 * Whatever the glasses or a tool sent, as a JPEG a model takes: the file may be a bare JPEG or HEIC, or
 * packed behind the assistant's event data, so it is searched for an image and re-encoded.
 */
internal fun toModelJpeg(bytes: ByteArray, maxSide: Int = 1568): ByteArray? {
    val (decoded, at) = decodeAt(bytes, 0, maxSide)?.let { it to 0 }
        ?: indexOf(bytes, byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte()))?.let { i -> decodeAt(bytes, i, maxSide)?.let { it to i } }
        ?: indexOf(bytes, "ftyp".toByteArray())?.takeIf { it >= 4 }?.let { i -> decodeAt(bytes, i - 4, maxSide)?.let { it to i - 4 } }
        ?: return null
    val bitmap = upright(decoded, bytes, at)
    val scale = maxSide.toFloat() / maxOf(bitmap.width, bitmap.height)
    val sized = if (scale < 1f) Bitmap.createScaledBitmap(bitmap, (bitmap.width * scale).toInt().coerceAtLeast(1), (bitmap.height * scale).toInt().coerceAtLeast(1), true) else bitmap
    // A JPEG has no transparency: a chart's clear background would turn black.
    val opaque = if (!sized.hasAlpha()) sized else Bitmap.createBitmap(sized.width, sized.height, Bitmap.Config.ARGB_8888).also {
        Canvas(it).apply { drawColor(Color.WHITE); drawBitmap(sized, 0f, 0f, null) }
    }
    val out = ByteArrayOutputStream()
    opaque.compress(Bitmap.CompressFormat.JPEG, 85, out)
    return out.toByteArray()
}

// The glasses' photos are landscape with Exif orientation 6. The decode ignores it and the JPEG made here drops it,
// so without this the model sees a portrait photo on its side (#50).
private fun upright(bitmap: Bitmap, bytes: ByteArray, offset: Int): Bitmap {
    val orientation = runCatching {
        ExifInterface(ByteArrayInputStream(bytes, offset, bytes.size - offset))
            .getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
    }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
    val degrees = when (orientation) {
        ExifInterface.ORIENTATION_ROTATE_90 -> 90f
        ExifInterface.ORIENTATION_ROTATE_180 -> 180f
        ExifInterface.ORIENTATION_ROTATE_270 -> 270f
        else -> return bitmap
    }
    return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, Matrix().apply { postRotate(degrees) }, true)
}

// Decoded at the largest power-of-two reduction that keeps the long side at least [maxSide].
private fun decodeAt(bytes: ByteArray, offset: Int, maxSide: Int): Bitmap? = runCatching {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, offset, bytes.size - offset, bounds)
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide) sample *= 2
    BitmapFactory.decodeByteArray(bytes, offset, bytes.size - offset, BitmapFactory.Options().apply { inSampleSize = sample })
}.getOrNull()

private fun indexOf(haystack: ByteArray, needle: ByteArray): Int? {
    outer@ for (i in 0..haystack.size - needle.size) {
        for (j in needle.indices) if (haystack[i + j] != needle[j]) continue@outer
        return i
    }
    return null
}
