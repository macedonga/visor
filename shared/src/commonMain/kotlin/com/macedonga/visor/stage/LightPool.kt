package com.macedonga.visor.stage

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.scale
import com.macedonga.visor.core.design.LightFrame
import com.macedonga.visor.core.design.flashedCore
import com.macedonga.visor.core.design.poolLevel

/** The glasses' light on an unseen floor, darker where the frame sits; [center], [radius] and [contact] in canvas widths. */
@Composable
expect fun LightPool(light: LightFrame, center: Offset, radius: Size, contact: Size, modifier: Modifier = Modifier)

/** Where the shader cannot run: the same pool as one radial gradient, without the drift. */
internal fun DrawScope.poolGradient(light: LightFrame, center: Offset, radius: Size) {
    val w = size.width
    val c = Offset(center.x * w, center.y * w)
    val core = light.flashedCore()
    val color = Color(core[0], core[1], core[2])
    val r = radius.width * w * light.spread
    scale(1f, radius.height / radius.width, pivot = c) {
        drawCircle(
            Brush.radialGradient(listOf(color.copy(alpha = light.poolLevel.coerceIn(0f, 1f)), Color.Transparent), c, r),
            radius = r,
            center = c,
        )
    }
}
