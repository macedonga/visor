package com.macedonga.visor.desktop.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import com.macedonga.visor.core.design.Visor
import com.macedonga.visor.core.link.LibraryItem
import com.macedonga.visor.core.link.LinkState
import com.macedonga.visor.desktop.App
import com.macedonga.visor.desktop.Full
import com.macedonga.visor.desktop.Os
import com.macedonga.visor.desktop.Platform
import com.macedonga.visor.desktop.Shot
import com.macedonga.visor.desktop.T
import com.macedonga.visor.desktop.Thumbs
import com.macedonga.visor.desktop.WRITTEN
import com.macedonga.visor.desktop.readShot
import io.github.kdroidfilter.composemediaplayer.VideoPlayerState
import io.github.kdroidfilter.composemediaplayer.VideoPlayerSurface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Image
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlin.math.pow
import kotlin.math.roundToInt

/** What the keys do to the item on show: set by whatever shows it, so a photo zooms and a video plays. */
private class Hands {
    var play: () -> Unit = {}
    var seek: (seconds: Double) -> Unit = {}
    var mute: () -> Unit = {}
    var zoom: (factor: Float) -> Unit = {}
    var fit: () -> Unit = {}

    /** A live photo moves while this is held. */
    var held by mutableStateOf(false)

    // A key held down says so again and again; a video is toggled by the first only.
    var spaceDown = false

    fun clear() {
        play = {}
        seek = {}
        mute = {}
        zoom = {}
        fit = {}
        held = false
    }
}

/**
 * One photo or video over the whole window, the file itself and not its preview. The arrows go to the next and the
 * last, Escape goes back; a video plays, a live photo moves while it is held, and the details open at the side.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun Viewer(app: App, items: List<LibraryItem>, key: String, onKey: (String) -> Unit, onClose: () -> Unit) {
    val index = items.indexOfFirst { it.key == key }
    if (index < 0) {
        // Deleted on the phone while it was open.
        LaunchedEffect(Unit) { onClose() }
        return
    }
    val item = items[index]
    val marks by app.ledger.marks.collectAsState()
    val choices by app.prefs.value.collectAsState()
    val state by app.phone.state.collectAsState()
    val now by app.importer.now.collectAsState()
    val screen = LocalScreen.current
    val online = state is LinkState.Connected
    val imported = app.ledger.has(item, marks)
    val hands = remember { Hands() }
    var muted by remember { mutableStateOf(false) }
    var playing by remember { mutableStateOf(false) }
    // The bars leave a playing video alone once the pointer rests.
    var stirred by remember { mutableStateOf(0) }
    var chrome by remember { mutableStateOf(true) }
    LaunchedEffect(stirred, playing) {
        chrome = true
        if (playing) {
            delay(IDLE_MS)
            chrome = false
        }
    }
    // Two presses between two frames are two steps: the place is kept here, not read from the last frame drawn.
    val at = remember { arrayOf(key) }
    at[0] = key
    fun go(by: Int) {
        items.getOrNull(items.indexOfFirst { it.key == at[0] } + by)?.let {
            at[0] = it.key
            onKey(it.key)
        }
    }
    KeyLayer { event -> keys(event, hands, ::go, onClose, screen) { app.prefs.change { it.copy(details = !it.details) } } }

    Row(
        // Nothing under it hears a click.
        Modifier.fillMaxSize().background(ROOM).pointerInput(Unit) { detectTapGestures { } }
            .onPointerEvent(PointerEventType.Move) { stirred++ },
    ) {
        Box(Modifier.weight(1f).fillMaxHeight()) {
            key(item.key) {
                DisposableEffect(Unit) { onDispose { hands.clear() } }
                Stage(app, item, imported, hands, muted, chrome, onMuted = { muted = it }, onPlaying = { playing = it })
            }
            Fade(chrome, Modifier.align(Alignment.TopCenter)) {
                Row(
                    Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.55f), Color.Transparent)))
                        .padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 28.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RoundIcon(Icons.Back, T.close, onClose, fill = GLASS, keys = "Esc")
                    Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                        Text(dateWords(item.time), style = Visor.type.heading, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(timeWords(item.time), style = Visor.type.label, color = Color.White.copy(alpha = 0.7f))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        when {
                            imported -> RoundIcon(Icons.Folder, T.showInFolder, { app.ledger.fileOf(item)?.let(Platform::reveal) }, fill = GLASS)
                            else -> Pill(
                                T.importAll, { app.importer.add(listOf(item)) }, small = true,
                                enabled = online, busy = now?.name == item.name, why = stopWords(app, glasses = false),
                            )
                        }
                        RoundIcon(Icons.Info, T.details, { app.prefs.change { it.copy(details = !it.details) } }, fill = if (choices.details) Color.White.copy(alpha = 0.22f) else GLASS, keys = "I")
                        RoundIcon(
                            if (screen.full) Icons.Shrink else Icons.Expand, if (screen.full) T.exitFullScreen else T.fullScreen,
                            screen.toggle, fill = GLASS, keys = "F",
                        )
                    }
                }
            }
            Fade(chrome && index > 0, Modifier.align(Alignment.CenterStart).padding(start = 14.dp)) {
                RoundIcon(Icons.Back, T.previous, { go(-1) }, size = 42.dp, fill = GLASS, keys = "←")
            }
            Fade(chrome && index < items.lastIndex, Modifier.align(Alignment.CenterEnd).padding(end = 14.dp)) {
                RoundIcon(Icons.Chevron, T.next, { go(1) }, size = 42.dp, fill = GLASS, keys = "→")
            }
        }
        AnimatedVisibility(choices.details, enter = expandHorizontally(tween(220)) + fadeIn(tween(220)), exit = shrinkHorizontally(tween(180)) + fadeOut(tween(120))) {
            key(item.key) { Details(app, item, imported) }
        }
    }
}

@Composable
private fun Fade(shown: Boolean, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    AnimatedVisibility(shown, modifier, enter = fadeIn(tween(140)), exit = fadeOut(tween(260))) { content() }
}

private fun keys(event: KeyEvent, hands: Hands, go: (Int) -> Unit, close: () -> Unit, screen: Screen, details: () -> Unit): Boolean {
    // The window's own keys (close, quit) are for the shell. Every other key stops here: the page under it hears none.
    if (event.isCtrlPressed || event.isMetaPressed || event.isAltPressed || event.key == Key.F11) return false
    if (event.type == KeyEventType.KeyUp) {
        if (event.key == Key.Spacebar || event.key == Key.K) {
            hands.held = false
            hands.spaceDown = false
        }
        return true
    }
    if (event.type != KeyEventType.KeyDown) return true
    when (event.key) {
        Key.Escape -> if (screen.full) screen.toggle() else close()
        Key.DirectionLeft -> if (event.isShiftPressed) hands.seek(-SKIP_S) else go(-1)
        Key.DirectionRight -> if (event.isShiftPressed) hands.seek(SKIP_S) else go(1)
        Key.PageUp -> go(-1)
        Key.PageDown -> go(1)
        Key.Spacebar, Key.K -> {
            if (!hands.spaceDown) hands.play()
            hands.spaceDown = true
            hands.held = true
        }
        Key.J -> hands.seek(-SKIP_S)
        Key.L -> hands.seek(SKIP_S)
        Key.M -> hands.mute()
        Key.I -> details()
        Key.F -> screen.toggle()
        Key.Equals, Key.Plus, Key.NumPadAdd -> hands.zoom(ZOOM_STEP)
        Key.Minus, Key.NumPadSubtract -> hands.zoom(1f / ZOOM_STEP)
        Key.Zero, Key.NumPad0 -> hands.fit()
        else -> Unit
    }
    return true
}

/** The item itself: its preview at once, then the whole file as it comes. */
@Composable
private fun BoxScope.Stage(
    app: App, item: LibraryItem, imported: Boolean, hands: Hands, muted: Boolean, chrome: Boolean,
    onMuted: (Boolean) -> Unit, onPlaying: (Boolean) -> Unit,
) {
    var poster by remember { mutableStateOf(app.thumbs.held(item)) }
    LaunchedEffect(Unit) {
        if (poster == null) poster = app.thumbs.get(item)
        app.thumbs.get(item, Thumbs.LARGE)?.let { poster = it }
    }
    // A key held down runs through the pictures: only the one it stops on is fetched and opened.
    var settled by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(SETTLE_MS)
        settled = true
    }
    var full by remember { mutableStateOf<Full>(app.views.here(item)?.let { Full.Ready(it) } ?: Full.Loading()) }
    LaunchedEffect(settled, item.onPhone, imported) { if (settled) app.views.open(item).collect { full = it } }
    val file = (full as? Full.Ready)?.file?.takeIf { settled }
    val video = item.type == LibraryItem.VIDEO
    DisposableEffect(Unit) { onDispose { onPlaying(false) } }

    when {
        video && file != null -> Film(app, file, poster, hands, muted, chrome, onMuted, onPlaying)
        video -> Still(poster, null, hands, dim = true)
        else -> {
            val picture by produceState<ImageBitmap?>(null, file) {
                value = file?.let { withContext(Dispatchers.Default) { runCatching { Image.makeFromEncoded(it.readBytes()).use { image -> image.toComposeImageBitmap() } }.getOrNull() } }
            }
            // The decoded photo is tens of megabytes outside the heap: given back as soon as it leaves. The one
            // this effect was made for, not whichever is current when it goes.
            val decoded = picture
            DisposableEffect(decoded) { onDispose { decoded?.let { runCatching { it.asSkiaBitmap().close() } } } }
            Still(poster, decoded, hands, dim = false)
            if (item.type == LibraryItem.LIVE && file != null) Moving(app, item, file, hands, muted, chrome)
        }
    }

    // What stands between the preview and the file, said under it.
    val note: (@Composable () -> Unit)? = when (val f = full) {
        is Full.Loading -> if (!settled || f.size <= 0 || (!video && f.size < QUIET_BYTES)) null else ({ Bar(f.received.toFloat() / f.size, Modifier.width(180.dp)) })
        Full.Waiting -> ({ Note(T.waitingForPhone, spin = true) })
        Full.OnGlasses -> ({
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Note(T.onGlasses)
                Pill(T.importAll, { app.importer.add(listOf(item)) }, small = true)
            }
        })
        Full.Gone -> ({ Note(T.whyGone) })
        is Full.Ready -> null
    }
    if (note != null) Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 34.dp)) { note() }
}

@Composable
private fun Note(text: String, spin: Boolean = false) {
    Row(
        Modifier.clip(RoundedCornerShape(50)).background(Color.Black.copy(alpha = 0.6f)).padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (spin) {
            Spinner(13.dp, Color.White)
            Spacer(Modifier.width(9.dp))
        }
        Text(text, style = Visor.type.label, color = Color.White)
    }
}

/**
 * A photo, or a video's first picture while the video comes: [picture] over [poster] once it is decoded. The wheel
 * zooms on the pointer, a drag moves a zoomed photo, a double click goes in and back out.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun Still(poster: ImageBitmap?, picture: ImageBitmap?, hands: Hands, dim: Boolean) {
    // The scale glides to where it was asked; the picture moves with it, so the point under the pointer stays put.
    val scale = remember { Animatable(1f) }
    var goal by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    var box by remember { mutableStateOf(IntSize.Zero) }
    val scope = rememberCoroutineScope()
    val shown = picture ?: poster
    // The picture's own size in the window before any zoom: what is left of the window is not the picture's to move in.
    val fit = if (shown == null || box == IntSize.Zero) Size.Zero else minOf(box.width.toFloat() / shown.width, box.height.toFloat() / shown.height).let { Size(shown.width * it, shown.height * it) }
    fun held(next: Offset, at: Float): Offset {
        val x = ((fit.width * at - box.width) / 2f).coerceAtLeast(0f)
        val y = ((fit.height * at - box.height) / 2f).coerceAtLeast(0f)
        return Offset(next.x.coerceIn(-x, x), next.y.coerceIn(-y, y))
    }
    fun zoom(to: Float, pointer: Offset) {
        goal = to.coerceIn(1f, MAX_ZOOM)
        val from = scale.value
        val before = pan
        // A pointer beside the picture zooms on the edge nearest to it.
        val around = Offset(
            pointer.x.coerceIn(before.x - fit.width * from / 2f, before.x + fit.width * from / 2f),
            pointer.y.coerceIn(before.y - fit.height * from / 2f, before.y + fit.height * from / 2f),
        )
        scope.launch {
            scale.animateTo(goal, ZOOM_SPRING) { pan = held(around - (around - before) * (value / from), value) }
        }
    }
    DisposableEffect(picture != null) {
        if (picture != null) {
            hands.zoom = { zoom(goal * it, Offset.Zero) }
            hands.fit = { zoom(1f, Offset.Zero) }
        }
        onDispose { }
    }
    Box(
        Modifier.fillMaxSize().onSizeChanged { box = it }
            .onPointerEvent(PointerEventType.Scroll) { event ->
                if (picture == null) return@onPointerEvent
                val change = event.changes.firstOrNull() ?: return@onPointerEvent
                // A notch of a wheel is one step; a trackpad sends many small ones, each its share of a step.
                val dy = change.scrollDelta.y.coerceIn(-WHEEL_MOST, WHEEL_MOST)
                if (dy != 0f) zoom(goal * WHEEL_STEP.pow(-dy), change.position - Offset(box.width / 2f, box.height / 2f))
            }
            .pointerInput(picture != null) {
                if (picture == null) return@pointerInput
                detectTapGestures(
                    onDoubleTap = { at -> zoom(if (goal > 1f) 1f else DOUBLE_ZOOM, at - Offset(box.width / 2f, box.height / 2f)) },
                    onPress = {
                        val hold = scope.launch {
                            delay(HOLD_MS)
                            hands.held = true
                        }
                        tryAwaitRelease()
                        hold.cancel()
                        hands.held = false
                    },
                )
            }
            .pointerInput(Unit) {
                detectDragGestures { change, drag ->
                    if (scale.value > 1f) {
                        change.consume()
                        pan = held(pan + drag, scale.value)
                    }
                }
            }
            .pointerHoverIcon(if (goal > 1f) PointerIcon.Hand else PointerIcon.Default),
        contentAlignment = Alignment.Center,
    ) {
        if (shown != null) {
            // Below its own size a picture wants its smaller copies, above it the smooth curve.
            val fitted = minOf(box.width.toFloat() / shown.width, box.height.toFloat() / shown.height) * goal
            Image(
                shown, null,
                Modifier.fillMaxSize().graphicsLayer {
                    scaleX = scale.value
                    scaleY = scale.value
                    translationX = pan.x
                    translationY = pan.y
                    alpha = if (dim) 0.55f else 1f
                },
                contentScale = ContentScale.Fit, filterQuality = if (fitted < 1f) FilterQuality.Medium else FilterQuality.High,
            )
        } else {
            Spinner()
        }
    }
}

/** A live photo's clip, over its still while it is held and gone again when let go, as on the phone. */
@Composable
private fun BoxScope.Moving(app: App, item: LibraryItem, photo: File, hands: Hands, muted: Boolean, chrome: Boolean) {
    val clip by produceState<File?>(null, photo) { value = app.views.clip(item, photo) }
    val file = clip ?: return
    // Opened as soon as the photo is, held at its start: a hold then moves at once.
    DisposableEffect(file) {
        app.player.show(file, play = false, loop = true)
        onDispose { app.player.leave(file) }
    }
    val player = app.player.state
    val mine = app.player.open == file.absolutePath
    val touch = remember { MutableInteractionSource() }
    val hovered by touch.collectIsHoveredAsState()
    val wanted = hands.held || hovered
    LaunchedEffect(muted, mine) { if (mine) player.volume = if (muted) 0f else 1f }
    LaunchedEffect(wanted, mine) {
        if (!mine) return@LaunchedEffect
        if (wanted) {
            player.play()
        } else {
            player.pause()
            player.seekTo(0f)
        }
    }
    val shown by animateFloatAsState(if (wanted && mine && player.isPlaying && player.currentTime > 0.03) 1f else 0f, tween(180))
    if (mine) VideoPlayerSurface(player, Modifier.fillMaxSize().graphicsLayer { alpha = shown }, ContentScale.Fit)
    Fade(chrome, Modifier.align(Alignment.BottomCenter).padding(bottom = 26.dp)) {
        Hint(T.livePhoto) {
            Row(
                Modifier.clip(RoundedCornerShape(50)).background(if (wanted) Color.White.copy(alpha = 0.92f) else Color.Black.copy(alpha = 0.55f))
                    .hoverable(touch).padding(horizontal = 12.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val ink = if (wanted) Color.Black else Color.White
                Icon(Icons.Live, null, Modifier.size(15.dp), tint = ink)
                Text("LIVE", style = Visor.type.label, color = ink, modifier = Modifier.padding(start = 6.dp))
            }
        }
    }
}

/** A video: it plays as it opens, with its picture, its time and its sound at the foot. */
@Composable
private fun BoxScope.Film(
    app: App, file: File, poster: ImageBitmap?, hands: Hands, muted: Boolean, chrome: Boolean,
    onMuted: (Boolean) -> Unit, onPlaying: (Boolean) -> Unit,
) {
    DisposableEffect(file) {
        app.player.show(file, play = true)
        onDispose { app.player.leave(file) }
    }
    val player = app.player.state
    // The player is everyone's: what it says counts only while this file is the one open in it.
    val mine = app.player.open == file.absolutePath
    val playing = mine && player.isPlaying
    val scope = rememberCoroutineScope()
    // Where a drag on the bar holds the time, until the player has gone there.
    var dragged by remember { mutableStateOf<Float?>(null) }
    LaunchedEffect(muted, mine) { if (mine) player.volume = if (muted) 0f else 1f }
    val length = if (mine) player.duration else 0.0
    // Reads the player when it is called, so a handler kept from an earlier frame still does the right thing.
    fun toggle() {
        if (app.player.open != file.absolutePath) return
        val whole = player.duration
        when {
            player.isPlaying -> player.pause()
            whole > 0 && player.currentTime >= whole - 0.08 -> {
                player.seekTo(0f)
                player.play()
            }
            else -> player.play()
        }
    }
    fun seek(fraction: Float) {
        if (app.player.open == file.absolutePath) player.seekTo(fraction.coerceIn(0f, 1f) * 1000f)
    }
    SideEffect {
        hands.play = ::toggle
        hands.mute = { onMuted(!muted) }
        hands.seek = { seconds -> if (app.player.open == file.absolutePath && player.duration > 0) seek(((player.currentTime + seconds) / player.duration).toFloat()) }
    }
    LaunchedEffect(playing) { onPlaying(playing) }

    val failed = app.player.failed == file.absolutePath
    val still by animateFloatAsState(if (mine && (player.currentTime > 0.03 || playing)) 0f else 1f, tween(160))
    if (mine) VideoPlayerSurface(player, Modifier.fillMaxSize(), ContentScale.Fit)
    if (poster != null && still > 0f) {
        Image(poster, null, Modifier.fillMaxSize().graphicsLayer { alpha = still }.background(ROOM), contentScale = ContentScale.Fit, filterQuality = FilterQuality.High)
    }
    // A click on the picture plays and pauses, as every player does.
    Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures(onTap = { toggle() }) })
    if (failed) {
        Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(T.cantPlay, style = Visor.type.body, color = Color.White)
            Pill(T.openWith, { Platform.open(file) }, Modifier.padding(top = 14.dp), quiet = true)
        }
        return
    }
    Fade(chrome || !playing, Modifier.align(Alignment.BottomCenter)) {
        Row(
            Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.7f))))
                .padding(start = 16.dp, end = 16.dp, top = 34.dp, bottom = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RoundIcon(if (playing) Icons.Pause else Icons.Play, if (playing) T.pause else T.play, ::toggle, fill = GLASS, keys = "Space")
            val at = dragged ?: if (length > 0) (player.currentTime / length).toFloat().coerceIn(0f, 1f) else 0f
            Text(clock((at * length * 1000).toLong()), style = Visor.type.label, color = Color.White, modifier = Modifier.padding(start = 14.dp).widthIn(min = 38.dp))
            Scrubber(
                at, Modifier.weight(1f).padding(horizontal = 12.dp),
                onDrag = { dragged = it },
                onDone = {
                    seek(it)
                    // The player takes a moment to land; the bar stays where the hand left it meanwhile.
                    scope.launch {
                        delay(450)
                        dragged = null
                    }
                },
            )
            Text(clock((length * 1000).toLong()), style = Visor.type.label, color = Color.White.copy(alpha = 0.7f), modifier = Modifier.widthIn(min = 38.dp))
            RoundIcon(if (muted) Icons.Muted else Icons.Sound, if (muted) T.unmute else T.mute, { onMuted(!muted) }, Modifier.padding(start = 6.dp), fill = GLASS, keys = "M")
        }
    }
}

/** A video's time as a line to pull: thin at rest, thicker under the pointer. */
@Composable
private fun Scrubber(fraction: Float, modifier: Modifier, onDrag: (Float) -> Unit, onDone: (Float) -> Unit) {
    val touch = remember { MutableInteractionSource() }
    val hovered by touch.collectIsHoveredAsState()
    var pulling by remember { mutableStateOf(false) }
    var width by remember { mutableStateOf(1) }
    var last by remember { mutableFloatStateOf(0f) }
    val thick by animateFloatAsState(if (hovered || pulling) 6f else 3f, tween(120))
    Canvas(
        modifier.height(22.dp).hoverable(touch).pointerHoverIcon(PointerIcon.Hand).onSizeChanged { width = it.width.coerceAtLeast(1) }
            .pointerInput(Unit) {
                detectTapGestures(onPress = { at ->
                    // A press goes there at once; a drag that follows carries on from it.
                    last = (at.x / width).coerceIn(0f, 1f)
                    onDrag(last)
                    if (tryAwaitRelease() && !pulling) onDone(last)
                })
            }
            .pointerInput(Unit) {
                detectDragGestures(
                    onDragStart = { pulling = true },
                    onDragEnd = {
                        pulling = false
                        onDone(last)
                    },
                    onDragCancel = {
                        pulling = false
                        onDone(last)
                    },
                ) { change, _ ->
                    last = (change.position.x / width).coerceIn(0f, 1f)
                    onDrag(last)
                }
            },
    ) {
        val h = thick.dp.toPx()
        val y = (size.height - h) / 2f
        val round = CornerRadius(h / 2f)
        drawRoundRect(Color.White.copy(alpha = 0.28f), Offset(0f, y), Size(size.width, h), round)
        drawRoundRect(Color.White, Offset(0f, y), Size(size.width * fraction, h), round)
        if (hovered || pulling) drawCircle(Color.White, 6.dp.toPx(), Offset(size.width * fraction, size.height / 2f))
    }
}

/** What there is to know of the item: the file, where it is, and how the photo was taken. */
@Composable
private fun Details(app: App, item: LibraryItem, imported: Boolean) {
    val local = remember(item.key, imported) { app.views.here(item) }
    val shot by produceState<Shot?>(null, local) {
        value = local?.takeIf { item.type != LibraryItem.VIDEO }?.let { withContext(Dispatchers.IO) { readShot(it) } }
    }
    Row(Modifier.width(PANEL).fillMaxHeight().background(Visor.colors.canvas)) {
        Box(Modifier.fillMaxHeight().width(1.dp).background(Visor.colors.hairline))
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 22.dp)) {
            Text(
                when (item.type) {
                    LibraryItem.VIDEO -> T.video
                    LibraryItem.LIVE -> T.livePhoto
                    else -> T.photo
                },
                style = Visor.type.label, color = Visor.colors.textSecondary,
            )
            // Some languages write the day of the week small: a heading starts with a capital.
            Text(dateWords(item.time, FormatStyle.FULL).replaceFirstChar { it.titlecase(WRITTEN) }, style = Visor.type.heading, color = Visor.colors.textPrimary, modifier = Modifier.padding(top = 4.dp))
            Text(timeWords(item.time), style = Visor.type.body, color = Visor.colors.textSecondary, modifier = Modifier.padding(top = 2.dp))

            SectionLabel(T.file, top = 26.dp)
            Card {
                val facts = buildList {
                    if (item.width > 0 && item.height > 0) {
                        val megapixels = item.width.toLong() * item.height / 1e6
                        add(T.resolution to "${item.width} × ${item.height}" + if (item.type == LibraryItem.VIDEO) "" else " · %.1f %s".format(WRITTEN, megapixels, T.megapixels))
                    }
                    if (item.durationMs > 0) add(T.length to clock(item.durationMs))
                    if (item.size > 0) add(T.size to sizeWords(item.size))
                    add(T.where to listOfNotNull(if (item.onPhone) T.onPhoneWhere else T.onGlasses, T.onComputer.takeIf { imported }).joinToString("\n"))
                }
                // A file's name has no place to break: whole on one line, its middle giving way.
                SelectionContainer {
                    Text(
                        item.name, style = Visor.type.body, color = Visor.colors.textPrimary, maxLines = 1, overflow = TextOverflow.MiddleEllipsis,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 11.dp),
                    )
                }
                Hairline(Modifier.padding(start = 14.dp))
                Facts(facts)
            }
            if (imported) app.ledger.fileOf(item)?.let { file ->
                Pill(T.showInFolder, { Platform.reveal(file) }, Modifier.padding(top = 10.dp), quiet = true, small = true)
            }

            val camera = shot
            if (camera != null) {
                SectionLabel(T.camera, top = 26.dp)
                Card {
                    val exposure = listOfNotNull(camera.exposureSeconds?.let(::exposureWords), camera.iso?.let { "ISO $it" })
                    val optics = listOfNotNull(camera.aperture?.let { "ƒ/%.1f".format(WRITTEN, it) }, camera.focalMm?.let { "%.1f %s".format(WRITTEN, it, T.millimetres) })
                    Facts(
                        listOfNotNull(
                            camera.model?.let { T.model to it },
                            exposure.takeIf { it.isNotEmpty() }?.let { T.exposure to it.joinToString(" · ") },
                            optics.takeIf { it.isNotEmpty() }?.let { T.optics to it.joinToString(" · ") },
                        ),
                    )
                }
            }
        }
    }
}

@Composable
private fun Facts(facts: List<Pair<String, String>>) {
    facts.forEachIndexed { n, (label, value) ->
        if (n > 0) Hairline(Modifier.padding(start = 14.dp))
        Fact(label, value)
    }
}

@Composable
private fun Fact(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 11.dp), verticalAlignment = Alignment.Top) {
        Text(label, style = Visor.type.body, color = Visor.colors.textSecondary, modifier = Modifier.width(96.dp))
        // A name or a size is something to copy.
        SelectionContainer(Modifier.weight(1f)) { Text(value, style = Visor.type.body, color = Visor.colors.textPrimary) }
    }
}

private fun exposureWords(seconds: Double): String =
    if (seconds >= 0.3) "%.1f %s".format(WRITTEN, seconds, T.seconds) else "1/%d %s".format((1 / seconds).roundToInt().coerceAtLeast(1), T.seconds)

fun sizeWords(bytes: Long): String = when {
    bytes >= 1L shl 30 -> "%.2f GB".format(WRITTEN, bytes / 1073741824.0)
    bytes >= 1L shl 20 -> "%.1f MB".format(WRITTEN, bytes / 1048576.0)
    else -> "%d KB".format((bytes / 1024).coerceAtLeast(1))
}

fun clock(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}

private fun dateWords(time: Long, style: FormatStyle = FormatStyle.LONG): String =
    Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofLocalizedDate(style).withLocale(WRITTEN))

private fun timeWords(time: Long): String =
    Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(WRITTEN))

/** The key that goes with a letter for the window's own commands. */
val MOD: String = if (Platform.os == Os.MAC) "⌘" else "Ctrl"

/** A shortcut as the system writes it: ⌘1 on a Mac, Ctrl+1 elsewhere. */
fun chord(key: String): String = if (Platform.os == Os.MAC) "⌘$key" else "Ctrl+$key"

private val ROOM = Color(0xFF050505)
private val GLASS = Color.Black.copy(alpha = 0.38f)
private val PANEL = 320.dp
private const val IDLE_MS = 2_600L
private const val SETTLE_MS = 90L
private const val HOLD_MS = 160L
private const val SKIP_S = 5.0
private const val MAX_ZOOM = 8f
private const val ZOOM_STEP = 1.5f
private const val WHEEL_STEP = 1.25f
private const val WHEEL_MOST = 4f
private val ZOOM_SPRING = spring<Float>(dampingRatio = 1f, stiffness = 520f)
private const val DOUBLE_ZOOM = 2.5f

// A photo below this comes faster than a bar would be read.
private const val QUIET_BYTES = 12L * 1024 * 1024
