package com.macedonga.visor.desktop.ui

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.asComposeShader
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.scale
import com.macedonga.visor.core.design.LightFrame
import com.macedonga.visor.core.design.LightLook
import com.macedonga.visor.core.design.Mood
import com.macedonga.visor.core.design.POOL_PERIOD
import com.macedonga.visor.core.design.POOL_SHADER
import com.macedonga.visor.core.design.flashedCore
import com.macedonga.visor.core.design.poolLevel
import com.macedonga.visor.core.link.LinkState
import com.macedonga.visor.kit.protocol.GlassesStatus
import com.macedonga.visor.kit.protocol.Link
import org.jetbrains.skia.RuntimeEffect
import org.jetbrains.skia.RuntimeShaderBuilder

/** The light the stage shows for what the phone says of the glasses. */
fun moodOf(state: LinkState, status: GlassesStatus?, importing: Boolean): Mood = when {
    state is LinkState.Searching -> Mood.SEARCHING
    state !is LinkState.Connected -> Mood.FAR
    status == null || !status.paired -> Mood.ABSENT
    status.link == Link.CONNECTING -> Mood.SEARCHING
    status.link != Link.CONNECTED -> Mood.FAR
    status.recording == true -> Mood.RECORDING
    importing -> Mood.IMPORTING
    status.charging == true -> Mood.CHARGING
    (status.battery ?: 100) <= CRITICAL_PERCENT -> Mood.LOW_BATTERY
    else -> Mood.CONNECTED
}

const val CRITICAL_PERCENT = 10

/** Steps [frame] towards [look] every frame while this is composed, as the phone does. */
@Composable
fun AnimateLight(frame: LightFrame, look: LightLook) {
    val current = rememberUpdatedState(look)
    LaunchedEffect(frame) {
        var last = 0L
        while (true) {
            withFrameNanos { now ->
                frame.aim(current.value)
                val dt = if (last == 0L) 0f else ((now - last) / 1e9f).coerceAtMost(0.05f)
                last = now
                frame.step(dt)
            }
        }
    }
}

/** The glasses' light on an unseen floor; [center], [radius] and [contact] in canvas widths. The phone's own shader. */
@Composable
fun LightPool(light: LightFrame, center: Offset, radius: Size, contact: Size, modifier: Modifier = Modifier) {
    val shader = remember { runCatching { PoolShader() }.getOrNull() }
    Canvas(modifier) {
        light.tick.longValue
        if (shader != null) shader.draw(this, light, center, radius, contact) else fallback(light, center, radius)
    }
}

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

/** A graphics driver that takes no shader: the same pool as one gradient, without the drift. */
private fun DrawScope.fallback(light: LightFrame, center: Offset, radius: Size) {
    val w = size.width
    val c = Offset(center.x * w, center.y * w)
    val core = light.flashedCore()
    val r = radius.width * w * light.spread
    scale(1f, radius.height / radius.width, pivot = c) {
        drawCircle(
            Brush.radialGradient(listOf(Color(core[0], core[1], core[2]).copy(alpha = light.poolLevel.coerceIn(0f, 1f)), Color.Transparent), c, r),
            radius = r, center = c,
        )
    }
}
