package com.macedonga.visor.stage

import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.scale
import com.macedonga.visor.core.design.LightFrame
import com.macedonga.visor.core.design.POOL_PERIOD
import com.macedonga.visor.core.design.POOL_SHADER
import com.macedonga.visor.core.design.flashedCore
import com.macedonga.visor.core.design.poolLevel

/** The glasses' light on an unseen floor, darker where the frame sits; [center], [radius] and [contact] in canvas widths. */
@Composable
fun LightPool(light: LightFrame, center: Offset, radius: Size, contact: Size, modifier: Modifier = Modifier) {
    val shader = remember { if (Build.VERSION.SDK_INT >= 33) PoolShader() else null }
    Canvas(modifier) {
        light.tick.longValue
        if (Build.VERSION.SDK_INT >= 33 && shader != null) shader.draw(this, light, center, radius, contact) else fallback(light, center, radius)
    }
}

@RequiresApi(33)
private class PoolShader {
    private val shader = RuntimeShader(POOL_SHADER)
    private val brush = ShaderBrush(shader)

    fun draw(scope: DrawScope, light: LightFrame, center: Offset, radius: Size, contact: Size) = with(scope) {
        val w = size.width
        val cx = center.x * w
        val cy = center.y * w
        shader.setFloatUniform("center", cx, cy)
        shader.setFloatUniform("radius", radius.width * w * light.spread, radius.height * w * light.spread)
        shader.setFloatUniform("contact", contact.width * w, contact.height * w)
        // The drift's offsets wrap where the noise repeats, so they stay small however long the light has run.
        shader.setFloatUniform("shift", ((light.time * 0.07) % POOL_PERIOD).toFloat(), ((light.time * 0.05) % POOL_PERIOD).toFloat())
        shader.setFloatUniform("level", light.poolLevel)
        shader.setFloatUniform("warp", light.warp)
        shader.setFloatUniform("core", light.flashedCore())
        shader.setFloatUniform("rim", light.rim)
        drawRect(brush)
    }
}

/** Before Android 13: the same pool as one radial gradient, without the drift. */
private fun DrawScope.fallback(light: LightFrame, center: Offset, radius: Size) {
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
