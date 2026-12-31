package com.macedonga.visor.setup

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.macedonga.visor.core.connection.GlassesTarget
import com.macedonga.visor.core.design.LightLook
import com.macedonga.visor.core.design.Mood
import com.macedonga.visor.core.design.Visor
import com.macedonga.visor.core.design.VisorColors
import com.macedonga.visor.core.design.lookOf
import com.macedonga.visor.core.identity.provision.ProvisionStep
import com.macedonga.visor.res.*
import com.macedonga.visor.res.Res
import com.macedonga.visor.res.login_accounts_center
import com.macedonga.visor.res.login_facebook_help
import com.macedonga.visor.res.login_first_steps_help
import com.macedonga.visor.settings.CARD_RADIUS
import com.macedonga.visor.settings.ConfirmSheet
import com.macedonga.visor.settings.Hairline
import com.macedonga.visor.settings.ProgressBar
import com.macedonga.visor.settings.Spinner
import com.macedonga.visor.settings.WidePill
import com.macedonga.visor.stage.LocalStage
import com.macedonga.visor.stage.SETTLE_EASE
import com.macedonga.visor.stage.STAGE_ASPECT
import com.macedonga.visor.stage.StageDebug
import com.macedonga.visor.stage.StageLight
import com.macedonga.visor.stage.nod
import com.macedonga.visor.stage.shake
import com.macedonga.visor.stage.stageSpot
import com.macedonga.visor.ui.BackHandler
import com.macedonga.visor.ui.VisorIcons
import com.macedonga.visor.ui.animationsOff
import com.macedonga.visor.ui.asHeading
import com.macedonga.visor.ui.rememberHaptics
import com.macedonga.visor.ui.stringResource
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.max
import kotlinx.coroutines.delay
import org.jetbrains.compose.resources.StringResource

/** The setup over the shared stage: welcome, access, login, pairing, then the change of owner. */
@Composable
fun OnboardingScreen(
    model: SetupModel,
    host: SetupHost,
    welcome: Boolean,
    login: Boolean,
    address: String? = null,
    onDone: (GlassesTarget) -> Unit,
    onLeave: () -> Unit,
) {
    // Once per model: back from the login page it goes on where it was.
    if (!model.begun) model.begin(welcome, login, address)
    val debugPage by StageDebug.onboardingPage.collectAsStateWithLifecycle()
    LaunchedEffect(debugPage) { debugPage?.let { p -> Page.entries.firstOrNull { it.name == p }?.let(model::go) } }

    val page = model.page
    val stage = LocalStage.current
    val colors = Visor.colors
    val haptics = rememberHaptics()
    val status by model.status.collectAsStateWithLifecycle()
    val band by model.band.collectAsStateWithLifecycle()
    val busy = page == Page.LINKING && status is ProvisionStatus.Running ||
        page == Page.BAND && band == BandPhase.RUNNING
    val done = status as? ProvisionStatus.Done
    // Back does nothing mid-handover, which it would cut half done; once the pair is owned it finishes, as Open does.
    BackHandler {
        when {
            busy -> Unit
            done != null && (page == Page.LINKING || page == Page.BAND || page == Page.SWITCHES) -> {
                model.resetBand()
                model.resetProvision()
                onDone(done.target)
            }
            else -> {
                model.stopBond()
                if (!model.back()) onLeave()
            }
        }
    }

    // The welcome opens on the mark: at launch it is already playing, opened later it plays again from here.
    val withMark = remember { welcome && page == Page.WELCOME }
    val replay = remember { (withMark && !stage.intro.showing).also { if (it) stage.intro.arm() } }
    LaunchedEffect(Unit) { if (replay) stage.intro.play { haptics.tick(0.4f) } }

    val demo = page == Page.PAIRING && !model.linking
    val story = rememberPairingStory(demo)

    val granted = host.asks.count { it.given }
    val failed = page == Page.LINKING && (model.bondFailure != null || status is ProvisionStatus.Failed)
    val closedDemo by remember { derivedStateOf { story.clock.floatValue in Demo.FOLD..Demo.OPEN } }
    val closed = when (page) {
        Page.PAIRING -> closedDemo
        Page.LINKING -> done == null
        else -> false
    }
    StageLight(pageLook(page, granted, host.asks.size, done != null, failed, band, colors))
    LaunchedEffect(Unit) { if (welcome && page == Page.WELCOME) stage.light.dark() }
    LaunchedEffect(done != null) {
        if (done != null) {
            haptics.connected()
            stage.light.flash()
            delay(500)
            stage.pose.nod()
        }
    }
    LaunchedEffect(failed) {
        if (failed) {
            haptics.error()
            stage.light.flicker()
            stage.pose.shake()
        }
    }
    LaunchedEffect(granted) {
        if (granted > 0 && page == Page.ACCESS) {
            haptics.tick(0.6f)
            stage.pose.nod()
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val widthPx = with(density) { maxWidth.toPx() }
        val heightPx = with(density) { maxHeight.toPx() }
        val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
        val topPx = with(density) { top.toPx() }
        val stagePx = widthPx / STAGE_ASPECT
        val placed = page.placement(heightPx, topPx, stagePx)
        val centre by animateFloatAsState(placed.centre, spring(dampingRatio = 0.9f, stiffness = 40f), label = "centre")
        val scale by animateFloatAsState(placed.scale, spring(dampingRatio = 0.9f, stiffness = 40f), label = "scale")
        val liveliness = when (page) {
            Page.PAIRING -> 0.12f
            Page.LINKING -> if (done != null) 1f else 1.3f
            else -> 0.6f
        }
        stageSpot(closed, liveliness) {
            val s = scale * story.zoom.floatValue
            val h = stagePx * max(s, 1f)
            this.top = centre - h / 2
            height = h
            this.scale = s
            pivotX = story.pivot.floatValue
            pivotY = 0.5f
            shift = (h - stagePx) / 2
            alpha = 1f
        }
        if (demo) Marks(story.clock)

        val bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        AnimatedContent(
            targetState = page,
            transitionSpec = {
                (fadeIn(tween(520, delayMillis = 160)) + slideInVertically(tween(620, delayMillis = 160, easing = SETTLE_EASE)) { it / 14 })
                    .togetherWith(fadeOut(tween(200)))
            },
            label = "page",
        ) { shown ->
            val contentTop = with(density) { shown.placement(heightPx, topPx, stagePx).contentTop.toDp() }
            val frame = Modifier.fillMaxSize().padding(top = top, bottom = bottom + 20.dp).padding(horizontal = 24.dp).padding(top = contentTop)
            when (shown) {
                Page.WELCOME -> WelcomePage(welcome, frame, before = { if (withMark) stage.intro.awaitLetGo() }, onBegin = { model.next() }, onRestore = host.onRestore, onDemo = host.onDemo)
                Page.ACCESS -> AccessPage(model, host, frame)
                Page.LOGIN -> LoginPage(model, host, frame)
                Page.PAIRING -> PairingPage(model, host, story.clock, frame)
                Page.LINKING -> LinkingPage(model, host, status, onDone, frame)
                Page.BAND -> host.bandPage?.invoke(frame, onDone)
                Page.SWITCHES -> SwitchesPage(model, host, onDone, frame)
            }
        }
    }
}

private class PairingStory(val clock: MutableFloatState, val zoom: MutableFloatState, val pivot: MutableFloatState)

/** The pairing page's story runs on one clock; elsewhere it rests at 0 and the pair turns home. */
@Composable
private fun rememberPairingStory(demo: Boolean): PairingStory {
    val stage = LocalStage.current
    val clock = remember { mutableFloatStateOf(0f) }
    val zoom = remember { mutableFloatStateOf(1f) }
    val pivot = remember { mutableFloatStateOf(0.5f) }
    val debugTime by StageDebug.demoAt.collectAsStateWithLifecycle()
    LaunchedEffect(demo) { if (demo) clock.floatValue = 0f }
    val demoNow by rememberUpdatedState(demo)
    val debugNow by rememberUpdatedState(debugTime)
    LaunchedEffect(stage) {
        var last = 0L
        val pose = stage.pose
        while (true) {
            // With animations off the story does not play: the pair stands at the step shown, and a tap on a step moves it there.
            val still = animationsOff()
            withFrameNanos { now ->
                val dt = if (last == 0L) 0f else ((now - last) / 1e9f).coerceAtMost(0.05f)
                last = now
                val on = demoNow
                if (on) clock.floatValue = debugNow ?: if (still) Demo.REST[Demo.line(clock.floatValue)] else ((clock.floatValue + dt) % Demo.LOOP)
                val t = clock.floatValue
                val k = if (still) 1f else 1f - exp(-dt / FOLLOW_SECONDS)
                pose.viewYaw += ((if (on) Demo.yaw(t) else 0f) - pose.viewYaw) * k
                pose.viewPitch += ((if (on) Demo.pitch(t) else 0f) - pose.viewPitch) * k
                pose.button = if (on) Demo.button(t) else (pose.button - dt * 4f).coerceAtLeast(0f)
                pose.innerLed = if (on) Demo.led(t) else (pose.innerLed - dt * 4f).coerceAtLeast(0f)
                val slow = if (still) 1f else 1f - exp(-dt / CAMERA_SECONDS)
                zoom.floatValue += ((if (on) Demo.zoom(t) else 1f) - zoom.floatValue) * slow
                val towards = (if (on) Demo.focus(t) else null)?.let { stage.renderer.partOnScreen(it)?.first } ?: 0.5f
                pivot.floatValue += (towards.coerceIn(0.15f, 0.85f) - pivot.floatValue) * slow
                stage.renderer.invalidate()
            }
        }
    }
    DisposableEffect(stage) {
        onDispose {
            stage.pose.viewYaw = 0f
            stage.pose.viewPitch = 0f
            stage.pose.button = 0f
            stage.pose.innerLed = 0f
        }
    }
    return remember { PairingStory(clock, zoom, pivot) }
}

/** The stage light on each page; on the access page it warms as Visor gets what it asks for. */
private fun pageLook(page: Page, granted: Int, asked: Int, done: Boolean, failed: Boolean, band: BandPhase, colors: VisorColors): LightLook = when (page) {
    Page.WELCOME -> lookOf(Mood.CONNECTED, colors)
    Page.ACCESS -> {
        val f = granted / asked.coerceAtLeast(1).toFloat()
        LightLook(lerp(colors.lightCold, colors.lightNeutral, f), lerp(colors.lightCold, colors.lightWarm, f), level = 0.3f + 0.65f * f, spread = 0.8f + 0.2f * f, breathSeconds = 9f, breathDepth = 0.06f)
    }
    Page.LOGIN -> lookOf(Mood.CONNECTED, colors).copy(level = 0.8f)
    Page.PAIRING -> lookOf(Mood.SEARCHING, colors)
    Page.LINKING -> when {
        done -> lookOf(Mood.CONNECTED, colors)
        failed -> lookOf(Mood.FAR, colors)
        else -> lookOf(Mood.SEARCHING, colors).copy(breathSeconds = 2.2f)
    }
    Page.BAND -> when (band) {
        BandPhase.RUNNING -> lookOf(Mood.SEARCHING, colors).copy(breathSeconds = 2.2f)
        BandPhase.FAILED -> lookOf(Mood.FAR, colors)
        else -> lookOf(Mood.CONNECTED, colors)
    }
    Page.SWITCHES -> lookOf(Mood.CONNECTED, colors)
}

/** Where a page wants the pair (the height of its centre on the window, and its size) and where its content starts. */
private class Placement(val centre: Float, val scale: Float, val contentTop: Float)

private fun Page.placement(heightPx: Float, topPx: Float, stagePx: Float): Placement = when (this) {
    Page.WELCOME -> Placement(heightPx * 0.38f, 1.05f, 0f)
    Page.ACCESS -> Placement(topPx + stagePx * 0.2f, 0.5f, stagePx * 0.42f)
    Page.LOGIN -> Placement(topPx + stagePx * 0.36f, 0.78f, stagePx * 0.7f)
    Page.PAIRING -> Placement(topPx + stagePx * 0.4f, 1f, stagePx * 0.8f)
    Page.LINKING -> Placement(heightPx * 0.36f, 1f, 0f)
    Page.BAND -> Placement(heightPx * 0.3f, 0.8f, 0f)
    Page.SWITCHES -> Placement(topPx + stagePx * 0.36f, 0.78f, stagePx * 0.7f)
}

/** The welcome: after [before], the pair comes up out of the dark and opens, then the words. */
@Composable
private fun WelcomePage(firstRun: Boolean, modifier: Modifier, before: suspend () -> Unit, onBegin: () -> Unit, onRestore: (() -> Unit)?, onDemo: (() -> Unit)?) {
    val rise = remember { Animatable(if (firstRun) 0f else 1f) }
    LaunchedEffect(Unit) {
        before()
        delay(1_300)
        rise.animateTo(1f, tween(900, easing = SETTLE_EASE))
    }
    Column(modifier, verticalArrangement = Arrangement.Bottom) {
        Column(Modifier.graphicsLayer { alpha = rise.value; translationY = (1f - rise.value) * 28.dp.toPx() }) {
            Text(stringResource(Res.string.app_name), style = Visor.type.display, color = Visor.colors.textPrimary, modifier = Modifier.asHeading())
            Spacer(Modifier.height(36.dp))
            WidePill(stringResource(Res.string.onboard_begin), onBegin, Modifier.fillMaxWidth())
            if (onRestore != null) {
                Spacer(Modifier.height(12.dp))
                WidePill(stringResource(Res.string.onboard_restore), onRestore, Modifier.fillMaxWidth(), quiet = true)
            }
            if (onDemo != null) {
                Spacer(Modifier.height(12.dp))
                QuietAction(stringResource(Res.string.demo_try), onDemo)
            }
        }
    }
}

/** An answer quieter than a pill: its words alone. */
@Composable
private fun QuietAction(text: String, onClick: () -> Unit) {
    Box(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(50)).clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = Visor.type.body, color = Visor.colors.textSecondary, textAlign = TextAlign.Center)
    }
}

/** What the phone is asked for, one at a time, each with its reason; the light grows as Visor gets what it needs. */
@Composable
private fun AccessPage(model: SetupModel, host: SetupHost, modifier: Modifier) {
    val asks = host.asks
    val given = asks.filter { it.given }.map { it.id }.toSet()
    // What is needed stays first until it is given: nothing works without it. One that follows another comes after it, or not at all.
    val next = asks.firstOrNull { !it.given && (it.needed || it.id !in model.asked) && (it.after == null || it.after in given) }
    fun ask(ask: Ask) {
        model.asked += ask.id
        host.onAsk(ask)
    }

    Column(modifier) {
        Text(stringResource(Res.string.onboard_access_title), style = Visor.type.title, color = Visor.colors.textPrimary, modifier = Modifier.asHeading())
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(top = 20.dp)) {
            for (ask in asks) AccessRow(ask, ask.id == next?.id, onClick = { ask(ask) })
        }
        Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            // "Not now" slides in beside Allow for what can wait, and out again when only Continue is left.
            AnimatedVisibility(
                visible = next != null && !next.needed,
                enter = fadeIn(tween(240)) + expandHorizontally(tween(320, easing = SETTLE_EASE)),
                exit = fadeOut(tween(160)) + shrinkHorizontally(tween(280, easing = SETTLE_EASE)),
            ) {
                Row {
                    WidePill(stringResource(Res.string.onboard_skip), { next?.let { model.asked += it.id } }, quiet = true)
                    Spacer(Modifier.width(12.dp))
                }
            }
            if (next != null) WidePill(stringResource(Res.string.allow), { ask(next) }, Modifier.weight(1f))
            else WidePill(stringResource(Res.string.onboard_continue), { model.next() }, Modifier.weight(1f))
        }
    }
}

@Composable
private fun AccessRow(ask: Ask, current: Boolean, onClick: () -> Unit) {
    val colors = Visor.colors
    val given = ask.given
    val titleColour by animateColorAsState(if (given || current) colors.textPrimary else colors.textSecondary, tween(300), label = "title")
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable(enabled = !given, onClick = onClick).padding(vertical = 13.dp),
        verticalAlignment = Alignment.Top,
    ) {
        val fill by animateFloatAsState(if (given) 1f else 0f, spring(dampingRatio = 0.55f, stiffness = 380f), label = "check")
        Box(
            Modifier.padding(top = 1.dp).size(22.dp)
                .border(1.5.dp, if (current) Color.White else colors.control, CircleShape)
                .graphicsLayer { scaleX = 0.6f + 0.4f * fill; scaleY = scaleX }
                .clip(CircleShape)
                .background(Color.White.copy(alpha = fill)),
            contentAlignment = Alignment.Center,
        ) {
            if (given) Icon(VisorIcons.Check, stringResource(Res.string.access_allowed), Modifier.size(16.dp), tint = Color.Black)
        }
        Column(Modifier.padding(start = 14.dp).weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(ask.title, style = Visor.type.body, color = titleColour)
                if (ask.needed && !given) {
                    Text(stringResource(Res.string.onboard_needed), style = Visor.type.label, color = colors.textTertiary, modifier = Modifier.padding(start = 8.dp))
                }
            }
            AnimatedVisibility(current) {
                Text(ask.why, style = Visor.type.label, color = colors.textSecondary, modifier = Modifier.padding(top = 3.dp))
            }
        }
    }
}

/** The Meta login, on Meta's own page; back here it goes on by itself. */
@Composable
private fun LoginPage(model: SetupModel, host: SetupHost, modifier: Modifier) {
    val onEventLog = host.onEventLog
    val status by model.login.collectAsStateWithLifecycle()
    LaunchedEffect(status, model.loginOpened) {
        if (model.loginOpened && status == LoginState.LOGGED_IN) {
            delay(700)
            model.loginOpened = false
            model.next()
        }
    }
    val open = {
        model.loginOpened = true
        model.beginLogin()
        host.onLogin()
    }
    Column(modifier) {
        Text(stringResource(Res.string.onboard_login_title), style = Visor.type.title, color = Visor.colors.textPrimary, modifier = Modifier.asHeading())
        val line = when (status) {
            LoginState.LOGGED_IN -> stringResource(Res.string.onboard_login_done)
            LoginState.FAILED, LoginState.REFUSED -> stringResource(Res.string.onboard_login_failed)
            LoginState.WORKING, LoginState.LOGGED_OUT -> null
        }
        if (line != null) Text(line, style = Visor.type.body, color = Visor.colors.textPrimary, modifier = Modifier.padding(top = 20.dp))
        // One that Meta's page did not finish comes back logged out, with no reason.
        val unfinished = model.loginOpened && status == LoginState.LOGGED_OUT
        val undone = unfinished || status == LoginState.FAILED || status == LoginState.REFUSED
        // Meta sends an account made with Facebook through a page that refuses Visor (#236). This is the way around it.
        AnimatedVisibility(unfinished) {
            LoginHelp(Res.string.login_facebook_help, stringResource(Res.string.login_accounts_center), ACCOUNTS_CENTER)
        }
        AnimatedVisibility(status == LoginState.REFUSED) { LoginHelp(Res.string.login_first_steps_help, "Meta AI", host.metaAiStore) }
        Spacer(Modifier.weight(1f))
        if (status == LoginState.LOGGED_IN) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                WidePill(stringResource(Res.string.onboard_login_other), {
                    model.logOut()
                    open()
                }, quiet = true)
                Spacer(Modifier.width(12.dp))
                WidePill(stringResource(Res.string.onboard_continue), { model.next() }, Modifier.weight(1f))
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                // A login that failed or came back undone can be read in the log.
                if (onEventLog != null && undone) {
                    WidePill(stringResource(Res.string.onboard_login_log), onEventLog, quiet = true)
                    Spacer(Modifier.width(12.dp))
                }
                WidePill(stringResource(Res.string.onboard_login_button), open, Modifier.weight(1f), busy = status == LoginState.WORKING)
            }
        }
    }
}

/** What to do about a login that did not work, with [place] in it as a link to [url]. */
@Composable
private fun LoginHelp(help: StringResource, place: String, url: String) {
    val words = stringResource(help, place)
    val at = words.indexOf(place)
    val text = buildAnnotatedString {
        append(words)
        if (at >= 0) {
            addLink(LinkAnnotation.Url(url, TextLinkStyles(SpanStyle(color = Visor.colors.textPrimary, textDecoration = TextDecoration.Underline))), at, at + place.length)
        }
    }
    Text(text, style = Visor.type.label, color = Visor.colors.textSecondary, modifier = Modifier.padding(top = 12.dp))
}

private const val ACCOUNTS_CENTER = "https://accountscenter.meta.com/"

/** Pairing mode shown on the pair, then the glasses heard nearby. */
@Composable
private fun PairingPage(model: SetupModel, host: SetupHost, clock: MutableFloatState, modifier: Modifier) {
    DisposableEffect(model) {
        model.watch()
        onDispose { model.stopWatching() }
    }
    val heard by model.heard.collectAsStateWithLifecycle()
    val pairs = remember(heard, model.bonded) {
        val byAddress = heard.associateBy { it.address }
        // First heard first, so rows do not swap under the finger as signal strength moves.
        heard.sortedByDescending { it.pairing } +
            model.bonded.filter { it.address !in byAddress }
    }
    // Chosen while not in pairing mode: asked about first, until they enter it.
    var early by remember { mutableStateOf<String?>(null) }
    var waited by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(HELP_AFTER_MS)
        waited = true
    }
    val line by remember { derivedStateOf { Demo.line(clock.floatValue) } }
    val seconds by remember { derivedStateOf { Demo.secondsLeft(clock.floatValue) } }

    Column(modifier) {
        val linking = model.linking
        Text(stringResource(if (linking) Res.string.onboard_looking else Res.string.onboard_pair_title), style = Visor.type.title, color = Visor.colors.textPrimary, modifier = Modifier.asHeading())
        if (!linking) Column(Modifier.padding(top = 16.dp)) {
            val lines = listOf(Res.string.onboard_pair_fold, Res.string.onboard_pair_hold, Res.string.onboard_pair_blink)
            lines.forEachIndexed { i, text ->
                StepLine(i + 1, stringResource(text), i == line, if (i == 1) seconds else null) { clock.floatValue = Demo.LINE_STARTS[i] }
            }
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(top = 18.dp)) {
            when {
                model.bluetoothOff -> Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(Res.string.onboard_bluetooth_off), style = Visor.type.body, color = Visor.colors.textPrimary, modifier = Modifier.weight(1f))
                    host.turnOnBluetooth?.let { turnOn -> WidePill(stringResource(Res.string.onboard_turn_on), { turnOn(null) }, Modifier.width(140.dp)) }
                }
                pairs.isEmpty() -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Spinner()
                        Text(stringResource(Res.string.onboard_looking), style = Visor.type.body, color = Visor.colors.textSecondary, modifier = Modifier.padding(start = 12.dp))
                    }
                    AnimatedVisibility(waited, enter = fadeIn(tween(600))) {
                        Text(stringResource(Res.string.onboard_not_found), style = Visor.type.label, color = Visor.colors.textTertiary, modifier = Modifier.padding(top = 12.dp))
                    }
                }
                else -> {
                    Text(stringResource(Res.string.onboard_nearby), style = Visor.type.label, color = Visor.colors.textSecondary, modifier = Modifier.asHeading().padding(bottom = 8.dp))
                    Column(Modifier.clip(RoundedCornerShape(CARD_RADIUS)).background(Visor.colors.raised)) {
                        pairs.forEachIndexed { i, pair ->
                            if (i > 0) Hairline()
                            val here = pair.address.uppercase() in model.setUpHere
                            PairRow(pair, here, linking) { if (linking || pair.pairing || pair.bonded || here) model.choose(pair) else early = pair.address }
                        }
                    }
                }
            }
        }
    }
    pairs.firstOrNull { it.address == early && !it.pairing }?.let { pair ->
        ConfirmSheet(
            stringResource(Res.string.onboard_not_pairing), stringResource(Res.string.onboard_not_pairing_body),
            stringResource(Res.string.onboard_try_anyway), onConfirm = { model.choose(pair) }, onDismiss = { early = null },
        )
    }
}

@Composable
private fun StepLine(index: Int, text: String, current: Boolean, seconds: Int?, onClick: () -> Unit) {
    val colors = Visor.colors
    val colour by animateColorAsState(if (current) colors.textPrimary else colors.textTertiary, tween(400), label = "line")
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 6.dp), verticalAlignment = Alignment.Top) {
        Text("$index", style = Visor.type.label, color = colour, modifier = Modifier.width(22.dp).padding(top = 3.dp))
        Text(text, style = Visor.type.body, color = colour, modifier = Modifier.weight(1f))
        if (seconds != null && current) {
            Text(stringResource(Res.string.onboard_pair_seconds, seconds), style = Visor.type.label, color = colors.textPrimary, modifier = Modifier.padding(start = 10.dp, top = 3.dp))
        }
    }
}

@Composable
private fun PairRow(pair: NearbyPair, setUpHere: Boolean, linking: Boolean, onClick: () -> Unit) {
    val colors = Visor.colors
    val ready = pair.pairing && !setUpHere
    val state = when {
        setUpHere -> Res.string.onboard_set_up_here
        pair.pairing -> Res.string.onboard_ready_to_pair
        pair.bonded -> Res.string.onboard_paired_here
        else -> Res.string.onboard_not_pairing
    }
    // Glasses to tell apart need no pairing mode: nothing to say of it, and none of them dimmed.
    val dim = !linking && !pair.pairing && !pair.bonded && !setUpHere
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 14.dp).alpha(if (dim) 0.5f else 1f),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(pair.name, style = Visor.type.body, color = colors.textPrimary)
            if (!linking) Text(stringResource(state), style = Visor.type.label, color = if (ready) colors.textPrimary else colors.textSecondary, modifier = Modifier.padding(top = 2.dp))
        }
        pair.rssi?.let { SignalBars(it) }
        Icon(VisorIcons.Chevron, null, Modifier.padding(start = 10.dp).size(16.dp), tint = colors.textTertiary)
    }
}

/** Three bars for how loud the glasses are heard. */
@Composable
private fun SignalBars(rssi: Int) {
    val level = when {
        rssi > -60 -> 3
        rssi > -75 -> 2
        else -> 1
    }
    val on = Visor.colors.textPrimary
    val off = Visor.colors.control
    Canvas(Modifier.size(16.dp)) {
        val w = size.width / 5
        for (i in 0 until 3) {
            val h = size.height * (0.4f + 0.3f * i)
            drawRoundRect(
                if (i < level) on else off,
                topLeft = Offset(i * 2 * w, size.height - h),
                size = Size(w, h),
                cornerRadius = CornerRadius(w / 2),
            )
        }
    }
}

/** The bond and the change of owner, then the pair opens and nods; or why it stopped. */
@Composable
private fun LinkingPage(model: SetupModel, host: SetupHost, status: ProvisionStatus, onDone: (GlassesTarget) -> Unit, modifier: Modifier) {
    val colors = Visor.colors
    val bondFailure = model.bondFailure
    val done = status as? ProvisionStatus.Done
    val failure = status as? ProvisionStatus.Failed
    val reached = (status as? ProvisionStatus.Running)?.reached.orEmpty()
    val turnOn = host.turnOnBluetooth
    Column(modifier, verticalArrangement = Arrangement.Bottom) {
        when {
            done != null -> {
                Text(stringResource(Res.string.onboard_ready), style = Visor.type.display, color = colors.textPrimary, modifier = Modifier.asHeading())
                Text(
                    stringResource(Res.string.onboard_ready_sub, model.chosen?.name ?: stringResource(Res.string.glasses_default_name)),
                    style = Visor.type.body, color = colors.textSecondary, modifier = Modifier.padding(top = 10.dp),
                )
                Spacer(Modifier.height(32.dp))
                // A Display goes on to its band, which can wait; other glasses are done here.
                LaunchedEffect(done.target) { model.connect(done.target) }
                val display by remember(done.target.serial) { model.display(done.target.serial) }.collectAsStateWithLifecycle(null)
                var waited by remember { mutableStateOf(false) }
                LaunchedEffect(Unit) {
                    delay(MODEL_WAIT_MS)
                    waited = true
                }
                val open = {
                    model.resetProvision()
                    onDone(done.target)
                }
                when {
                    display == true -> Row(verticalAlignment = Alignment.CenterVertically) {
                        WidePill(stringResource(Res.string.onboard_band_later), open, quiet = true)
                        Spacer(Modifier.width(12.dp))
                        WidePill(stringResource(Res.string.onboard_band_next), model::toBand, Modifier.weight(1f))
                    }
                    display == null && !waited -> Row(Modifier.height(52.dp), verticalAlignment = Alignment.CenterVertically) {
                        Spinner()
                        Text(stringResource(Res.string.onboard_band_connecting), style = Visor.type.body, color = colors.textSecondary, modifier = Modifier.padding(start = 12.dp))
                    }
                    model.switches != null -> WidePill(stringResource(Res.string.onboard_continue), { model.go(Page.SWITCHES) }, Modifier.fillMaxWidth())
                    else -> WidePill(stringResource(Res.string.onboard_open), open, Modifier.fillMaxWidth())
                }
            }
            bondFailure != null || failure != null -> {
                Text(stringResource(Res.string.onboard_failed), style = Visor.type.title, color = colors.textPrimary, modifier = Modifier.asHeading())
                val reason = when (bondFailure) {
                    BondProblem.REFUSED -> stringResource(Res.string.onboard_bond_refused)
                    BondProblem.NO_ANSWER -> stringResource(Res.string.onboard_bond_no_answer)
                    BondProblem.BLUETOOTH_OFF -> stringResource(Res.string.onboard_bluetooth_off)
                    BondProblem.UNANSWERED -> stringResource(Res.string.onboard_bond_unanswered)
                    BondProblem.FORGOTTEN -> stringResource(Res.string.forget_phone_text)
                    null -> if (failure?.wrongOwner == true) {
                        stringResource(Res.string.onboard_wrong_owner)
                    } else {
                        failure?.reached?.lastOrNull()?.let { stringResource(Res.string.onboard_stopped_at, stringResource(it.label())) }.orEmpty()
                    }
                }
                if (reason.isNotEmpty()) Text(reason, style = Visor.type.body, color = colors.textSecondary, modifier = Modifier.padding(top = 10.dp))
                Spacer(Modifier.height(32.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    WidePill(stringResource(Res.string.onboard_choose_again), {
                        model.resetProvision()
                        model.back()
                    }, quiet = true)
                    Spacer(Modifier.width(12.dp))
                    when {
                        failure?.wrongOwner == true -> WidePill(stringResource(Res.string.onboard_login_other), model::otherAccount, Modifier.weight(1f))
                        bondFailure == BondProblem.BLUETOOTH_OFF && turnOn != null ->
                            WidePill(stringResource(Res.string.onboard_turn_on), { turnOn { model.link() } }, Modifier.weight(1f))
                        else -> WidePill(stringResource(Res.string.try_again), { model.link() }, Modifier.weight(1f))
                    }
                }
            }
            else -> {
                val bonding = model.bonding || status == ProvisionStatus.Idle
                Text(
                    stringResource(if (bonding) Res.string.onboard_linking_title else Res.string.onboard_owning_title),
                    style = Visor.type.title, color = colors.textPrimary, modifier = Modifier.asHeading(),
                )
                AnimatedContent(
                    targetState = if (bonding) model.confirmWords else reached.lastOrNull()?.label() ?: Res.string.onboard_step_connect,
                    transitionSpec = { fadeIn(tween(300, delayMillis = 120)) togetherWith fadeOut(tween(120)) },
                    label = "step",
                ) { text -> Text(stringResource(text), style = Visor.type.body, color = colors.textSecondary, modifier = Modifier.padding(top = 10.dp)) }
                val progress by animateFloatAsState(if (bonding) 0.04f else (reached.size + 0.5f) / ProvisionStep.entries.size, tween(600, easing = SETTLE_EASE), label = "progress")
                ProgressBar(progress, Modifier.padding(top = 22.dp))
                Text(stringResource(Res.string.onboard_keep_close), style = Visor.type.label, color = colors.textTertiary, modifier = Modifier.padding(top = 14.dp))
            }
        }
    }
}

/** The switches the phone keeps for the pair in its own Settings, and the way to them; they can wait. */
@Composable
private fun SwitchesPage(model: SetupModel, host: SetupHost, onDone: (GlassesTarget) -> Unit, modifier: Modifier) {
    val done = model.status.collectAsStateWithLifecycle().value as? ProvisionStatus.Done
    val open = {
        model.resetProvision()
        done?.let { onDone(it.target) }
        Unit
    }
    Column(modifier) {
        Text(stringResource(Res.string.switches_title), style = Visor.type.title, color = Visor.colors.textPrimary, modifier = Modifier.asHeading())
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(top = 20.dp)) {
            switchSteps(model.switches).forEachIndexed { i, step -> StepLine(i + 1, step, current = true, seconds = null, onClick = {}) }
        }
        Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            host.onPhoneSettings?.let {
                WidePill(stringResource(Res.string.switches_settings), it, quiet = true)
                Spacer(Modifier.width(12.dp))
            }
            WidePill(stringResource(Res.string.onboard_open), open, Modifier.weight(1f))
        }
    }
}

private fun ProvisionStep.label(): StringResource = when (this) {
    ProvisionStep.TOKEN -> Res.string.onboard_step_meta
    ProvisionStep.CONNECT, ProvisionStep.SECURE_LINK, ProvisionStep.IDENTITY, ProvisionStep.SKIP_CHALLENGE -> Res.string.onboard_step_connect
    ProvisionStep.PAIR_REQUEST, ProvisionStep.START_CHANGE_OWNER, ProvisionStep.PAIR, ProvisionStep.FINISH_CHANGE_OWNER -> Res.string.onboard_step_finish
    ProvisionStep.PRESS_BUTTON -> Res.string.onboard_step_press
}

/** The capture button's light and hold ring, and the inner LED, drawn over the pair. */
@Composable
private fun Marks(clock: MutableFloatState) {
    val stage = LocalStage.current
    val cold = Visor.colors.lightCold
    Canvas(Modifier.fillMaxSize()) {
        stage.light.tick.longValue
        val t = clock.floatValue
        val pose = stage.pose
        if (pose.button > 0.01f) stage.renderer.partOnScreen("button")?.let { (fx, fy) ->
            buttonMark(stage.onWindow(fx, fy, size.width), pose.button, t, Demo.ring(t), cold)
        }
        if (pose.innerLed > 0.01f) stage.renderer.partOnScreen("inner_led")?.let { (fx, fy) ->
            val c = stage.onWindow(fx, fy, size.width)
            val l = pose.innerLed
            drawCircle(Brush.radialGradient(listOf(LED_BLUE.copy(alpha = 0.55f * l), LED_BLUE.copy(alpha = 0.18f * l), Color.Transparent), c, 44.dp.toPx()), 44.dp.toPx(), c)
            drawCircle(Color.White.copy(alpha = 0.85f * l), 2.dp.toPx(), c)
        }
    }
}

private fun DrawScope.buttonMark(c: Offset, b: Float, t: Float, ring: Float, cold: Color) {
    drawCircle(Brush.radialGradient(listOf(Color.White.copy(alpha = 0.3f * b), cold.copy(alpha = 0.16f * b), Color.Transparent), c, 64.dp.toPx()), 64.dp.toPx(), c)
    val r = 24.dp.toPx()
    rotate(t * 110f, c) {
        drawCircle(
            Brush.sweepGradient(listOf(Color.Transparent, cold.copy(alpha = 0.1f * b), cold.copy(alpha = 0.9f * b), Color.White.copy(alpha = b), Color.Transparent), c),
            r, c, style = Stroke(1.5.dp.toPx()),
        )
    }
    val arc = 33.dp.toPx()
    drawCircle(Color.White.copy(alpha = 0.12f * b), arc, c, style = Stroke(2.dp.toPx()))
    if (ring > 0f) {
        drawArc(
            Color.White.copy(alpha = b), -90f, 360f * ring, false,
            topLeft = Offset(c.x - arc, c.y - arc), size = Size(arc * 2, arc * 2), style = Stroke(2.dp.toPx(), cap = StrokeCap.Round),
        )
    }
}

/** The pairing page's story, in seconds on one loop. */
private object Demo {
    const val FOLD = 0.8f
    const val TO_BUTTON = 2.2f
    const val HOLD_FROM = 3.6f
    const val HOLD_SECONDS = 5f
    const val HOLD_TO = HOLD_FROM + HOLD_SECONDS
    const val TO_INSIDE = HOLD_TO + 0.2f
    const val BLINK_FROM = TO_INSIDE + 1.4f
    const val TO_FRONT = BLINK_FROM + 5f
    const val OPEN = TO_FRONT + 1.4f
    const val LOOP = OPEN + 1.8f
    val LINE_STARTS = floatArrayOf(0f, TO_BUTTON, TO_INSIDE)
    /** Where each step is shown held still: folded from the front, the button held, the light lit. */
    val REST = floatArrayOf(FOLD + 0.7f, HOLD_FROM + 0.5f, BLINK_FROM + 0.2f)

    // From above, where the folded right arm shows its button; then from behind, where the LED sits by that hinge.
    private const val BUTTON_YAW = 35f
    private const val BUTTON_PITCH = 48f
    private const val INSIDE_YAW = 190f
    private const val INSIDE_PITCH = 56f
    private const val CLOSE_UP = 1.4f
    private const val TURN = 1.3f
    private val EASE = CubicBezierEasing(0.65f, 0f, 0.35f, 1f)

    private fun ramp(t: Float, from: Float, seconds: Float) = EASE.transform(((t - from) / seconds).coerceIn(0f, 1f))

    private fun pose(t: Float, button: Float, inside: Float): Float = when {
        t < TO_INSIDE -> button * ramp(t, TO_BUTTON, TURN)
        t < TO_FRONT -> button + (inside - button) * ramp(t, TO_INSIDE, TURN)
        else -> inside * (1f - ramp(t, TO_FRONT, TURN))
    }

    fun yaw(t: Float) = pose(t, BUTTON_YAW, INSIDE_YAW)
    fun pitch(t: Float) = pose(t, BUTTON_PITCH, INSIDE_PITCH)

    /** The camera moving in on the button and the LED, and back out for the front. */
    fun zoom(t: Float): Float = 1f + (CLOSE_UP - 1f) * when {
        t < TO_FRONT -> ramp(t, TO_BUTTON + 0.4f, 1.6f)
        else -> 1f - ramp(t, TO_FRONT, TURN)
    }

    /** Which part the camera moves in on: the button, then the LED. */
    fun focus(t: Float): String? = when {
        t in TO_BUTTON..TO_INSIDE -> "button"
        t in TO_INSIDE..TO_FRONT -> "inner_led"
        else -> null
    }

    fun button(t: Float): Float = when {
        t < HOLD_FROM - 0.4f -> 0f
        t < HOLD_FROM -> (t - (HOLD_FROM - 0.4f)) / 0.4f
        t < HOLD_TO -> 1f
        t < HOLD_TO + 0.4f -> 1f - (t - HOLD_TO) / 0.4f
        else -> 0f
    }

    fun ring(t: Float) = ((t - HOLD_FROM) / HOLD_SECONDS).coerceIn(0f, 1f)

    /** Blinking blue, about once a second, with soft edges. */
    fun led(t: Float): Float {
        if (t < BLINK_FROM || t > TO_FRONT) return 0f
        val phase = (t - BLINK_FROM) % BLINK_SECONDS / BLINK_SECONDS
        val edge = 0.08f
        return when {
            phase < edge -> phase / edge
            phase < 0.5f -> 1f
            phase < 0.5f + edge -> 1f - (phase - 0.5f) / edge
            else -> 0f
        }
    }

    fun line(t: Float) = when {
        t < TO_BUTTON -> 0
        t < TO_INSIDE -> 1
        else -> 2
    }

    fun secondsLeft(t: Float): Int? = if (t in HOLD_FROM..HOLD_TO) ceil(HOLD_TO - t).toInt().coerceAtLeast(1) else null

    private const val BLINK_SECONDS = 0.9f
}

private val LED_BLUE = Color(0xFF2F6BFF)
/** How closely the pair follows the story's turns: a camera with a little weight. */
private const val FOLLOW_SECONDS = 0.18f
private const val CAMERA_SECONDS = 0.5f
private const val HELP_AFTER_MS = 25_000L

// How long the done page waits for the new pair to say whether it is a Display.
private const val MODEL_WAIT_MS = 20_000L
