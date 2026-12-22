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
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.drawscope.DrawScope
import com.macedonga.visor.core.design.LightFrame
import com.macedonga.visor.core.design.POOL_PERIOD
import com.macedonga.visor.core.design.POOL_SHADER
import com.macedonga.visor.core.design.flashedCore
import com.macedonga.visor.core.design.poolLevel

@Composable
actual fun LightPool(light: LightFrame, center: Offset, radius: Size, contact: Size, modifier: Modifier) {
    val shader = remember { if (Build.VERSION.SDK_INT >= 33) PoolShader() else null }
    Canvas(modifier) {
        light.tick.longValue
        if (Build.VERSION.SDK_INT >= 33 && shader != null) shader.draw(this, light, center, radius, contact) else poolGradient(light, center, radius)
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
