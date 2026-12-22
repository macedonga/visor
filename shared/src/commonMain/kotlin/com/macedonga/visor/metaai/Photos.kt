package com.macedonga.visor.metaai

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.window.DialogProperties

/** The diary's photo at [path], no wider or taller than about [maxSide], decoded once and kept in memory. */
@Composable
expect fun rememberDiaryPhoto(path: String?, maxSide: Int = 1080): State<ImageBitmap?>

/** A picture's colour as one value, for the light to lean towards. */
expect fun averageColor(image: ImageBitmap): Color

/** A dialog over the whole screen, under the bars too. */
internal expect fun wholeScreen(): DialogProperties

/** A picture in [bytes] (PNG, JPEG and the like), decoded whole; null when it is none. */
expect fun imageOf(bytes: ByteArray): ImageBitmap?
