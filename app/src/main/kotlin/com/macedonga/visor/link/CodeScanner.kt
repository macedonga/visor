package com.macedonga.visor.link

import android.hardware.camera2.CameraCharacteristics
import android.util.Size
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraInfo
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.MeteringPoint
import androidx.camera.core.Preview
import androidx.camera.core.SurfaceOrientedMeteringPointFactory
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.macedonga.visor.R
import com.macedonga.visor.core.design.Visor
import com.macedonga.visor.settings.RoundIcon
import com.macedonga.visor.ui.VisorIcons
import com.macedonga.visor.ui.rememberHaptics
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.delay
import zxingcpp.BarcodeReader

/**
 * Reads the code a computer shows. The camera is one that can focus, it focuses on the middle when it opens and again
 * every two seconds until a code reads, and a tap focuses where it lands: nobody has to close it and open it again.
 * [onRead] says whether the text was a computer's code; anything else leaves the camera running.
 */
@Composable
fun CodeScanner(onRead: (String) -> Boolean, onClose: () -> Unit, hint: Int = R.string.computers_scan_hint, other: Int = R.string.computers_other_code) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val haptics = rememberHaptics()
    val read by rememberUpdatedState(onRead)
    val view = remember { PreviewView(context).apply { keepScreenOn = true } }
    var camera by remember { mutableStateOf<Camera?>(null) }
    var missing by remember { mutableStateOf(false) }
    var torch by remember { mutableStateOf(false) }
    var done by remember { mutableStateOf(false) }
    var stranger by remember { mutableLongStateOf(0L) }
    var tapped by remember { mutableLongStateOf(0L) }

    DisposableEffect(owner) {
        val main = ContextCompat.getMainExecutor(context)
        val frames = Executors.newSingleThreadExecutor()
        val reader = BarcodeReader(
            BarcodeReader.Options().apply {
                formats = setOf(BarcodeReader.Format.QR_CODE)
                tryHarder = true
                tryRotate = true
                tryInvert = true
                tryDownscale = true
            },
        )
        var last = ""
        val preview = Preview.Builder().build().also { it.surfaceProvider = view.surfaceProvider }
        val analysis = ImageAnalysis.Builder()
            .setResolutionSelector(
                ResolutionSelector.Builder()
                    .setResolutionStrategy(ResolutionStrategy(Size(1280, 720), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER))
                    .build(),
            )
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .build()
        analysis.setAnalyzer(frames) { image ->
            val text = image.use { runCatching { reader.read(it) }.getOrNull()?.firstNotNullOfOrNull { result -> result.text } }
            if (text != null) main.execute {
                if (done) return@execute
                if (read(text)) {
                    done = true
                    haptics.tick()
                } else if (text != last) {
                    // Some other code: say so once, and keep looking.
                    last = text
                    stranger = System.nanoTime()
                }
            }
        }
        val future = ProcessCameraProvider.getInstance(context)
        var provider: ProcessCameraProvider? = null
        var gone = false
        future.addListener({
            // Closed before the camera was ready: nothing is left to unbind it.
            if (gone) return@addListener
            val cameras = runCatching { future.get() }.getOrNull() ?: return@addListener run { missing = true }
            provider = cameras
            val selector = focusing(cameras.availableCameraInfos) ?: return@addListener run { missing = true }
            camera = runCatching { cameras.bindToLifecycle(owner, selector, preview, analysis) }.getOrNull()
            missing = camera == null
        }, main)
        onDispose {
            gone = true
            analysis.clearAnalyzer()
            provider?.unbind(preview, analysis)
            frames.shutdown()
        }
    }

    // Until a code reads: phones that settle on the far wall get pulled back to the screen in front of them.
    LaunchedEffect(camera, done) {
        val bound = camera ?: return@LaunchedEffect
        if (done) return@LaunchedEffect
        val middle = SurfaceOrientedMeteringPointFactory(1f, 1f).createPoint(0.5f, 0.5f)
        while (true) {
            if (System.nanoTime() - tapped > TAP_HOLD_NS) focus(bound, middle)
            delay(REFOCUS_MS)
        }
    }
    LaunchedEffect(stranger) {
        if (stranger == 0L) return@LaunchedEffect
        delay(STRANGER_MS)
        stranger = 0L
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView({ view }, Modifier.fillMaxSize())
        Box(
            Modifier.fillMaxSize().pointerInput(camera) {
                detectTapGestures { at ->
                    val bound = camera ?: return@detectTapGestures
                    tapped = System.nanoTime()
                    focus(bound, view.meteringPointFactory.createPoint(at.x, at.y))
                }
            },
        )
        Box(Modifier.align(Alignment.Center).size(FRAME).border(2.dp, Color.White.copy(alpha = 0.9f), RoundedCornerShape(28.dp)))
        Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 8.dp, vertical = 4.dp)) {
            RoundIcon(VisorIcons.Close, stringResource(R.string.close), onClose, background = SHADE, tint = Color.White)
            Spacer(Modifier.weight(1f))
            if (camera?.cameraInfo?.hasFlashUnit() == true) {
                RoundIcon(
                    VisorIcons.Bolt, stringResource(R.string.computers_torch),
                    onClick = {
                        torch = !torch
                        camera?.cameraControl?.enableTorch(torch)
                    },
                    background = if (torch) Color.White else SHADE, tint = if (torch) Color.Black else Color.White, selected = torch,
                )
            }
        }
        Text(
            stringResource(
                when {
                    missing -> R.string.computers_no_camera
                    stranger != 0L -> other
                    else -> hint
                },
            ),
            style = Visor.type.body, color = Color.White, textAlign = TextAlign.Center,
            modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(horizontal = 32.dp, vertical = 40.dp),
        )
    }
}

private fun focus(camera: Camera, point: MeteringPoint) {
    val action = FocusMeteringAction.Builder(point, FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE)
        // After this the camera goes back to focusing on its own.
        .setAutoCancelDuration(REFOCUS_MS, TimeUnit.MILLISECONDS)
        .build()
    if (camera.cameraInfo.isFocusMeteringSupported(action)) camera.cameraControl.startFocusAndMetering(action)
}

/** A back camera that can focus: a lens with no minimum focus distance is fixed, and reads nothing up close. */
@OptIn(ExperimentalCamera2Interop::class)
private fun focusing(cameras: List<CameraInfo>): CameraSelector? {
    val back = cameras.filter { it.lensFacing == CameraSelector.LENS_FACING_BACK }.ifEmpty { cameras }
    val sharp = back.firstOrNull { info ->
        val nearest = runCatching { Camera2CameraInfo.from(info).getCameraCharacteristic(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) }.getOrNull()
        nearest != null && nearest > 0f
    }
    return (sharp ?: back.firstOrNull())?.cameraSelector
}

private val FRAME = 248.dp
private val SHADE = Color.Black.copy(alpha = 0.45f)
private const val REFOCUS_MS = 2_000L
private const val STRANGER_MS = 2_500L
private const val TAP_HOLD_NS = 4_000_000_000L
