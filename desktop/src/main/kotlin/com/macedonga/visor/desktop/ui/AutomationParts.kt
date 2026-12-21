package com.macedonga.visor.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import com.macedonga.visor.core.design.Visor
import com.macedonga.visor.desktop.Auto
import com.macedonga.visor.desktop.T
import com.macedonga.visor.desktop.WRITTEN
import java.time.DayOfWeek
import java.time.format.TextStyle

/** One thing to pick: its name, and what it holds now when it holds something. */
class Pick(val key: String, val title: String, val value: String? = null, val icon: ImageVector? = null)

/**
 * Things to pick from, under a field that narrows them as it is typed in. It opens under what holds it, or over it
 * when the window ends first. The arrows move, Enter picks, Esc leaves.
 */
@Composable
fun Picker(groups: List<Pair<String?, List<Pick>>>, onClose: () -> Unit, width: Dp = 420.dp, onPick: (Pick) -> Unit) {
    var query by remember { mutableStateOf("") }
    var at by remember { mutableStateOf(0) }
    val focus = remember { FocusRequester() }
    val shown = groups.map { (label, picks) -> label to picks.filter { query.isBlank() || it.title.contains(query.trim(), ignoreCase = true) } }.filter { it.second.isNotEmpty() }
    val flat = shown.flatMap { it.second }
    val shape = RoundedCornerShape(12.dp)
    Popup(popupPositionProvider = remember { under() }, onDismissRequest = onClose, properties = PopupProperties(focusable = true)) {
        Column(
            Modifier.width(width).heightIn(max = 440.dp).clip(shape).background(Visor.colors.surface).border(1.dp, Visor.colors.hairline, shape)
                .onPreviewKeyEvent { event ->
                    if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    when (event.key) {
                        Key.DirectionDown -> at = (at + 1).coerceAtMost(flat.lastIndex.coerceAtLeast(0))
                        Key.DirectionUp -> at = (at - 1).coerceAtLeast(0)
                        Key.Enter, Key.NumPadEnter -> flat.getOrNull(at)?.let(onPick)
                        Key.Escape -> onClose()
                        else -> return@onPreviewKeyEvent false
                    }
                    true
                }
                .padding(8.dp),
        ) {
            if (groups.sumOf { it.second.size } > 7) {
                SearchField(query, {
                    query = it
                    at = 0
                }, T.search, Modifier.fillMaxWidth().padding(bottom = 6.dp).focusRequester(focus))
                LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
            }
            Column(Modifier.verticalScroll(rememberScrollState())) {
                var n = 0
                for ((label, picks) in shown) {
                    if (label != null) Text(label, style = Visor.type.label, color = Visor.colors.textTertiary, modifier = Modifier.padding(start = 10.dp, top = 8.dp, bottom = 4.dp))
                    for (pick in picks) {
                        val i = n++
                        val touch = remember(pick.key) { MutableInteractionSource() }
                        val hovered by touch.collectIsHoveredAsState()
                        Row(
                            Modifier.fillMaxWidth().height(38.dp).clip(RoundedCornerShape(8.dp)).background(if (hovered || i == at) CHOSEN else Color.Transparent)
                                .hoverable(touch).pointerHoverIcon(PointerIcon.Hand).clickable(touch, null) { onPick(pick) }.padding(horizontal = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (pick.icon != null) Icon(pick.icon, null, Modifier.padding(end = 10.dp).size(18.dp), tint = Visor.colors.textSecondary)
                            Text(pick.title, style = Visor.type.body, color = Visor.colors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                            if (!pick.value.isNullOrEmpty()) Text(
                                pick.value, style = MONO.copy(fontSize = 12.sp), color = Visor.colors.textTertiary, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(start = 12.dp).widthIn(max = 180.dp),
                            )
                        }
                    }
                }
                if (flat.isEmpty()) Text(T.noResults, style = Visor.type.body, color = Visor.colors.textTertiary, modifier = Modifier.padding(10.dp))
            }
        }
    }
}

/** A choice made in a [Picker]: what is chosen as a pill, the rest behind it. */
@Composable
fun PickPill(text: String, groups: List<Pair<String?, List<Pick>>>, modifier: Modifier = Modifier, missing: Boolean = false, onPick: (Pick) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val touch = remember { MutableInteractionSource() }
    val hovered by touch.collectIsHoveredAsState()
    Box(modifier) {
        Row(
            Modifier.heightIn(min = 30.dp).widthIn(max = 260.dp).clip(RoundedCornerShape(50)).background(if (hovered) Color(0xFF3D3D41) else Visor.colors.control)
                .hoverable(touch).pointerHoverIcon(PointerIcon.Hand).clickable(touch, null) { open = true }.padding(start = 14.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text, style = Visor.type.label, color = if (missing) Visor.colors.textSecondary else Visor.colors.textPrimary, maxLines = 1,
                overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false),
            )
            Icon(Icons.ChevronDown, null, Modifier.padding(start = 4.dp).size(16.dp), tint = Visor.colors.textSecondary)
        }
        if (open) Picker(groups, { open = false }) {
            open = false
            onPick(it)
        }
    }
}

/** A line between two parts of a [Menu]. */
val RULE: Pair<String, () -> Unit> = "" to {}

/**
 * A short menu of things to do, its right edge on the right edge of what opened it. The arrows move, Enter does,
 * Esc leaves; a null item is one that is not offered now.
 */
@Composable
fun Menu(open: Boolean, onClose: () -> Unit, vararg items: Pair<String, () -> Unit>?, width: Dp = 220.dp) {
    if (!open) return
    val offered = items.filterNotNull()
    val acts = offered.filter { it !== RULE }
    var at by remember { mutableStateOf(-1) }
    val focus = remember { FocusRequester() }
    val shape = RoundedCornerShape(12.dp)
    Popup(popupPositionProvider = remember { under(end = true) }, onDismissRequest = onClose, properties = PopupProperties(focusable = true)) {
        Column(
            Modifier.width(width).clip(shape).background(Visor.colors.control).border(1.dp, Visor.colors.hairline, shape).focusRequester(focus).focusable()
                .onPreviewKeyEvent { event ->
                    if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    when (event.key) {
                        Key.DirectionDown -> at = (at + 1).coerceAtMost(acts.lastIndex)
                        Key.DirectionUp -> at = (at - 1).coerceAtLeast(0)
                        Key.Enter, Key.NumPadEnter -> acts.getOrNull(at)?.let {
                            onClose()
                            it.second()
                        }
                        Key.Escape -> onClose()
                        else -> return@onPreviewKeyEvent false
                    }
                    true
                }
                .padding(6.dp),
        ) {
            LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
            for (item in offered) {
                if (item === RULE) {
                    Box(Modifier.padding(horizontal = 10.dp, vertical = 6.dp).fillMaxWidth().height(1.dp).background(Visor.colors.hairline))
                    continue
                }
                val touch = remember(item.first) { MutableInteractionSource() }
                val hovered by touch.collectIsHoveredAsState()
                Row(
                    Modifier.fillMaxWidth().height(34.dp).clip(RoundedCornerShape(8.dp)).background(if (hovered || acts.getOrNull(at) === item) Color(0x1FFFFFFF) else Color.Transparent)
                        .hoverable(touch).pointerHoverIcon(PointerIcon.Hand).clickable(touch, null) {
                            onClose()
                            item.second()
                        }.padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(item.first, style = Visor.type.label, color = Visor.colors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

// Under what holds it, or over it when the window ends first; with [end], by its right edge.
private fun under(end: Boolean = false) = object : PopupPositionProvider {
    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize): IntOffset {
        val wanted = if (end) anchorBounds.right - popupContentSize.width else anchorBounds.left
        val x = wanted.coerceIn(8, (windowSize.width - popupContentSize.width - 8).coerceAtLeast(8))
        val below = anchorBounds.bottom + 4
        val y = if (below + popupContentSize.height <= windowSize.height - 8) below else (anchorBounds.top - 4 - popupContentSize.height).coerceAtLeast(8)
        return IntOffset(x, y)
    }
}

/** The seven days, the chosen ones lit. None chosen is every day. */
@Composable
fun Weekdays(chosen: List<Int>, onChange: (List<Int>) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        for (day in 1..7) {
            val on = day in chosen
            Box(
                Modifier.size(24.dp).clip(CircleShape).background(if (on) Visor.colors.textPrimary else Visor.colors.control).pointerHoverIcon(PointerIcon.Hand)
                    .clickable(remember { MutableInteractionSource() }, null) { onChange(if (on) chosen - day else (chosen + day).sorted()) },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    DayOfWeek.of(day).getDisplayName(TextStyle.NARROW, WRITTEN).uppercase(), style = Visor.type.label.copy(fontSize = 11.sp),
                    color = if (on) Visor.colors.canvas else Visor.colors.textSecondary,
                )
            }
        }
    }
}

/** A few characters to type: a number, a time. It keeps its own cursor, and takes [text] back when that changes elsewhere. */
@Composable
fun Entry(text: String, onText: (String) -> Unit, hint: String, modifier: Modifier = Modifier, mono: Boolean = false, wrong: Boolean = false) {
    var field by remember { mutableStateOf(TextFieldValue(text, TextRange(text.length))) }
    if (field.text != text) field = TextFieldValue(text, TextRange(text.length))
    val style = if (mono) MONO else Visor.type.body
    val shape = RoundedCornerShape(8.dp)
    Box(
        modifier.heightIn(min = 32.dp).clip(shape).background(Visor.colors.surface).border(1.dp, if (wrong) Visor.colors.signal else Visor.colors.hairline, shape)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        if (field.text.isEmpty()) Text(hint, style = style, color = Visor.colors.textTertiary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        BasicTextField(
            field, {
                field = it
                if (it.text != text) onText(it.text)
            }, Modifier.fillMaxWidth(), singleLine = true,
            textStyle = style.copy(color = Visor.colors.textPrimary), cursorBrush = SolidColor(Visor.colors.textPrimary),
        )
    }
}

// A value in a field, shown by its name on a pill and stepped over as one letter.
private class Pills(private val label: (String, String?) -> String?, private val bad: Color, private val font: androidx.compose.ui.text.TextStyle) : VisualTransformation {
    /** Where the pills stand in what is shown, and whether each names something that is there. */
    var spans: List<Triple<Int, Int, Boolean>> = emptyList()
        private set

    override fun filter(text: AnnotatedString): TransformedText {
        val out = StringBuilder()
        val cuts = ArrayList<IntArray>()
        val marks = ArrayList<Triple<Int, Int, Boolean>>()
        var at = 0
        for (match in Auto.TOKEN.findAll(text.text)) {
            out.append(text.text, at, match.range.first)
            val name = label(match.groupValues[1] + "." + match.groupValues[2], match.groupValues[3].ifEmpty { null })
            val shown = "\u2009" + (name ?: "?") + "\u2009"
            cuts += intArrayOf(match.range.first, match.range.last + 1, out.length, out.length + shown.length)
            marks += Triple(out.length, out.length + shown.length, name != null)
            out.append(shown)
            at = match.range.last + 1
        }
        out.append(text.text, at, text.text.length)
        spans = marks
        val mapping = object : OffsetMapping {
            override fun originalToTransformed(offset: Int): Int {
                var shift = 0
                for (cut in cuts) {
                    if (offset <= cut[0]) break
                    if (offset < cut[1]) return cut[3]
                    shift = cut[3] - cut[1]
                }
                return offset + shift
            }

            override fun transformedToOriginal(offset: Int): Int {
                var shift = 0
                for (cut in cuts) {
                    if (offset <= cut[2]) break
                    if (offset < cut[3]) return if (offset - cut[2] < (cut[3] - cut[2] + 1) / 2) cut[0] else cut[1]
                    shift = cut[1] - cut[3]
                }
                return offset + shift
            }
        }
        val styles = marks.map { (from, to, known) ->
            AnnotatedString.Range(SpanStyle(color = if (known) Color.Unspecified else bad, fontFamily = font.fontFamily, fontSize = font.fontSize), from, to)
        }
        return TransformedText(AnnotatedString(out.toString(), spanStyles = styles), mapping)
    }
}

// A secret header's value is dots until the field is being written in.
private object Hidden : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText = TransformedText(
        AnnotatedString(text.text.lines().joinToString("\n") { line -> line.indexOf(':').let { if (it < 0) line else line.take(it + 1) + line.drop(it + 1).map { c -> if (c == ' ') ' ' else '•' }.joinToString("") } }),
        OffsetMapping.Identity,
    )
}

/**
 * What was typed, with a value taken or left whole: a cut that touches one takes all of it, and the cursor never
 * rests inside one.
 */
private fun whole(old: TextFieldValue, new: TextFieldValue): TextFieldValue {
    val tokens = Auto.TOKEN.findAll(old.text).map { it.range }.toList()
    if (tokens.isEmpty()) return new
    if (old.text == new.text) {
        val at = new.selection
        if (!at.collapsed) return new
        val inside = tokens.firstOrNull { at.start > it.first && at.start <= it.last } ?: return new
        return new.copy(selection = TextRange(if (at.start < old.selection.start) inside.first else inside.last + 1))
    }
    val a = old.text
    val b = new.text
    var head = 0
    while (head < a.length && head < b.length && a[head] == b[head]) head++
    var tail = 0
    while (tail < a.length - head && tail < b.length - head && a[a.length - 1 - tail] == b[b.length - 1 - tail]) tail++
    var from = head
    var to = a.length - tail
    var grew = false
    for (token in tokens) {
        if (from > token.first && from <= token.last) {
            from = token.first
            grew = true
        }
        if (to > token.first && to <= token.last) {
            to = token.last + 1
            grew = true
        }
    }
    if (!grew) return new
    val put = b.substring(head, b.length - tail)
    return TextFieldValue(a.substring(0, from) + put + a.substring(to), TextRange(from + put.length))
}

/**
 * A place to write in, where a value from the event or from a step before can go: typing `{` or pressing the plus
 * opens the values there are, and the one picked stands in the text by its name. [lines] over one lets it be several
 * lines; [secret] shows what follows each name as dots while it is not being written.
 */
@Composable
fun ValueField(
    text: String,
    onText: (String) -> Unit,
    hint: String,
    offered: List<Pair<String?, List<Pick>>>,
    label: (String, String?) -> String?,
    modifier: Modifier = Modifier,
    mono: Boolean = false,
    lines: Int = 1,
    secret: Boolean = false,
    wrong: Boolean = false,
    trailing: (@Composable () -> Unit)? = null,
) {
    var field by remember { mutableStateOf(TextFieldValue(text, TextRange(text.length))) }
    if (field.text != text) field = TextFieldValue(text, TextRange(field.selection.end.coerceAtMost(text.length)))
    var picking by remember { mutableStateOf(false) }
    // A moment asks how it is to be written before it goes in.
    var moment by remember { mutableStateOf<Pick?>(null) }
    var focused by remember { mutableStateOf(false) }
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    val focus = remember { FocusRequester() }
    val style = if (mono) MONO else Visor.type.body
    val small = Visor.type.label
    val bad = Visor.colors.signal
    val pills = remember(label) { Pills(label, bad, small) }.takeIf { !secret || focused }
    val fill = Visor.colors.control
    val shape = RoundedCornerShape(8.dp)
    fun put(token: String) {
        val at = field.selection
        val next = TextFieldValue(field.text.replaceRange(at.min, at.max, token), TextRange(at.min + token.length))
        field = next
        onText(next.text)
        runCatching { focus.requestFocus() }
    }
    Box(modifier) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = if (lines > 1) 36.dp + 18.dp * (lines - 1) else 36.dp).clip(shape).background(Visor.colors.surface)
                .border(1.dp, if (wrong) Visor.colors.signal else Visor.colors.hairline, shape).padding(start = 12.dp, end = 5.dp),
            verticalAlignment = if (lines > 1) Alignment.Top else Alignment.CenterVertically,
        ) {
            Box(Modifier.weight(1f).padding(vertical = 8.dp), contentAlignment = Alignment.CenterStart) {
                if (field.text.isEmpty()) Text(hint, style = style, color = Visor.colors.textTertiary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                BasicTextField(
                    field, { typed ->
                        var next = whole(field, typed)
                        if (lines == 1 && '\n' in next.text) next = next.copy(text = next.text.replace("\n", ""))
                        // A brace opens the values, and is not itself written.
                        val brace = next.text.length == field.text.length + 1 && next.selection.collapsed && next.selection.start > 0 && next.text[next.selection.start - 1] == '{' && offered.isNotEmpty()
                        if (brace) {
                            picking = true
                            return@BasicTextField
                        }
                        field = next
                        if (next.text != text) onText(next.text)
                    },
                    Modifier.fillMaxWidth().focusRequester(focus).onFocusChanged { focused = it.isFocused }.drawBehind {
                        val now = layout ?: return@drawBehind
                        val length = now.layoutInput.text.length
                        for ((from, to, _) in pills?.spans.orEmpty()) {
                            var i = from
                            while (i < to && to <= length) {
                                val line = now.getLineForOffset(i)
                                val end = minOf(to, now.getLineEnd(line))
                                val left = now.getHorizontalPosition(i, true)
                                val right = if (end < to) now.getLineRight(line) else now.getHorizontalPosition(end, true)
                                drawRoundRect(
                                    fill, Offset(left, now.getLineTop(line) + 1.dp.toPx()),
                                    Size(right - left, now.getLineBottom(line) - now.getLineTop(line) - 2.dp.toPx()), CornerRadius(5.dp.toPx()),
                                )
                                if (end <= i) break
                                i = end
                            }
                        }
                    },
                    textStyle = style.copy(color = Visor.colors.textPrimary), cursorBrush = SolidColor(Visor.colors.textPrimary),
                    visualTransformation = pills ?: Hidden, onTextLayout = { layout = it },
                )
            }
            if (offered.isNotEmpty()) RoundIcon(Icons.Plus, T.insertValue, { picking = true }, Modifier.padding(top = if (lines > 1) 5.dp else 0.dp), size = 26.dp, tint = Visor.colors.textSecondary)
            trailing?.invoke()
        }
        if (picking) {
            val forms = moment
            val shown = if (forms == null) offered else listOf(
                forms.title to (listOf(Pick("{${forms.key}}", com.macedonga.visor.desktop.Automations.shown(forms.key, System.currentTimeMillis().toString()))) +
                    Auto.DATES.map { Pick("{${forms.key}:$it}", com.macedonga.visor.desktop.AutoWords.form(it)) }),
            )
            Picker(shown, {
                picking = false
                moment = null
            }, width = 360.dp) { pick ->
                when {
                    forms != null -> {
                        put(pick.key)
                        picking = false
                        moment = null
                    }
                    pick.key.substringAfter('.') in Auto.MOMENTS -> moment = pick
                    else -> {
                        put("{${pick.key}}")
                        picking = false
                    }
                }
            }
        }
    }
}

/** A field under its name. */
@Composable
fun Labeled(label: String, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Column(modifier) {
        Text(label, style = Visor.type.label, color = Visor.colors.textSecondary, modifier = Modifier.padding(bottom = 6.dp))
        content()
    }
}

/** A choice or a switch inside a step: its name, and what it is set to at the row's end. */
@Composable
fun Setting(label: String, content: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 34.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = Visor.type.body, color = Visor.colors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        Spacer(Modifier.width(12.dp))
        content()
    }
}
