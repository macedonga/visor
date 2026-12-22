@file:OptIn(ExperimentalForeignApi::class)

package com.macedonga.visor.core.design

import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.platform.Font
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import platform.Foundation.NSBundle
import platform.Foundation.NSData
import platform.Foundation.dataWithContentsOfFile
import platform.posix.memcpy

// The app bundles the Android font file as inter.ttf.
private val file: ByteArray by lazy {
    val data = NSBundle.mainBundle.pathForResource("inter", "ttf")?.let { NSData.dataWithContentsOfFile(it) }
    val size = data?.length?.toInt() ?: 0
    ByteArray(size).also { bytes -> if (size > 0) bytes.usePinned { memcpy(it.addressOf(0), data!!.bytes, size.toULong()) } }
}

@OptIn(ExperimentalTextApi::class)
internal actual fun inter(weight: Int, opticalSize: Float): Font = Font(
    identity = "inter-$weight-$opticalSize",
    getData = { file },
    weight = FontWeight(weight),
    variationSettings = FontVariation.Settings(FontVariation.weight(weight), FontVariation.Setting("opsz", opticalSize)),
)
