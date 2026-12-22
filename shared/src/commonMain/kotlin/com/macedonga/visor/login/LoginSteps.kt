package com.macedonga.visor.login

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.macedonga.visor.core.design.Visor
import com.macedonga.visor.res.Res
import com.macedonga.visor.res.login_code
import com.macedonga.visor.res.native_login_request_failed
import com.macedonga.visor.res.native_login_stuck
import com.macedonga.visor.res.settings_back
import com.macedonga.visor.settings.ActionPill
import com.macedonga.visor.settings.ProgressRing
import com.macedonga.visor.settings.RoundIcon
import com.macedonga.visor.settings.SIDE
import com.macedonga.visor.settings.SheetBody
import com.macedonga.visor.settings.SheetTitle
import com.macedonga.visor.settings.VisorSheet
import com.macedonga.visor.settings.WidePill
import com.macedonga.visor.ui.BackHandler
import com.macedonga.visor.ui.VisorIcons
import com.macedonga.visor.ui.asHeading
import com.macedonga.visor.ui.fieldHint
import com.macedonga.visor.ui.fieldLabel
import com.macedonga.visor.ui.stringResource
import kotlinx.coroutines.delay

/** The login's frame: the canvas, a way back at the top, and the login under it. */
@Composable
fun LoginFrame(onBack: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    BackHandler(onBack = onBack)
    Column(
        Modifier
            .fillMaxSize()
            .background(Visor.colors.canvas)
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .imePadding(),
    ) {
        Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 8.dp)) {
            RoundIcon(VisorIcons.ChevronLeft, stringResource(Res.string.settings_back), onBack)
        }
        content()
    }
}

/** Meta's login steps, each reduced to its title, lines, fields and buttons. */
@Composable
fun MetaLoginPage(model: LoginModel) {
    val s by model.step.collectAsStateWithLifecycle()
    val step = s
    val back = {
        val own = step?.back
        if (own != null) own() else model.back()
    }
    LoginFrame(back) {
        Column(Modifier.fillMaxSize().padding(horizontal = 24.dp)) {
            if (step == null || step.items.isEmpty()) {
                // Nothing to draw and nothing on its way is a step Visor cannot show: say so instead of spinning forever.
                var stuck by remember(step?.version) { mutableStateOf(false) }
                LaunchedEffect(step?.version, step?.busy) {
                    if (step != null && !step.busy) {
                        delay(STUCK_MS)
                        stuck = true
                        model.stuck()
                    }
                }
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    if (stuck) {
                        Text(stringResource(Res.string.native_login_stuck), style = Visor.type.body, color = Visor.colors.textSecondary, textAlign = TextAlign.Center)
                    } else {
                        ProgressRing(null, Modifier.size(28.dp), color = Visor.colors.textSecondary)
                    }
                }
            } else {
                Content(step)
            }
        }
    }
    step?.dialog?.let { d ->
        VisorSheet(model::dismissDialog) {
            val message = if (d.failed) stringResource(Res.string.native_login_request_failed) else d.message
            SheetBody { (d.title ?: message)?.let { SheetTitle(it, message.takeIf { d.title != null }) } }
            FlowRow(Modifier.padding(horizontal = SIDE), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                // Meta lists the main answer last; it goes first and white, as in every other sheet.
                d.answers.asReversed().forEachIndexed { i, (label, answer) -> ActionPill(label, answer, quiet = i > 0) }
            }
        }
    }
}

@Composable
private fun Content(s: LoginStep) {
    val buttons = s.items.filterIsInstance<LoginItem.Button>()
    val primary = buttons.firstOrNull { it.primary }
    val others = buttons.filter { it !== primary }
    val fields = s.items.filterIsInstance<LoginItem.Field>()
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(top = 24.dp)) {
            s.items.forEach { item ->
                when (item) {
                    is LoginItem.Heading -> Text(item.text, style = Visor.type.title, color = Visor.colors.textPrimary, modifier = Modifier.asHeading().padding(bottom = 12.dp))
                    is LoginItem.Paragraph -> ParagraphText(item)
                    is LoginItem.Field -> FieldWell(item, index = fields.indexOf(item), depth = s.depth, last = item === fields.last()) {
                        primary?.takeIf { it.enabled }?.onClick?.invoke()
                    }
                    is LoginItem.Button -> {}
                }
            }
            // The step's other ways on (another code, a password instead): quiet pills under what it asks.
            if (others.isNotEmpty()) {
                FlowRow(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    others.forEach { action -> ActionPill(action.label, action.onClick, quiet = true, enabled = action.enabled && !s.busy) }
                }
            }
        }
        Toast(s)
        if (primary != null) {
            WidePill(primary.label, primary.onClick, Modifier.padding(top = 8.dp).fillMaxWidth(), enabled = primary.enabled && !s.busy, busy = s.busy)
        }
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun ParagraphText(item: LoginItem.Paragraph) {
    val text = buildAnnotatedString {
        item.spans.forEach { span ->
            val click = span.onClick
            if (click != null) {
                withLink(LinkAnnotation.Clickable("bloks") { click() }) {
                    withStyle(SpanStyle(color = Visor.colors.textPrimary, textDecoration = TextDecoration.Underline)) { append(span.text) }
                }
            } else {
                append(span.text)
            }
        }
    }
    Text(
        text,
        style = Visor.type.body,
        color = if (item.error) Visor.colors.signal else Visor.colors.textSecondary,
        modifier = Modifier.padding(bottom = 12.dp),
    )
}

/** Meta's toast ("code sent"): a quiet line above the button for as long as Meta asks. */
@Composable
private fun ColumnScope.Toast(s: LoginStep) {
    var shown by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(s.toastCount) {
        if (s.toastCount == 0 || s.toast == null) return@LaunchedEffect
        shown = s.toast
        delay(s.toastMillis.coerceIn(1500L, 8000L))
        shown = null
    }
    AnimatedVisibility(shown != null, Modifier.align(Alignment.CenterHorizontally), enter = fadeIn(), exit = fadeOut()) {
        Text(
            shown.orEmpty(),
            style = Visor.type.label,
            color = Visor.colors.textPrimary,
            modifier = Modifier
                .padding(bottom = 8.dp)
                .clip(RoundedCornerShape(50))
                .background(Visor.colors.control)
                .padding(horizontal = 18.dp, vertical = 11.dp)
                .semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
}

/** A field in the setup's look: a rounded well, its name inside while empty, the text in white as it is typed. */
@Composable
private fun FieldWell(item: LoginItem.Field, index: Int, depth: Int, last: Boolean, onGo: () -> Unit) {
    val focus = LocalFocusManager.current
    // Go on the last field or one with its own submit; Next moves on to the field below.
    val go = last || item.onSubmit != null
    // Meta redraws the step on every keystroke and may hand a new field each time: the field is its place on the
    // step, and it keeps its own text and cursor.
    var value by remember(depth, index) { mutableStateOf(TextFieldValue(item.text, TextRange(item.text.length))) }
    val text = value.text
    val requester = remember(depth, index) { FocusRequester() }
    if (index == 0) LaunchedEffect(depth) { runCatching { requester.requestFocus() } }
    val code = item.keyboard == "passcode"
    val label = item.label.ifEmpty { if (code) stringResource(Res.string.login_code) else item.hint }
    val style = if (code) {
        Visor.type.readoutSmall.copy(color = Visor.colors.textPrimary, fontSize = 28.sp, letterSpacing = 10.sp, textAlign = TextAlign.Center)
    } else {
        Visor.type.body.copy(color = Visor.colors.textPrimary)
    }
    Box(
        Modifier
            .padding(top = 8.dp, bottom = 12.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Visor.colors.raised)
            .padding(horizontal = 16.dp, vertical = if (code) 18.dp else 16.dp),
        contentAlignment = if (code) Alignment.Center else Alignment.CenterStart,
    ) {
        if (text.isEmpty()) Text(label, style = Visor.type.body, color = Visor.colors.textTertiary, modifier = Modifier.fieldHint())
        BasicTextField(
            value = value,
            onValueChange = { next ->
                val clipped = if (item.maxLength > 0 && next.text.length > item.maxLength) {
                    next.copy(text = next.text.take(item.maxLength), selection = TextRange(item.maxLength))
                } else {
                    next
                }
                val changed = clipped.text != value.text
                value = clipped
                if (changed) item.onText(clipped.text)
            },
            enabled = item.enabled,
            singleLine = true,
            textStyle = style,
            cursorBrush = SolidColor(Color.White),
            // Meta masks a code field; here the digits show, as they do in the Meta app's own boxes.
            visualTransformation = if (item.secret && !code) PasswordVisualTransformation() else VisualTransformation.None,
            keyboardOptions = KeyboardOptions(
                keyboardType = when (item.keyboard) {
                    "email" -> KeyboardType.Email
                    "password" -> KeyboardType.Password
                    "passcode", "number", "amount" -> KeyboardType.Number
                    "phone" -> KeyboardType.Phone
                    else -> KeyboardType.Text
                },
                imeAction = if (go) ImeAction.Go else ImeAction.Next,
            ),
            keyboardActions = KeyboardActions(onAny = { if (go) item.onSubmit?.invoke() ?: onGo() else focus.moveFocus(FocusDirection.Down) }),
            modifier = Modifier
                .fillMaxWidth()
                .focusRequester(requester)
                .onFocusChanged { f -> item.onFocus(f.isFocused) }
                .fieldLabel(label),
        )
    }
}

// How long a step may show nothing, with nothing on its way, before the page says it cannot show it.
private const val STUCK_MS = 20_000L
