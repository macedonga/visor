package com.macedonga.visor.stage

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.asComposeShader
import androidx.compose.ui.graphics.drawscope.DrawScope
import com.macedonga.visor.core.design.LightFrame
import com.macedonga.visor.core.design.POOL_PERIOD
import com.macedonga.visor.core.design.POOL_SHADER
import com.macedonga.visor.core.design.flashedCore
import com.macedonga.visor.core.design.poolLevel
import org.jetbrains.skia.RuntimeEffect
import org.jetbrains.skia.RuntimeShaderBuilder

@Composable
actual fun LightPool(light: LightFrame, center: Offset, radius: Size, contact: Size, modifier: Modifier) {
    val shader = remember { runCatching { PoolShader() }.getOrNull() }
    Canvas(modifier) {
        light.tick.longValue
        if (shader != null) shader.draw(this, light, center, radius, contact) else poolGradient(light, center, radius)
    }
}

/** The Android phone's own shader, as a Skia runtime effect. */
private class PoolShader {
    private val builder = RuntimeShaderBuilder(RuntimeEffect.makeForShader(POOL_SHADER))

    fun draw(scope: DrawScope, light: LightFrame, center: Offset, radius: Size, contact: Size) = with(scope) {
        val w = size.width
        val core = light.flashedCore()
        builder.uniform("center", center.x * w, center.y * w)
        builder.uniform("radius", radius.width * w * light.spread, radius.height * w * light.spread)
        builder.uniform("contact", contact.width * w, contact.height * w)
        builder.uniform("shift", ((light.time * 0.07) % POOL_PERIOD).toFloat(), ((light.time * 0.05) % POOL_PERIOD).toFloat())
        builder.uniform("level", light.poolLevel)
        builder.uniform("warp", light.warp)
        builder.uniform("core", core[0], core[1], core[2])
        builder.uniform("rim", light.rim[0], light.rim[1], light.rim[2])
        drawRect(ShaderBrush(builder.makeShader().asComposeShader()))
    }
}
