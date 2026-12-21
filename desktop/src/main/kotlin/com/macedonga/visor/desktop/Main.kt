package com.macedonga.visor.desktop

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Notification
import androidx.compose.ui.window.Tray
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.application
import androidx.compose.ui.window.isTraySupported
import androidx.compose.ui.window.rememberTrayState
import androidx.compose.ui.window.rememberWindowState
import com.macedonga.visor.core.design.VisorColors
import com.macedonga.visor.core.design.VisorTheme
import com.macedonga.visor.core.design.VisorTypography
import com.macedonga.visor.core.link.LinkState
import com.macedonga.visor.desktop.stage.LiveStage
import com.macedonga.visor.desktop.ui.Keys
import com.macedonga.visor.desktop.ui.LocalKeys
import com.macedonga.visor.desktop.ui.LocalScreen
import com.macedonga.visor.desktop.ui.Screen
import com.macedonga.visor.desktop.ui.Shell
import com.macedonga.visor.desktop.ui.shown
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import org.jetbrains.skia.Image
import java.awt.Dimension
import java.io.File
import javax.swing.UIManager
import kotlin.system.exitProcess

/** The phone's type, a size down: a window is read from closer than it is wide. */
internal fun deskType(): VisorTypography = VisorTypography().let { phone ->
    phone.copy(
        display = phone.display.copy(fontSize = 34.sp, lineHeight = 38.sp),
        title = phone.title.copy(fontSize = 24.sp, lineHeight = 30.sp),
        heading = phone.heading.copy(fontSize = 15.sp, lineHeight = 20.sp, letterSpacing = (-0.008).em),
        body = phone.body.copy(fontSize = 14.sp, lineHeight = 20.sp, letterSpacing = (-0.004).em),
        label = phone.label.copy(fontSize = 12.sp, lineHeight = 16.sp),
        readout = phone.readout.copy(fontSize = 44.sp, lineHeight = 46.sp),
    )
}

@OptIn(FlowPreview::class)
fun main(args: Array<String>) {
    // `--fake` runs against a phone made of nothing, with its own files, so the real link is never touched.
    val fake = "--fake" in args
    // Opened by the system when the person signs in, and asked to keep out of the way: no window until it is asked for.
    val hidden = Autostart.HIDDEN in args
    val dir = if (fake) File(Platform.data, "fake") else Platform.data
    if ("--fresh" in args && fake) dir.deleteRecursively()
    var show: () -> Unit = {}
    val single = Single.claim(dir) ?: exitProcess(0)
    single.listen { show() }
    runCatching { UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName()) }

    val app = App(dir, fake)
    app.start()
    // The pair is drawn live: its model is read while the window comes up.
    LiveStage.start(app.log.area("app"))
    val icon = BitmapPainter(Image.makeFromEncoded(App::class.java.getResourceAsStream("/icon.png")!!.use { it.readBytes() }).toComposeImageBitmap())
    val type = deskType()

    application {
        val choices by app.prefs.value.collectAsState()
        // Without a tray there would be no way back to a window that never came up.
        var open by remember { mutableStateOf(!hidden || !isTraySupported) }
        var front by remember { mutableStateOf(0) }
        show = {
            open = true
            front++
        }
        val quit = {
            app.close()
            exitApplication()
        }
        val state = rememberWindowState(
            placement = if (choices.maximized) WindowPlacement.Maximized else WindowPlacement.Floating,
            position = WindowPosition(Alignment.Center), size = DpSize(choices.width.dp, choices.height.dp),
        )
        LaunchedEffect(state) {
            snapshotFlow { Triple(state.size, state.placement, state.isMinimized) }.debounce(600).collect { (size, placement, hidden) ->
                // Full screen is for now: the next start is as the window was before it.
                if (hidden || placement == WindowPlacement.Fullscreen) return@collect
                app.prefs.change {
                    if (placement == WindowPlacement.Floating) it.copy(width = size.width.value.toInt(), height = size.height.value.toInt(), maximized = false)
                    else it.copy(maximized = placement == WindowPlacement.Maximized)
                }
            }
        }
        // In the tray for as long as it runs, window or no window: the way back in, and how the phone and the glasses are.
        val tray = rememberTrayState()
        if (isTraySupported) {
            val link by app.phone.state.collectAsState()
            val live by app.live.state.collectAsState()
            val fresh by app.importer.fresh.collectAsState()
            val pair = shown(app, null)
            val phone = when (val s = link) {
                is LinkState.Connected -> s.phone.name + " · " + T.phoneLinked
                is LinkState.Searching -> s.phone.name + " · " + T.unreachable
                is LinkState.Refused -> s.phone.name + " · " + T.refusedShort
                LinkState.Unlinked -> null
            }
            // The signal's dot only for a camera that is on, or a phone that turned this computer away.
            val marked = remember(live is LiveState.On, link is LinkState.Refused) {
                if (live is LiveState.On || link is LinkState.Refused) Marked(icon, VisorColors().signal) else icon
            }
            Tray(marked, state = tray, tooltip = listOfNotNull("Visor", phone).joinToString(" · "), onAction = show, menu = {
                if (phone != null) Item(phone, enabled = false, onClick = {})
                if (link is LinkState.Connected && pair.pair != null) Item(listOfNotNull(pair.name, pair.battery?.let { "$it%" }).joinToString(" · "), enabled = false, onClick = {})
                if (phone != null) Separator()
                Item(T.openVisor, onClick = show)
                if (fresh.isNotEmpty() && !choices.autoImport && link is LinkState.Connected) Item(T.importCount.fill(fresh.size)) { app.importer.add(fresh) }
                if (live is LiveState.On || live is LiveState.Starting) Item(T.stopLive) { app.live.stop() }
                Separator()
                Item(T.quit, onClick = quit)
            })
        }
        if (open) {
            // Closing leaves Visor running when the person keeps it so: it goes on linking, importing and serving.
            // Without a tray, opening Visor again brings the window back.
            val shut = {
                if (choices.stays) {
                    open = false
                    // Said once, the first time ever: a new icon in the tray is easily not seen.
                    if (!choices.told) {
                        app.prefs.change { it.copy(told = true) }
                        if (isTraySupported) tray.sendNotification(Notification("Visor", T.stillRunning)) else Platform.notify(T.stillRunning)
                    }
                } else quit()
            }
            // Work not kept is asked about first.
            val close = { if (app.leave.ask?.invoke(shut) != true) shut() }
            val closing by rememberUpdatedState(close)
            val keys = remember { Keys() }
            // Full screen goes back to how the window was, maximized or not.
            var before by remember { mutableStateOf(WindowPlacement.Floating) }
            val full = state.placement == WindowPlacement.Fullscreen
            // One object for as long as the window is the same way: everything under it is drawn again when it changes.
            val screen = remember(full) {
                Screen(
                    full,
                    toggle = {
                        if (state.placement == WindowPlacement.Fullscreen) {
                            state.placement = before
                        } else {
                            before = state.placement
                            state.placement = WindowPlacement.Fullscreen
                        }
                    },
                    close = { closing() }, quit = quit,
                )
            }
            Window(onCloseRequest = close, state = state, title = "Visor", icon = icon, onPreviewKeyEvent = keys::press) {
                LaunchedEffect(Unit) {
                    window.minimumSize = Dimension(940, 620)
                    Chrome.dress(window, window.windowHandle)
                }
                // A window that comes up looks for the phone at once and says so; coming back to it asks again
                // quietly: nobody waits out a pause while looking at it.
                LaunchedEffect(Unit) { app.link.ask() }
                val focused = LocalWindowInfo.current.isWindowFocused
                LaunchedEffect(focused) { if (focused) app.link.retry() }
                LaunchedEffect(front) {
                    if (front > 0) {
                        state.isMinimized = false
                        window.toFront()
                        window.requestFocus()
                    }
                }
                CompositionLocalProvider(LocalKeys provides keys, LocalScreen provides screen) {
                    VisorTheme(typography = type) { Shell(app) }
                }
            }
        }
    }
}

/** The tray's icon with the signal's dot in its corner. */
private class Marked(private val icon: Painter, private val dot: Color) : Painter() {
    override val intrinsicSize: Size get() = icon.intrinsicSize

    override fun DrawScope.onDraw() {
        with(icon) { draw(size) }
        val r = size.minDimension * 0.22f
        drawCircle(dot, r, Offset(size.width - r, size.height - r))
    }
}
