package com.macedonga.visor.stage

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import com.macedonga.visor.core.design.LightFrame
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import platform.CoreMotion.CMMotionManager
import platform.Foundation.NSOperationQueue

@Composable
actual fun rememberStageHolder(markAtLaunch: Boolean): StageHolder {
    val stage = remember { StageHolder(markAtLaunch) { light, pose -> GlassesRenderer(light, pose) } }
    DisposableEffect(stage) { onDispose { stage.destroy() } }
    return stage
}

@OptIn(ExperimentalForeignApi::class)
@Composable
internal actual fun Tilt(light: LightFrame, pose: GlassesPose, renderer: GlassesRenderer) {
    DisposableEffect(pose) {
        val motion = CMMotionManager()
        val follower = TiltFollower(light, pose)
        if (motion.deviceMotionAvailable) {
            motion.deviceMotionUpdateInterval = 1.0 / 50
            motion.startDeviceMotionUpdatesToQueue(NSOperationQueue.mainQueue) { data, _ ->
                if (data != null) {
                    // Core Motion's gravity points the other way round from Android's sensor.
                    data.gravity.useContents { follower.gravity(-x.toFloat(), -y.toFloat(), -z.toFloat(), (data.timestamp * 1e9).toLong()) }
                    renderer.invalidate()
                }
            }
        }
        onDispose { motion.stopDeviceMotionUpdates() }
    }
}
