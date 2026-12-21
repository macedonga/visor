package com.macedonga.visor.desktop.ui

import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.Key
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.animation.fadeOut
import androidx.compose.animation.fadeIn
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.TooltipArea
import androidx.compose.foundation.TooltipPlacement
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.sp
import com.macedonga.visor.core.design.Visor
import com.macedonga.visor.desktop.T
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The air beside a page, and where every page's title, search and rows start. Less in a narrow window. */
val LocalGutter = compositionLocalOf { 56.dp }

/** The bare ground left of a page's column, for the one page that hangs something there. */
val LocalMargin = compositionLocalOf { 0.dp }

/** How much of a page's foot the corner's cards stand over. */
val LocalCorner = compositionLocalOf { 0.dp }

/** The room under a page's last row: more while the corner holds a card, so the row scrolls clear of it. */
val FOOT: Dp
    @Composable @ReadOnlyComposable get() = LocalCorner.current.let { if (it > 0.dp) maxOf(Frame.BOTTOM, it + 44.dp) else Frame.BOTTOM }
val SIDE: Dp
    @Composable @ReadOnlyComposable get() = LocalGutter.current

/** What a control that cannot answer says when it is pressed: a few words at the foot of the page, gone by themselves. */
class PageNotice {
    var words by mutableStateOf("")
        private set
    var shown by mutableStateOf(false)
        private set

    // Each saying: one said again stays its whole time.
    var at by mutableStateOf(0L)
        private set

    // Each time they come up from nothing.
    var came by mutableStateOf(0)
        private set

    fun say(words: String) {
        if (!shown) came++
        this.words = words
        shown = true
        at = System.nanoTime()
    }

    fun clear() {
        shown = false
    }
}

val LocalNotice = compositionLocalOf<PageNotice?> { null }

/** A press says [why]. Nothing answers the pointer: it is not a thing to press. */
@Composable
fun Modifier.says(why: String?): Modifier {
    val notice = LocalNotice.current
    if (why == null || notice == null) return this
    return semantics { disabled() }.clickable(remember { MutableInteractionSource() }, indication = null) { notice.say(why) }
}
val CARD_RADIUS = 12.dp

/**
 * The one frame every page stands in, but the gallery, which fills the window. A page gives no width and no gap of
 * its own: these are all there are.
 */
object Frame {
    val COLUMN = 720.dp

    // To the title's line, and from it to whatever comes first.
    val TOP = 44.dp
    val TITLE_GAP = 24.dp

    // Between two blocks; above a section's label, which belongs to the card under it; from the label to that card.
    val BLOCK = 24.dp
    val SECTION = 32.dp
    val LABEL_GAP = 8.dp

    // Between the things of one group: tiles, buttons side by side.
    val GROUP = 12.dp
    val BOTTOM = 96.dp

    // Where the way back hangs, left of the title, so the title stays where every title is.
    val HANG = 40.dp
}

/**
 * A page's title. Its line is as tall as the type asks, whatever the row gives it: held to the row's height, the
 * tails of g and y were cut.
 */
@Composable
fun TitleText(text: String, modifier: Modifier = Modifier) {
    Text(
        text, style = Visor.type.display, color = Visor.colors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis,
        modifier = modifier.wrapContentHeight(Alignment.CenterVertically, unbounded = true),
    )
}

/** A page's title where it is written: the same type on the same line, with [hint] grey while it is empty. */
@Composable
fun TitleField(text: String, onText: (String) -> Unit, hint: String, modifier: Modifier = Modifier) {
    Box(modifier.wrapContentHeight(Alignment.CenterVertically, unbounded = true)) {
        if (text.isEmpty()) Text(hint, style = Visor.type.display, color = Visor.colors.textTertiary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        BasicTextField(
            text, onText, Modifier.fillMaxWidth(), singleLine = true,
            textStyle = Visor.type.display.copy(color = Visor.colors.textPrimary), cursorBrush = SolidColor(Visor.colors.textPrimary),
        )
    }
}

/**
 * Something that comes and goes with a fade and nothing else. It is simply there when a page opens with it: only a
 * change while the page is on show is drawn as one.
 */
@Composable
fun Fades(visible: Boolean, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val state = remember { MutableTransitionState(visible) }
    state.targetState = visible
    AnimatedVisibility(state, modifier, enter = fadeIn(tween(160)), exit = fadeOut(tween(120))) { content() }
}

/** How long a wait goes unshown, and the least a wait that shows is on show: one number, so nothing flashes. */
const val PENDING_MS = 500L
// Under the pointer, and chosen: two steps, so one is never taken for the other.
val HOVER = Color.White.copy(alpha = 0.04f)
val CHOSEN = Color.White.copy(alpha = 0.09f)

/**
 * The main answer on a screen: white, or grey when [quiet]. [busy] it keeps its width and its colour and shows the
 * wait where its word was. [other] is a word it may say later: it is as wide as the longer one, so it never moves.
 * [why] is what keeps it from being pressed. Pressed all the same, it says so: a faint button alone does not.
 */
@Composable
fun Pill(
    text: String, onClick: () -> Unit, modifier: Modifier = Modifier, quiet: Boolean = false, enabled: Boolean = true, busy: Boolean = false,
    small: Boolean = false, other: String? = null, why: String? = null,
) {
    val touch = remember { MutableInteractionSource() }
    val pressed by touch.collectIsPressedAsState()
    val hovered by touch.collectIsHoveredAsState()
    val give by animateFloatAsState(if (pressed) 0.97f else 1f, spring(dampingRatio = 0.6f, stiffness = 700f))
    // The main answer that cannot be given stays white, faint: grey is the quiet one's colour.
    val shown by animateFloatAsState(if (enabled || busy) 1f else if (quiet) 0.4f else 0.3f, tween(200))
    val ink = if (quiet) Visor.colors.textPrimary else Visor.colors.canvas
    val fill = when {
        quiet -> if (hovered && enabled) Color(0xFF3D3D41) else Visor.colors.control
        else -> if (hovered && enabled) Color(0xFFE6E6E8) else Visor.colors.textPrimary
    }
    Box(
        modifier
            .heightIn(min = if (small) 30.dp else 38.dp)
            .graphicsLayer {
                scaleX = give
                scaleY = give
                alpha = shown
            }
            .clip(RoundedCornerShape(50))
            .background(fill)
            .hoverable(touch)
            .pointerHoverIcon(if (enabled && !busy) PointerIcon.Hand else PointerIcon.Default)
            .then(
                if (why != null && !enabled && !busy) Modifier.says(why)
                else Modifier.clickable(interactionSource = touch, indication = null, enabled = enabled && !busy, role = Role.Button, onClick = onClick),
            )
            .padding(horizontal = if (small) 14.dp else 18.dp),
        contentAlignment = Alignment.Center,
    ) {
        val style = if (small) Visor.type.label else Visor.type.body
        if (other != null) Text(other, style = style, maxLines = 1, modifier = Modifier.alpha(0f))
        Text(text, style = style, color = ink, maxLines = 1, modifier = Modifier.alpha(if (busy) 0f else 1f))
        if (busy) Spinner(if (small) 14.dp else 16.dp, ink)
    }
}

/** The one wait of the app, the phone app's ring: a faint track and an arc going round it. */
@Composable
fun Spinner(size: Dp = 16.dp, color: Color = Visor.colors.textPrimary) {
    val turn by rememberInfiniteTransition().animateFloat(0f, 360f, infiniteRepeatable(tween(1100, easing = LinearEasing)))
    Canvas(Modifier.size(size)) {
        val stroke = 2.dp.toPx()
        val at = Offset(stroke / 2, stroke / 2)
        val ring = Size(this.size.width - stroke, this.size.height - stroke)
        drawArc(color.copy(alpha = color.alpha * 0.25f), 0f, 360f, false, at, ring, style = Stroke(stroke))
        drawArc(color, turn - 90f, 80f, false, at, ring, style = Stroke(stroke, cap = StrokeCap.Round))
    }
}

/**
 * Work a button started. It is busy at once and for no less than [PENDING_MS], so an answer that comes quickly is
 * still seen, and it is busy until the work has really ended.
 */
class Pending(private val scope: CoroutineScope) {
    var busy by mutableStateOf(false)
        private set

    fun run(work: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            val began = System.nanoTime()
            try {
                work()
            } finally {
                withContext(NonCancellable) { delay((PENDING_MS - (System.nanoTime() - began) / 1_000_000).coerceAtLeast(0)) }
                busy = false
            }
        }
    }
}

@Composable
fun rememberPending(): Pending {
    val scope = rememberCoroutineScope()
    return remember { Pending(scope) }
}

/** [busy] as a button shows it: at once, and for no less than [PENDING_MS]. */
@Composable
fun held(busy: Boolean): Boolean {
    var shown by remember { mutableStateOf(busy) }
    var since by remember { mutableLongStateOf(System.nanoTime()) }
    LaunchedEffect(busy) {
        if (busy) {
            since = System.nanoTime()
            shown = true
        } else if (shown) {
            delay((PENDING_MS - (System.nanoTime() - since) / 1_000_000).coerceAtLeast(0))
            shown = false
        }
    }
    return shown || busy
}

/** [busy] as a row shows it, whose control already moved: only a wait longer than [PENDING_MS], and then for no less. */
@Composable
fun late(busy: Boolean): Boolean {
    var shown by remember { mutableStateOf(false) }
    var since by remember { mutableLongStateOf(0L) }
    LaunchedEffect(busy) {
        if (busy) {
            delay(PENDING_MS)
            since = System.nanoTime()
            shown = true
        } else if (shown) {
            delay((PENDING_MS - (System.nanoTime() - since) / 1_000_000).coerceAtLeast(0))
            shown = false
        }
    }
    return shown
}

/** Takes [text] to the clipboard, and says it did where it was pressed. */
@Composable
fun CopyPill(text: () -> String, modifier: Modifier = Modifier) {
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(0) }
    LaunchedEffect(copied) {
        if (copied > 0) {
            delay(COPIED_MS)
            copied = 0
        }
    }
    Pill(if (copied > 0) T.copied else T.copy, {
        clipboard.setText(AnnotatedString(text()))
        copied++
    }, modifier, quiet = true, small = true, other = T.copied)
}

private const val COPIED_MS = 1_500L

/** A round button holding one icon. Resting on it says what it does, and the [keys] that do the same. */
@Composable
fun RoundIcon(
    icon: ImageVector, description: String, onClick: () -> Unit, modifier: Modifier = Modifier, size: Dp = 34.dp,
    tint: Color = Visor.colors.textPrimary, fill: Color = Color.Transparent, keys: String? = null,
) {
    val touch = remember { MutableInteractionSource() }
    val hovered by touch.collectIsHoveredAsState()
    Hint(description, keys, modifier) {
        Box(
            Modifier.size(size).clip(CircleShape).background(if (hovered) HOVER.compositeOver(fill) else fill)
                .hoverable(touch).pointerHoverIcon(PointerIcon.Hand)
                .clickable(interactionSource = touch, indication = null, role = Role.Button, onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, description, Modifier.size(size * 0.56f), tint = tint)
        }
    }
}

/**
 * What the thing under the pointer does, once the pointer has rested on it, and the [keys] that do the same. A thing
 * that already says its name gets [text] null and only the keys, [beside] it and off what is under it.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Hint(text: String?, keys: String? = null, modifier: Modifier = Modifier, beside: Boolean = false, content: @Composable () -> Unit) {
    if (text == null && keys == null) return Box(modifier) { content() }
    TooltipArea(
        tooltip = {
            Row(
                Modifier.heightIn(min = 24.dp).clip(RoundedCornerShape(7.dp)).background(Visor.colors.raised)
                    .border(1.dp, Visor.colors.hairline, RoundedCornerShape(7.dp)).padding(horizontal = 9.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (text != null) Text(text, style = Visor.type.label, color = Visor.colors.textPrimary)
                if (keys != null) Text(keys, style = Visor.type.label, color = Visor.colors.textSecondary, modifier = Modifier.padding(start = if (text != null) 10.dp else 0.dp))
            }
        },
        modifier = modifier, delayMillis = 600,
        tooltipPlacement = if (beside) TooltipPlacement.ComponentRect(Alignment.CenterEnd, Alignment.CenterEnd, DpOffset(20.dp, 0.dp))
        else TooltipPlacement.CursorPoint(offset = DpOffset(0.dp, 18.dp)),
        content = content,
    )
}

private fun Color.compositeOver(under: Color): Color {
    val a = alpha + under.alpha * (1f - alpha)
    if (a == 0f) return Color.Transparent
    fun mix(over: Float, below: Float) = (over * alpha + below * under.alpha * (1f - alpha)) / a
    return Color(mix(red, under.red), mix(green, under.green), mix(blue, under.blue), a)
}

@Composable
fun Card(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth().clip(RoundedCornerShape(CARD_RADIUS)).background(Visor.colors.raised), content = content)
}

@Composable
fun Hairline(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height(1.dp).background(Visor.colors.hairline))
}

/** Rows on one card, hairlines between them. */
@Composable
fun Rows(vararg rows: (@Composable () -> Unit)?) {
    val shown = rows.filterNotNull()
    if (shown.isEmpty()) return
    Card {
        shown.forEachIndexed { i, row ->
            if (i > 0) Hairline()
            row()
        }
    }
}

/** A small grey heading over a card. */
@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier, top: Dp = Frame.SECTION) {
    Text(text, style = Visor.type.label, color = Visor.colors.textTertiary, modifier = modifier.padding(start = 16.dp, top = top, bottom = Frame.LABEL_GAP))
}

/**
 * A row: its title on the left, what it holds on the right. There is no second line to explain it: only [problem],
 * a few words for something that just failed. A locked row is dim and does nothing; pressed, it says [why].
 */
@Composable
fun RowFrame(
    title: String,
    modifier: Modifier = Modifier,
    problem: String? = null,
    locked: Boolean = false,
    why: String? = null,
    onClick: (() -> Unit)? = null,
    // What the row holds, when that is words: they end the row, grey.
    value: String? = null,
    ink: Color = Visor.colors.textPrimary,
    trailing: @Composable RowScope.() -> Unit = {},
) {
    val touch = remember { MutableInteractionSource() }
    val hovered by touch.collectIsHoveredAsState()
    val active = onClick != null && !locked
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .background(if (hovered && active) HOVER else Color.Transparent)
            .then(
                when {
                    active -> Modifier.hoverable(touch).pointerHoverIcon(PointerIcon.Hand).clickable(touch, null, onClick = onClick)
                    locked -> Modifier.says(why)
                    else -> Modifier
                },
            )
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).graphicsLayer { alpha = if (locked) 0.45f else 1f }) {
            Text(title, style = Visor.type.body, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (problem != null) Text(problem, style = Visor.type.label, color = Visor.colors.signal, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
        }
        Row(Modifier.padding(start = 16.dp).graphicsLayer { alpha = if (locked) 0.45f else 1f }, verticalAlignment = Alignment.CenterVertically) {
            if (value != null) Text(value, style = Visor.type.body, color = Visor.colors.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            trailing()
        }
    }
}

/** The phone app's switch. */
@Composable
fun Toggle(on: Boolean, onChange: ((Boolean) -> Unit)?, modifier: Modifier = Modifier, locked: Boolean = false) {
    val at by animateDpAsState(if (on) 18.dp else 2.dp, spring(dampingRatio = 0.75f, stiffness = 600f))
    val track by animateFloatAsState(if (on) 1f else 0f, tween(160))
    Box(
        modifier.size(width = 40.dp, height = 24.dp).clip(RoundedCornerShape(50))
            // Locked, it still says which way it stands, in grey: white is for a switch that answers.
            .background(lerpColor(Visor.colors.control, if (locked) Visor.colors.textTertiary else Visor.colors.textPrimary, track))
            .then(if (onChange != null) Modifier.pointerHoverIcon(PointerIcon.Hand).clickable(remember { MutableInteractionSource() }, null, role = Role.Switch) { onChange(!on) } else Modifier),
    ) {
        Box(Modifier.offset(x = at, y = 2.dp).size(20.dp).clip(CircleShape).background(lerpColor(Visor.colors.textSecondary, Visor.colors.canvas, track)))
    }
}

private fun lerpColor(a: Color, b: Color, t: Float) = androidx.compose.ui.graphics.lerp(a, b, t)

/** A choice among [options]: the one in use, and the rest in a menu under it. */
@Composable
fun <T> Choice(options: List<Pair<T, String>>, chosen: T?, enabled: Boolean, max: Dp = 260.dp, onPick: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val touch = remember { MutableInteractionSource() }
    val hovered by touch.collectIsHoveredAsState()
    Box {
        Row(
            Modifier.heightIn(min = 30.dp).widthIn(max = max).clip(RoundedCornerShape(50))
                .background(if (hovered && enabled) Color(0xFF3D3D41) else Visor.colors.control)
                .then(if (enabled) Modifier.hoverable(touch).pointerHoverIcon(PointerIcon.Hand).clickable(touch, null) { open = true } else Modifier)
                .padding(start = 14.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                options.firstOrNull { it.first == chosen }?.second.orEmpty(), style = Visor.type.label, color = Visor.colors.textPrimary,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false),
            )
            Icon(Icons.ChevronDown, null, Modifier.padding(start = 4.dp).size(16.dp), tint = Visor.colors.textSecondary)
        }
        DropdownMenu(open, { open = false }, containerColor = Visor.colors.control, shape = RoundedCornerShape(12.dp)) {
            for ((value, label) in options) {
                DropdownMenuItem(
                    text = { Text(label, style = Visor.type.label, color = Visor.colors.textPrimary) },
                    onClick = {
                        open = false
                        if (value != chosen) onPick(value)
                    },
                    trailingIcon = { if (value == chosen) Icon(Icons.Check, null, Modifier.size(16.dp), tint = Visor.colors.textPrimary) },
                    modifier = Modifier.height(34.dp),
                )
            }
        }
    }
}

/** A number in a range, sent once the handle is let go. */
@Composable
fun Slide(value: Float, range: ClosedFloatingPointRange<Float>, step: Float, enabled: Boolean, label: (Float) -> String, onDone: (Float) -> Unit) {
    var at by remember(value) { mutableFloatStateOf(value) }
    val steps = if (step > 0f) (((range.endInclusive - range.start) / step).toInt() - 1).coerceIn(0, 200) else 0
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label(at), style = Visor.type.label, color = Visor.colors.textSecondary, modifier = Modifier.padding(end = 12.dp))
        Slider(
            at, { at = it }, Modifier.width(180.dp).height(24.dp), enabled = enabled, valueRange = range, steps = steps,
            onValueChangeFinished = { if (at != value) onDone(at) },
            colors = SliderDefaults.colors(
                thumbColor = Visor.colors.textPrimary, activeTrackColor = Visor.colors.textPrimary, inactiveTrackColor = Visor.colors.control,
                activeTickColor = Color.Transparent, inactiveTickColor = Color.Transparent,
                disabledThumbColor = Visor.colors.textSecondary, disabledActiveTrackColor = Visor.colors.textSecondary,
                disabledInactiveTrackColor = Visor.colors.control,
            ),
        )
    }
}

/** A line to search with. Each new [seek] brings the typing here, with what is written selected. */
@Composable
fun SearchField(query: String, onQuery: (String) -> Unit, hint: String, modifier: Modifier = Modifier, seek: Int = 0) {
    val focus = remember { FocusRequester() }
    var typed by remember { mutableStateOf(TextFieldValue(query)) }
    // Whoever holds the words may change them: cleared from outside, the field is empty.
    val value = if (typed.text == query) typed else TextFieldValue(query, TextRange(query.length))
    LaunchedEffect(seek) {
        if (seek > 0) {
            focus.requestFocus()
            typed = TextFieldValue(query, TextRange(0, query.length))
        }
    }
    Row(
        modifier.height(40.dp).clip(RoundedCornerShape(CARD_RADIUS)).background(Visor.colors.raised).padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Search, null, Modifier.size(16.dp), tint = Visor.colors.textSecondary)
        Box(Modifier.weight(1f).padding(start = 8.dp)) {
            if (query.isEmpty()) Text(hint, style = Visor.type.body, color = Visor.colors.textTertiary, maxLines = 1)
            BasicTextField(
                value, {
                    typed = it
                    if (it.text != query) onQuery(it.text)
                }, Modifier.fillMaxWidth().focusRequester(focus), singleLine = true,
                textStyle = Visor.type.body.copy(color = Visor.colors.textPrimary), cursorBrush = SolidColor(Visor.colors.textPrimary),
            )
        }
        if (query.isNotEmpty()) RoundIcon(Icons.Close, T.clear, { onQuery("") }, size = 22.dp, tint = Visor.colors.textSecondary)
    }
}

/** The type for what a program reads: an address, a command, a token. */
val MONO: TextStyle
    @Composable @ReadOnlyComposable get() = Visor.type.label.copy(fontFamily = FontFamily.Monospace, fontSize = 13.sp, lineHeight = 18.sp)

/** Where the field being typed in stands in the window, for [PageColumn] to tell a press outside it. */
class Typed {
    var bounds: Rect? = null
}

val LocalTyped = staticCompositionLocalOf { Typed() }

/** One line to type in, with where the cursor is. [tall] for the main thing a sheet asks; [inset] when it sits on a card. */
@Composable
fun Field(
    value: TextFieldValue, onValue: (TextFieldValue) -> Unit, hint: String, modifier: Modifier = Modifier,
    mono: Boolean = false, tall: Boolean = false, inset: Boolean = false,
) {
    val style = if (mono) MONO else Visor.type.body
    val shape = RoundedCornerShape(if (tall) 10.dp else 8.dp)
    Box(
        // A row's own fill, so it reads as a place to write and not as a hole.
        modifier.heightIn(min = if (tall) 44.dp else 36.dp).clip(shape).background(if (inset) Visor.colors.surface else Visor.colors.raised)
            .border(1.dp, Visor.colors.hairline, shape).padding(horizontal = 12.dp, vertical = 8.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        if (value.text.isEmpty()) Text(hint, style = style, color = Visor.colors.textTertiary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        BasicTextField(
            value, onValue, Modifier.fillMaxWidth(), singleLine = true,
            textStyle = style.copy(color = Visor.colors.textPrimary), cursorBrush = SolidColor(Visor.colors.textPrimary),
        )
    }
}

/** A row that is a choice: what is chosen as its words, and the rest in a menu under it. */
@Composable
fun <T> MenuRow(options: List<Pair<T, String>>, chosen: T, onPick: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        RowFrame(options.firstOrNull { it.first == chosen }?.second.orEmpty(), onClick = { open = true }) {
            Icon(Icons.UpDown, null, Modifier.size(18.dp), tint = Visor.colors.textSecondary)
        }
        DropdownMenu(open, { open = false }, containerColor = Visor.colors.control, shape = RoundedCornerShape(12.dp)) {
            for ((value, label) in options) {
                DropdownMenuItem(
                    text = { Text(label, style = Visor.type.body, color = Visor.colors.textPrimary) },
                    onClick = {
                        open = false
                        if (value != chosen) onPick(value)
                    },
                    trailingIcon = { if (value == chosen) Icon(Icons.Check, null, Modifier.size(16.dp), tint = Visor.colors.textPrimary) },
                    modifier = Modifier.height(38.dp),
                )
            }
        }
    }
}

/** How far along, from nothing to all. */
@Composable
fun Bar(fraction: Float, modifier: Modifier = Modifier) {
    val shown by animateFloatAsState(fraction.coerceIn(0f, 1f), tween(240))
    Box(modifier.height(3.dp).clip(RoundedCornerShape(50)).background(Visor.colors.control)) {
        Box(Modifier.fillMaxWidth(shown).height(3.dp).background(Visor.colors.textPrimary))
    }
}

/**
 * A page that is read: its title and its blocks, in one column in the middle of the page. Every page is this, so
 * none can stand somewhere else. With [back] the page is a place inside another, and the way out hangs left of its
 * title.
 */
@Composable
fun Page(
    title: String,
    back: (() -> Unit)? = null,
    scrolls: Boolean = true,
    // What tells this place from another, when its title is not it: a page whose title is being written.
    place: Any = title,
    // With this the title is written in place, and [unnamed] stands grey where nothing is written yet.
    rename: ((String) -> Unit)? = null,
    unnamed: String = "",
    // Each place starts at its top, unless the one that opens it keeps where it was.
    scroll: ScrollState = androidx.compose.runtime.key(place) { rememberScrollState() },
    trailing: @Composable RowScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    if (back != null) KeyLayer { event ->
        if (event.type == KeyEventType.KeyDown && event.isAltPressed && event.key == Key.DirectionLeft) {
            back()
            true
        } else false
    }
    val typed = LocalTyped.current
    val focus = LocalFocusManager.current
    var origin by remember { mutableStateOf(Offset.Zero) }
    // A press anywhere but in the field being typed in leaves it, which is when it writes: a toolkit field keeps
    // its focus through a click on bare ground.
    val leaves = Modifier.onGloballyPositioned { origin = it.positionInWindow() }.pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val field = typed.bounds
                if (event.type == PointerEventType.Press && field != null && !field.contains(origin + event.changes.first().position)) focus.clearFocus()
            }
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize().background(Visor.colors.canvas).then(leaves)) {
        val width = min(Frame.COLUMN, maxWidth - SIDE * 2)
        val start = (maxWidth - width) / 2
        Box(Modifier.fillMaxSize().then(if (scrolls) Modifier.verticalScroll(scroll) else Modifier)) {
            Column(Modifier.padding(start = start - Frame.HANG).width(width + Frame.HANG).then(if (scrolls) Modifier.padding(bottom = FOOT) else Modifier.fillMaxHeight())) {
                Row(Modifier.fillMaxWidth().padding(top = Frame.TOP, bottom = Frame.TITLE_GAP).height(TITLE_LINE), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.width(Frame.HANG)) {
                        if (back != null) RoundIcon(Icons.Back, T.back, back, size = 30.dp, tint = Visor.colors.textSecondary, keys = "Alt ←")
                    }
                    if (rename != null) TitleField(title, rename, unnamed, Modifier.weight(1f)) else TitleText(title, Modifier.weight(1f))
                    Row(Modifier.padding(start = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically, content = trailing)
                }
                Column(Modifier.padding(start = Frame.HANG).then(if (scrolls) Modifier else Modifier.fillMaxHeight())) {
                    CompositionLocalProvider(LocalMargin provides start) { content() }
                }
            }
        }
    }
}

// The title's own line: a button beside it is this tall and stands on it.
private val TITLE_LINE = 38.dp

@Composable
fun Gap(height: Dp) = Spacer(Modifier.height(height))
