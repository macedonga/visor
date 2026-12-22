package com.macedonga.visor.stage

import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.view.TextureView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleStartEffect
import com.macedonga.visor.core.design.LightFrame

@Composable
actual fun rememberStageHolder(markAtLaunch: Boolean): StageHolder {
    val context = LocalContext.current.applicationContext
    val stage = remember { StageHolder(markAtLaunch) { light, pose -> GlassesRenderer(context, light, pose) } }
    DisposableEffect(stage) { onDispose { stage.destroy() } }
    return stage
}

@Composable
internal actual fun PairView(renderer: GlassesRenderer, modifier: Modifier) {
    AndroidView(factory = { TextureView(it).also(renderer::attach) }, modifier = modifier, onRelease = { renderer.detach(it) })
}

@Composable
internal actual fun Tilt(light: LightFrame, pose: GlassesPose, renderer: GlassesRenderer) {
    val context = LocalContext.current
    LifecycleStartEffect(pose) {
        val sensors = context.getSystemService(SensorManager::class.java)
        val sensor = sensors?.getDefaultSensor(Sensor.TYPE_GRAVITY)
        val follower = TiltFollower(light, pose)
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                val (gx, gy, gz) = event.values
                follower.gravity(gx, gy, gz, event.timestamp)
                renderer.invalidate()
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        sensor?.let { sensors.registerListener(listener, it, SensorManager.SENSOR_DELAY_GAME) }
        onStopOrDispose { sensors?.unregisterListener(listener) }
    }
}
