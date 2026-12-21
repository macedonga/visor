package com.macedonga.visor.desktop.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.macedonga.visor.core.design.LightFrame
import com.macedonga.visor.core.design.Visor
import com.macedonga.visor.core.design.ghostLook
import com.macedonga.visor.desktop.App
import com.macedonga.visor.desktop.T

/** No phone is linked: one code, and the three steps that read it. */
@Composable
fun Pairing(app: App) {
    val code = remember { app.code() }
    // Looks for the phone that read the code for as long as the code is on screen.
    LaunchedEffect(code) { app.link.pair(code) }
    val light = remember { LightFrame() }
    AnimateLight(light, ghostLook(Visor.colors))
    val left by app.link.left.collectAsState()

    Box(Modifier.fillMaxSize().background(Visor.colors.canvas)) {
        LightPool(light, Offset(0.5f, 0.02f), Size(0.5f, 0.2f), Size(0.001f, 0.001f), Modifier.fillMaxWidth().aspectRatio(2f))
        Row(Modifier.align(Alignment.Center), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(56.dp)) {
            Box(Modifier.clip(RoundedCornerShape(24.dp)).background(Visor.colors.raised).padding(20.dp)) {
                Code(code.url(), Modifier.size(248.dp))
            }
            Column(Modifier.width(340.dp)) {
                // Sent back here by the phone: the title says so, and the code is not a surprise.
                Text(if (left != null) T.pairAgain else T.pairTitle, style = Visor.type.display, color = Visor.colors.textPrimary)
                Gap(28.dp)
                for ((i, step) in listOf(T.pairStep1, T.pairStep2, T.pairStep3).withIndex()) {
                    Row(Modifier.padding(bottom = 14.dp)) {
                        Text("${i + 1}", style = Visor.type.body, color = Visor.colors.textTertiary, modifier = Modifier.width(22.dp))
                        Text(step, style = Visor.type.body, color = Visor.colors.textPrimary)
                    }
                }
                // The code is looked for from the moment it shows: said, so the screen is not taken for a still one.
                Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Spinner(14.dp, Visor.colors.textSecondary)
                    Text(T.looking, style = Visor.type.label, color = Visor.colors.textSecondary, modifier = Modifier.padding(start = 10.dp))
                }
            }
        }
    }
}

/**
 * The code, coarse on purpose: a short address at the middle correction level, black on a white tile with its quiet
 * border, so a phone reads it from across a desk even before its camera has settled.
 */
@Composable
private fun Code(text: String, modifier: Modifier) {
    val matrix = remember(text) {
        QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M, EncodeHintType.MARGIN to 0))
    }
    Canvas(modifier.clip(RoundedCornerShape(10.dp)).background(Color.White)) {
        val cells = matrix.width + 2 * QUIET
        val cell = size.minDimension / cells
        for (y in 0 until matrix.height) {
            for (x in 0 until matrix.width) {
                // A hair of overlap, so no line of the tile shows between two cells.
                if (matrix[x, y]) drawRect(Color.Black, Offset((x + QUIET) * cell, (y + QUIET) * cell), Size(cell + 0.5f, cell + 0.5f))
            }
        }
    }
}

private const val QUIET = 4
