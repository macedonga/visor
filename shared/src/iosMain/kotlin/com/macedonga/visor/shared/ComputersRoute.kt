@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)

package com.macedonga.visor.shared

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.UIKitInteropProperties
import androidx.compose.ui.viewinterop.UIKitView
import com.macedonga.visor.computers.ComputerDoor
import com.macedonga.visor.computers.ComputersPage
import com.macedonga.visor.computers.ComputersPageModel
import com.macedonga.visor.core.design.Visor
import com.macedonga.visor.core.protocol.currentTimeMillis
import com.macedonga.visor.res.Res
import com.macedonga.visor.res.ai_paste
import com.macedonga.visor.res.close
import com.macedonga.visor.res.computers_camera_denied
import com.macedonga.visor.res.computers_network_denied
import com.macedonga.visor.res.computers_no_camera
import com.macedonga.visor.res.computers_other_code
import com.macedonga.visor.res.computers_scan_hint
import com.macedonga.visor.res.computers_torch
import com.macedonga.visor.settings.ActionPill
import com.macedonga.visor.settings.RoundIcon
import com.macedonga.visor.ui.BackHandler
import com.macedonga.visor.ui.VisorIcons
import com.macedonga.visor.ui.rememberHaptics
import com.macedonga.visor.ui.stringResource
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.CValue
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import platform.AVFoundation.AVAuthorizationStatusAuthorized
import platform.AVFoundation.AVAuthorizationStatusNotDetermined
import platform.AVFoundation.AVCaptureAutoFocusRangeRestrictionNear
import platform.AVFoundation.AVCaptureConnection
import platform.AVFoundation.AVCaptureDevice
import platform.AVFoundation.AVCaptureDeviceInput
import platform.AVFoundation.AVCaptureFocusModeAutoFocus
import platform.AVFoundation.AVCaptureFocusModeContinuousAutoFocus
import platform.AVFoundation.AVCaptureMetadataOutput
import platform.AVFoundation.AVCaptureMetadataOutputObjectsDelegateProtocol
import platform.AVFoundation.AVCaptureOutput
import platform.AVFoundation.AVCaptureSession
import platform.AVFoundation.AVCaptureTorchModeOff
import platform.AVFoundation.AVCaptureTorchModeOn
import platform.AVFoundation.AVCaptureVideoPreviewLayer
import platform.AVFoundation.AVLayerVideoGravityResizeAspectFill
import platform.AVFoundation.AVMediaTypeVideo
import platform.AVFoundation.AVMetadataMachineReadableCodeObject
import platform.AVFoundation.AVMetadataObjectTypeQRCode
import platform.AVFoundation.authorizationStatusForMediaType
import platform.AVFoundation.autoFocusRangeRestriction
import platform.AVFoundation.autoFocusRangeRestrictionSupported
import platform.AVFoundation.focusMode
import platform.AVFoundation.focusPointOfInterest
import platform.AVFoundation.focusPointOfInterestSupported
import platform.AVFoundation.hasTorch
import platform.AVFoundation.isFocusModeSupported
import platform.AVFoundation.requestAccessForMediaType
import platform.AVFoundation.torchMode
import platform.CoreGraphics.CGPoint
import platform.CoreGraphics.CGPointMake
import platform.UIKit.UIApplication
import platform.darwin.NSObject
import org.jetbrains.compose.resources.StringResource
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue
import platform.darwin.dispatch_queue_create

/**
 * Computers on an iPhone: the shared page over this phone's door, with its own reader for the code. The code may also
 * be pasted, or come as a visor:// link the camera app opened.
 */
@Composable
internal fun ComputersRoute(door: ComputerDoor) {
    val scope = rememberCoroutineScope()
    val page = remember(door) { ComputersPageModel(door, scope) }
    var reading by remember { mutableStateOf(false) }
    var camera by remember { mutableStateOf(false) }
    // The wait goes nowhere while iOS keeps Visor off the local network.
    (door as? IosComputers)?.let { ios ->
        LaunchedEffect(ios) {
            combine(ios.refused, ios.waiting) { refused, waiting -> refused && waiting }.collect { if (it) page.say(Res.string.computers_network_denied) }
        }
    }
    ComputersPage(
        page,
        onLink = {
            askCamera { granted ->
                camera = granted
                reading = true
            }
        },
        onAccept = page::accept,
    )
    if (reading) {
        BackHandler(true) { reading = false }
        CodeReader(
            camera,
            onRead = { text -> door.read(text).also { if (it) reading = false } },
            onClose = { reading = false },
        )
    }
}

/** Asks for the camera where iOS has not yet; [then] on the main thread with the answer. */
internal fun askCamera(then: (Boolean) -> Unit) {
    when (AVCaptureDevice.authorizationStatusForMediaType(AVMediaTypeVideo)) {
        AVAuthorizationStatusAuthorized -> then(true)
        AVAuthorizationStatusNotDetermined -> AVCaptureDevice.requestAccessForMediaType(AVMediaTypeVideo) { granted ->
            dispatch_async(dispatch_get_main_queue()) { then(granted) }
        }
        else -> then(false)
    }
}

/**
 * Reads the code a computer shows, as Android's reader does: the back camera focusing near and where a tap lands, a
 * light where there is one. [onRead] says whether the text was a computer's code; anything else leaves the camera
 * running. Without the camera ([allowed] false, or none) the link can still be pasted.
 */
@Composable
internal fun CodeReader(
    allowed: Boolean, onRead: (String) -> Boolean, onClose: () -> Unit,
    hint: StringResource = Res.string.computers_scan_hint, other: StringResource = Res.string.computers_other_code,
) {
    val haptics = rememberHaptics()
    val read by rememberUpdatedState(onRead)
    val density = LocalDensity.current.density
    var done by remember { mutableStateOf(false) }
    var stranger by remember { mutableLongStateOf(0L) }
    var torch by remember { mutableStateOf(false) }
    var last by remember { mutableStateOf("") }
    val take: (String) -> Unit = { text ->
        if (!done) {
            if (read(text)) {
                done = true
                haptics.tick()
            } else if (text != last) {
                // Some other code: say so once, and keep looking.
                last = text
                stranger = currentTimeMillis()
            }
        }
    }
    val reader = remember(allowed) { if (allowed) CameraReader() else null }
    val missing = reader?.device == null

    DisposableEffect(reader) {
        reader?.start { take(it) }
        UIApplication.sharedApplication.idleTimerDisabled = true
        onDispose {
            reader?.stop()
            UIApplication.sharedApplication.idleTimerDisabled = false
        }
    }
    LaunchedEffect(stranger) {
        if (stranger == 0L) return@LaunchedEffect
        delay(STRANGER_MS)
        stranger = 0L
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (reader != null && !missing) {
            UIKitView(factory = { LayerHost(reader.preview) }, modifier = Modifier.fillMaxSize(), properties = UIKitInteropProperties(interactionMode = null))
            Box(Modifier.fillMaxSize().pointerInput(reader) { detectTapGestures { at -> reader.focus(CGPointMake(at.x / density.toDouble(), at.y / density.toDouble())) } })
        }
        Box(Modifier.align(Alignment.Center).size(FRAME).border(2.dp, Color.White.copy(alpha = 0.9f), RoundedCornerShape(28.dp)))
        Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 8.dp, vertical = 4.dp)) {
            RoundIcon(VisorIcons.Close, stringResource(Res.string.close), onClose, background = SHADE, tint = Color.White)
            Spacer(Modifier.weight(1f))
            if (reader?.device?.hasTorch == true) {
                RoundIcon(
                    VisorIcons.Bolt, stringResource(Res.string.computers_torch),
                    onClick = {
                        torch = !torch
                        reader.torch(torch)
                    },
                    background = if (torch) Color.White else SHADE, tint = if (torch) Color.Black else Color.White, selected = torch,
                )
            }
        }
        Column(
            Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(horizontal = 32.dp, vertical = 40.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                stringResource(
                    when {
                        stranger != 0L -> other
                        !allowed -> Res.string.computers_camera_denied
                        missing -> Res.string.computers_no_camera
                        else -> hint
                    },
                ),
                style = Visor.type.body, color = Color.White, textAlign = TextAlign.Center,
            )
            // The link the computer shows can be copied there and pasted here, the camera or not.
            ActionPill(stringResource(Res.string.ai_paste), { pasteboardText()?.trim()?.takeIf { it.isNotEmpty() }?.let(take) }, Modifier.padding(top = 18.dp))
        }
    }
}

/** The back camera, its picture as a layer, and the QR codes it reads. Started and stopped off the main thread. */
private class CameraReader {
    val device: AVCaptureDevice? = AVCaptureDevice.defaultDeviceWithMediaType(AVMediaTypeVideo)
    private val session = AVCaptureSession()
    val preview = AVCaptureVideoPreviewLayer(session = session).apply { videoGravity = AVLayerVideoGravityResizeAspectFill }
    private val queue = dispatch_queue_create("visor.reader", null)

    // AVFoundation keeps only a weak hold on its delegate.
    private var delegate: CodeSeen? = null

    fun start(seen: (String) -> Unit) {
        val camera = device ?: return
        val input = AVCaptureDeviceInput.deviceInputWithDevice(camera, null) ?: return
        val output = AVCaptureMetadataOutput()
        session.beginConfiguration()
        if (session.canAddInput(input)) session.addInput(input)
        if (session.canAddOutput(output)) session.addOutput(output)
        session.commitConfiguration()
        if (AVMetadataObjectTypeQRCode !in output.availableMetadataObjectTypes) return
        output.metadataObjectTypes = listOf(AVMetadataObjectTypeQRCode)
        delegate = CodeSeen(seen).also { output.setMetadataObjectsDelegate(it, dispatch_get_main_queue()) }
        configure {
            // A code on a screen is close: focus near, and keep focusing.
            if (camera.autoFocusRangeRestrictionSupported) camera.autoFocusRangeRestriction = AVCaptureAutoFocusRangeRestrictionNear
            if (camera.isFocusModeSupported(AVCaptureFocusModeContinuousAutoFocus)) camera.focusMode = AVCaptureFocusModeContinuousAutoFocus
        }
        dispatch_async(queue) { session.startRunning() }
    }

    fun stop() {
        configure { if (device?.hasTorch == true) device.torchMode = AVCaptureTorchModeOff }
        dispatch_async(queue) { session.stopRunning() }
    }

    /** Focuses where [at], in the preview's points, lands; the camera then goes back to focusing on its own. */
    fun focus(at: CValue<CGPoint>) {
        val camera = device ?: return
        if (!camera.focusPointOfInterestSupported || !camera.isFocusModeSupported(AVCaptureFocusModeAutoFocus)) return
        val point = preview.captureDevicePointOfInterestForPoint(at)
        configure {
            camera.focusPointOfInterest = point
            camera.focusMode = AVCaptureFocusModeAutoFocus
        }
        dispatch_async(queue) {
            platform.Foundation.NSThread.sleepForTimeInterval(REFOCUS_MS / 1000.0)
            configure { if (camera.isFocusModeSupported(AVCaptureFocusModeContinuousAutoFocus)) camera.focusMode = AVCaptureFocusModeContinuousAutoFocus }
        }
    }

    fun torch(on: Boolean) = configure { device?.torchMode = if (on) AVCaptureTorchModeOn else AVCaptureTorchModeOff }

    private fun configure(change: () -> Unit) {
        val camera = device ?: return
        if (!camera.lockForConfiguration(null)) return
        runCatching(change)
        camera.unlockForConfiguration()
    }
}

private class CodeSeen(private val seen: (String) -> Unit) : NSObject(), AVCaptureMetadataOutputObjectsDelegateProtocol {
    override fun captureOutput(output: AVCaptureOutput, didOutputMetadataObjects: List<*>, fromConnection: AVCaptureConnection) {
        didOutputMetadataObjects.firstNotNullOfOrNull { (it as? AVMetadataMachineReadableCodeObject)?.stringValue }?.let(seen)
    }
}

private val FRAME = 248.dp
private val SHADE = Color.Black.copy(alpha = 0.45f)
private const val REFOCUS_MS = 2_000L
private const val STRANGER_MS = 2_500L
