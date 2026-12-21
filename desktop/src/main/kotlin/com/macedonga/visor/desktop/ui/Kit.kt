package com.macedonga.visor.desktop.ui

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.TooltipArea
import androidx.compose.foundation.TooltipPlacement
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
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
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
import kotlinx.coroutines.delay

/** The air beside a page, and where every page's title, search and rows start. Less in a narrow window. */
val LocalGutter = compositionLocalOf { 56.dp }
val SIDE: Dp
    @Composable @ReadOnlyComposable get() = LocalGutter.current
val CARD_RADIUS = 12.dp
// Under the pointer, and chosen: two steps, so one is never taken for the other.
val HOVER = Color.White.copy(alpha = 0.04f)
val CHOSEN = Color.White.copy(alpha = 0.09f)

/** The main answer on a screen: white, or grey when [quiet]. */
@Composable
fun Pill(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, quiet: Boolean = false, enabled: Boolean = true, busy: Boolean = false, small: Boolean = false) {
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
            .clickable(interactionSource = touch, indication = null, enabled = enabled && !busy, role = Role.Button, onClick = onClick)
            .padding(horizontal = if (small) 14.dp else 18.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (busy) Spinner(16.dp, ink) else Text(text, style = if (small) Visor.type.label else Visor.type.body, color = ink, maxLines = 1)
    }
}

@Composable
fun Spinner(size: Dp = 18.dp, color: Color = Visor.colors.textPrimary) {
    CircularProgressIndicator(Modifier.size(size), color = color, strokeWidth = 2.dp, trackColor = Color.Transparent)
}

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
fun SectionLabel(text: String, modifier: Modifier = Modifier, top: Dp = 32.dp) {
    Text(text, style = Visor.type.label, color = Visor.colors.textTertiary, modifier = modifier.padding(start = 16.dp, top = top, bottom = 8.dp))
}

/** A row: its title on the left, what it holds on the right. A locked row is dim and does nothing. */
@Composable
fun RowFrame(
    title: String,
    modifier: Modifier = Modifier,
    sub: String? = null,
    problem: String? = null,
    locked: Boolean = false,
    onClick: (() -> Unit)? = null,
    // The second line is something a program reads, such as a setting's key; [before] are words ahead of it.
    code: Boolean = false,
    before: String? = null,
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
            .then(if (active) Modifier.hoverable(touch).pointerHoverIcon(PointerIcon.Hand).clickable(touch, null, onClick = onClick) else Modifier)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).graphicsLayer { alpha = if (locked) 0.45f else 1f }) {
            Text(title, style = Visor.type.body, color = Visor.colors.textPrimary)
            if (sub != null) {
                Row(Modifier.padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (before != null) Text("$before · ", style = Visor.type.label, color = Visor.colors.textTertiary)
                    Text(
                        sub, style = if (code) MONO.copy(fontSize = 12.sp, lineHeight = 16.sp) else Visor.type.label,
                        color = if (code) Visor.colors.textTertiary else Visor.colors.textSecondary,
                    )
                }
            }
            if (problem != null) Text(problem, style = Visor.type.label, color = Visor.colors.signal, modifier = Modifier.padding(top = 2.dp))
        }
        Row(Modifier.padding(start = 16.dp).graphicsLayer { alpha = if (locked) 0.45f else 1f }, verticalAlignment = Alignment.CenterVertically, content = trailing)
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
fun <T> Choice(options: List<Pair<T, String>>, chosen: T?, enabled: Boolean, onPick: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val touch = remember { MutableInteractionSource() }
    val hovered by touch.collectIsHoveredAsState()
    Box {
        Row(
            Modifier.heightIn(min = 30.dp).widthIn(max = 260.dp).clip(RoundedCornerShape(50))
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

@Composable
fun SearchField(query: String, onQuery: (String) -> Unit, hint: String, modifier: Modifier = Modifier) {
    Row(
        modifier.height(36.dp).clip(RoundedCornerShape(50)).background(Visor.colors.raised).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Search, null, Modifier.size(16.dp), tint = Visor.colors.textSecondary)
        Box(Modifier.weight(1f).padding(start = 8.dp)) {
            if (query.isEmpty()) Text(hint, style = Visor.type.body, color = Visor.colors.textTertiary, maxLines = 1)
            BasicTextField(
                query, onQuery, Modifier.fillMaxWidth(), singleLine = true,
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

/** One line at the foot of the window, for a moment. */
class Notice {
    var text by mutableStateOf<String?>(null)
        private set
    private var at by mutableStateOf(0L)

    fun show(words: String) {
        text = words
        at = System.nanoTime()
    }

    @Composable
    fun Show(modifier: Modifier = Modifier) {
        LaunchedEffect(at) {
            if (text == null) return@LaunchedEffect
            delay(3_200)
            text = null
        }
        val words = text ?: return
        Text(
            words, style = Visor.type.label, color = Visor.colors.canvas,
            modifier = modifier.clip(RoundedCornerShape(50)).background(Visor.colors.textPrimary).padding(horizontal = 16.dp, vertical = 9.dp),
        )
    }
}

/** A page's title, at the same place on every page, with a line under it when the page has one to say. */
@Composable
fun PageTitle(
    text: String, modifier: Modifier = Modifier, sub: String? = null, under: (@Composable () -> Unit)? = null,
    trailing: @Composable RowScope.() -> Unit = {},
) {
    // With a state under the title, what is beside it stays on the title's own line while the state comes and goes.
    Row(modifier.fillMaxWidth().padding(top = 44.dp, bottom = 24.dp), verticalAlignment = if (under != null) Alignment.Top else Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(text, style = Visor.type.display, color = Visor.colors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (sub != null) Text(sub, style = Visor.type.body, color = Visor.colors.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
            // A page whose state is more than words says it here, where the line under the title goes.
            if (under != null) Box(Modifier.padding(top = 4.dp)) { under() }
        }
        Row(
            if (under != null) Modifier.padding(top = 2.dp) else Modifier,
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically, content = trailing,
        )
    }
}

/**
 * A page that is read, not looked at: a column as wide as it reads well, on the page's axis. A list stretched across
 * a wide screen puts a row's name and its switch a metre apart.
 */
@Composable
fun PageColumn(max: Dp, scrolls: Boolean = true, content: @Composable ColumnScope.() -> Unit) {
    val scroll = rememberScrollState()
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
        val gutter = SIDE
        val width = min(max, maxWidth - gutter * 2)
        val start = (pageAxis(maxWidth) - width / 2).coerceAtMost(maxWidth - gutter - width).coerceAtLeast(gutter)
        Box(Modifier.fillMaxSize().then(if (scrolls) Modifier.verticalScroll(scroll) else Modifier)) {
            Column(
                Modifier.padding(start = start).width(width).then(if (scrolls) Modifier.padding(bottom = 96.dp) else Modifier.fillMaxHeight()),
                content = content,
            )
        }
    }
}

/**
 * Where a page's middle is, from the page's left edge: the middle of the page, and on a very wide window the middle of
 * the window, where the person looks. The Home stands on it and every read page is centred on it, so going from one
 * to another does not send the eye across the screen.
 */
@Composable
fun pageAxis(page: Dp): Dp = if (page >= VERY_WIDE) (page - LocalRail.current) / 2 else page / 2

private val VERY_WIDE = 2400.dp

@Composable
fun Gap(height: Dp) = Spacer(Modifier.height(height))
