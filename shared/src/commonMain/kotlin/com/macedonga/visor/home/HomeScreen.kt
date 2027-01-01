package com.macedonga.visor.home

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.macedonga.visor.core.connection.GlassesState
import com.macedonga.visor.core.connection.hasCamera
import com.macedonga.visor.core.connection.isDisplayBuild
import com.macedonga.visor.core.connection.isDisplayProduct
import com.macedonga.visor.core.connection.productId
import com.macedonga.visor.core.design.Mood
import com.macedonga.visor.core.design.Visor
import com.macedonga.visor.core.design.ghostLook
import com.macedonga.visor.core.design.lookOf
import com.macedonga.visor.core.session.LinkState
import com.macedonga.visor.res.*
import com.macedonga.visor.res.Res
import com.macedonga.visor.settings.ActionPill
import com.macedonga.visor.settings.TextSheet
import com.macedonga.visor.stage.Choreography
import com.macedonga.visor.stage.HOME_STRIP
import com.macedonga.visor.stage.HOME_STRIP_SCALE
import com.macedonga.visor.stage.LocalStage
import com.macedonga.visor.stage.SETTLE_EASE
import com.macedonga.visor.stage.SHEET_RADIUS
import com.macedonga.visor.stage.STAGE_ASPECT
import com.macedonga.visor.stage.StageDebug
import com.macedonga.visor.stage.StageLight
import com.macedonga.visor.stage.StagePages
import com.macedonga.visor.stage.closedOf
import com.macedonga.visor.stage.liveliness
import com.macedonga.visor.stage.modelled
import com.macedonga.visor.stage.moodOf
import com.macedonga.visor.stage.sheetShape
import com.macedonga.visor.stage.stageSpot
import com.macedonga.visor.stage.turnsThePair
import com.macedonga.visor.stage.variantsOf
import com.macedonga.visor.ui.rememberHaptics
import com.macedonga.visor.ui.rememberTrailingFold
import com.macedonga.visor.ui.stringResource
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** How long after an import or a Live the glasses count as here while Bluetooth comes back. */
private const val SETTLE_MS = 25_000L

/** The glasses under their light, held at the top while the feed scrolls beneath them and the pair draws back. */
@Composable
fun HomeScreen(
    returning: HomeReturn,
    model: HomeModel,
    host: HomeHost,
    onSetUp: (() -> Unit)?,
    onChangeOwner: (address: String?) -> Unit,
    // The places this phone has; null where it has none yet.
    onMedia: (() -> Unit)?,
    onLive: (() -> Unit)?,
    onMetaAi: (() -> Unit)?,
    onSettings: (() -> Unit)?,
) {
    val state by model.state.collectAsStateWithLifecycle()
    val running by model.running.collectAsStateWithLifecycle()
    val live by model.live.collectAsStateWithLifecycle()
    val captures by model.captures.collectAsStateWithLifecycle()
    val previews by model.previews.collectAsStateWithLifecycle()
    val importing by model.importing.collectAsStateWithLifecycle()
    val problem by model.problem.collectAsStateWithLifecycle()
    val overBluetooth by model.overBluetooth.collectAsStateWithLifecycle()
    val memories by model.moments.collectAsStateWithLifecycle()
    val lastShotAt by model.lastShotAt.collectAsStateWithLifecycle()
    val lastBattery by model.seen.battery.collectAsStateWithLifecycle()
    val firstName by model.firstName.collectAsStateWithLifecycle()
    val lastPosture by model.seen.posture.collectAsStateWithLifecycle()
    val nearby by model.nearby.collectAsStateWithLifecycle()
    val paired by model.paired.collectAsStateWithLifecycle()
    val keyLost by model.keyLost.collectAsStateWithLifecycle()
    // Every pair set up here; the stage shows one at a time and a drag goes to the next.
    val pairs by model.pairs.collectAsStateWithLifecycle()
    val seen by model.seen.seen.collectAsStateWithLifecycle()
    val looks by model.looks.collectAsStateWithLifecycle()
    val pictures by model.pictures.collectAsStateWithLifecycle()
    val peeking by model.peeking.collectAsStateWithLifecycle()
    val current by model.current.collectAsStateWithLifecycle()
    val selectedProduct by model.seen.product.collectAsStateWithLifecycle()
    val band by model.band.collectAsStateWithLifecycle()
    // The page shown: a pair's serial, null for the pair Visor is for, or ADD_PAGE after the last pair.
    var page by remember { mutableStateOf<String?>(null) }
    val adding = page == ADD_PAGE && pairs.isNotEmpty()
    // The dots under the pair: one a pair, and the page for adding one where the phone may set one up.
    val paging = pairs.isNotEmpty() && (onSetUp != null || pairs.size > 1)
    val shownIndex = if (adding) pairs.size else pairs.indexOfFirst { it.serial == (page ?: current) }
    val shown = pairs.getOrNull(shownIndex)
    // A pair that is not the one Visor is for: it shows as last heard from, and can be connected.
    val other = shown != null && current != null && shown.serial != current
    // Away from the pair Visor is for, its Live, Meta AI and settings are not this page's.
    val elsewhere = other || adding
    val shownSeen = shown?.let { seen[it.serial] }
    val lastFacts = (if (elsewhere) shownSeen else current?.let(seen::get))?.facts ?: GlassesFacts()
    var renaming by remember { mutableStateOf<String?>(null) }
    val forced by StageDebug.mood.collectAsStateWithLifecycle()
    val variant by StageDebug.variant.collectAsStateWithLifecycle()
    val haptics = rememberHaptics()
    val stage = LocalStage.current
    // Only the launch gets an entrance: coming back from another screen, the home is simply there as it was.
    val firstVisit = remember { !returning.entered }
    LaunchedEffect(Unit) { returning.entered = true }
    val entrance = rememberEntrance(firstVisit)

    val allowed = host.allowed
    LifecycleResumeEffect(Unit) {
        model.refresh()
        onPauseOrDispose { }
    }
    // The glasses push their battery only when the percentage moves, so the home in view asks for it every minute.
    val ready = state.link == LinkState.READY
    val scope = rememberCoroutineScope()
    LifecycleResumeEffect(ready) {
        val job = if (ready) scope.launch {
            while (true) {
                model.refreshDeviceState()
                delay(REFRESH_MS)
            }
        } else null
        onPauseOrDispose { job?.cancel() }
    }
    // Reach the glasses as soon as there are glasses to reach.
    LaunchedEffect(allowed, paired, running) {
        if (allowed && paired == true && !running && !model.stoppedByUser) model.start()
    }
    // Disconnected by hand: the pill offers Connect.
    val disconnected = allowed && paired == true && !running && model.stoppedByUser

    val fresh by model.fresh.collectAsStateWithLifecycle()
    val imp by model.importView.collectAsStateWithLifecycle()
    var leaving by remember { mutableStateOf(false) }
    val transferring = importing && !imp.finished
    // The waiting page stays while there is something to import; before it goes it slides out of sight.
    val wantsWaiting = transferring || (!importing && fresh.isNotEmpty())
    var hadWaiting by remember { mutableStateOf(wantsWaiting) }
    LaunchedEffect(wantsWaiting) {
        if (hadWaiting && !wantsWaiting) leaving = true
        hadWaiting = wantsWaiting
    }
    // Only the connected pair's page slides the waiting page out; elsewhere it is simply gone.
    LaunchedEffect(elsewhere, leaving) { if (elsewhere && leaving) leaving = false }
    val onImport = { haptics.toggle(); host.gate { model.importAllNew() } }

    // Sticky: the session clears its failure at every retry, so only a ready link clears this.
    var unanswered by remember { mutableStateOf(false) }
    LaunchedEffect(state.link, state.failure) {
        if (state.link == LinkState.READY) unanswered = false
        else if (state.failure != null || state.link == LinkState.LOST) unanswered = true
    }
    // The Live view pauses Bluetooth too; until it is back the glasses are as present as they were on Wi-Fi.
    val backFromLive = remember { returning.fromLive.also { returning.fromLive = false } }
    var liveSettling by remember { mutableStateOf(backFromLive) }
    var wasLive by remember { mutableStateOf(live || backFromLive) }
    LaunchedEffect(live) {
        if (wasLive && !live) {
            liveSettling = true
            withTimeoutOrNull(SETTLE_MS) { model.state.first { it.link == LinkState.READY } }
            liveSettling = false
        }
        wasLive = live
    }
    val mood = forced ?: when {
        paired == false || adding -> Mood.ABSENT
        other -> when {
            peeking == shown?.serial -> Mood.SEARCHING
            shownSeen?.inCase == true -> Mood.IN_CASE
            shownSeen?.folded == true -> Mood.ASLEEP
            else -> Mood.FAR
        }
        transferring -> Mood.IMPORTING
        live && state.link != LinkState.READY -> Mood.RECORDING
        (importing || imp.settling || liveSettling) && state.link != LinkState.READY -> Mood.CONNECTED
        disconnected -> restingMood(lastPosture, nearby)
        // Once a try goes unanswered, the home keeps one word, from how the glasses were when they went quiet.
        state.link != LinkState.READY && state.target != null && unanswered -> restingMood(lastPosture, nearby)
        else -> moodOf(state, live)
    }
    val colors = Visor.colors
    // At launch the light comes up from dark.
    LaunchedEffect(stage) { if (firstVisit) stage.light.dark() }
    StageLight(if (adding) ghostLook(colors) else lookOf(mood, colors))
    val look by model.look.collectAsStateWithLifecycle()
    val shownLook = if (other) shown?.let { looks[it.serial] } else look
    val currentProduct = productId(state.info?.build) ?: selectedProduct
    val shownModelled = modelled(shownLook, if (other) shownSeen?.product else currentProduct)
    val currentModelled = current?.let { modelled(looks[it], currentProduct) } ?: true
    // The model is a Wayfarer: another frame, or a pair not connected, shows as Meta pictures it, once Meta has; a frame
    // with neither, as the light alone.
    val currentPicture = current?.takeIf { !currentModelled }?.let(pictures::get)
    val picture = when {
        other -> shown?.let { pictures[it.serial] }
        !shownModelled -> currentPicture
        else -> null
    }
    SideEffect {
        // The ghost is any new pair: the plain frame, not this pair's.
        stage.pose.variants = variant?.let(::listOf) ?: variantsOf(shownLook.takeIf { !adding })
        stage.picture = picture.takeIf { !adding }
        stage.bare = !adding && picture == null && !shownModelled
    }
    // Other screens show the pair Visor is for; from the add page, a new pair's setup, where the ghost fills in as the model.
    val leavingPicture = rememberUpdatedState(currentPicture.takeIf { !adding })
    val leavingBare = rememberUpdatedState(!adding && currentPicture == null && !currentModelled)
    DisposableEffect(Unit) {
        onDispose {
            stage.picture = leavingPicture.value
            stage.bare = leavingBare.value
        }
    }
    // A pair shown that is not connected gets a quick look at its batteries.
    LaunchedEffect(shown?.serial, other) {
        if (other && shown != null) model.peek(shown.serial)
    }
    DisposableEffect(Unit) { onDispose { model.stopPeek() } }
    // Other screens that show the pair take its mood and hinge from here.
    SideEffect {
        stage.mood = mood
        stage.lastFolded = lastPosture.folded
    }
    Choreography(if (elsewhere) GlassesState() else state, mood, stage.light, stage.pose, haptics::connected, haptics::shutter)

    val list = rememberLazyListState()
    LaunchedEffect(Unit) {
        if (returning.toTop) {
            returning.toTop = false
            list.requestScrollToItem(0)
        }
    }
    val density = LocalDensity.current
    // The pair is the one stage's, under this screen: the home leaves it a hole at the top and says where it goes.
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val stageHeight = maxWidth / STAGE_ASPECT
        val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
        val strip = top + HOME_STRIP
        val fullPx = with(density) { stageHeight.toPx() }
        val stripPx = with(density) { strip.toPx() }
        val topPx = with(density) { top.toPx() }
        val screenPx = with(density) { maxHeight.toPx() }
        // How folded the stage is: it trails the feed and settles after it.
        val fold by rememberTrailingFold(fullPx - stripPx) {
            if (list.firstVisibleItemIndex == 0) list.firstVisibleItemScrollOffset.toFloat() else fullPx
        }
        // Folded, the pair sits small in the middle of the strip, clear of the camera cut-out; at launch it fades in.
        val spot = stageSpot(
            closed = when {
                adding -> false
                elsewhere -> closedOf(GlassesState(), mood, shownSeen?.folded ?: true)
                else -> closedOf(state, mood, lastPosture.folded)
            },
            liveliness = if (adding) GHOST_LIVELINESS else liveliness(mood),
            ghost = adding,
            // The pair in use, as a computer shows it too.
            followed = !adding && !elsewhere,
        ) {
            folding(fullPx, stripPx, fold, HOME_STRIP_SCALE, topPx + (stripPx - topPx) / 2)
            alpha = entranceAlpha(entrance, STAGE_FADE_FROM_MS, STAGE_FADE_MS)
        }
        val bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        val sheetTop = remember {
            derivedStateOf {
                list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == "stage" }?.let { (it.offset + it.size).toFloat() } ?: Float.NEGATIVE_INFINITY
            }
        }
        var factsPx by remember { mutableIntStateOf(0) }
        LazyColumn(
            state = list,
            // The sheet: its rounded top rides on the cards up to the stage, then docks under the stage's edge.
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val restTop = maxOf(sheetTop.value, fullPx - fold * (fullPx - stripPx))
                    // Down while another screen has the pair, coming up as it comes back here.
                    translationY = (1f - stage.shown(spot)) * (screenPx - restTop)
                    clip = true
                    shape = sheetShape(restTop, SHEET_RADIUS.toPx())
                }
                .drawBehind { drawRect(colors.surface) },
            contentPadding = PaddingValues(bottom = bottom + 24.dp),
        ) {
            // The open stage's room as the first item, so the feed moves only with the finger, never with the fold.
            item(key = "stage") { Spacer(Modifier.fillMaxWidth().height(stageHeight)) }
            // At rest the moments and the four numbers fill the screen under the stage; the rest of the feed waits below.
            // The waiting captures are the connected pair's: not on another pair's page.
            val waitingPage: (@Composable (Modifier) -> Unit)? = if (!elsewhere && (wantsWaiting || leaving)) {
                { m ->
                    val waiting = if (importing || leaving) imp.set else fresh
                    WaitingCard(waiting, previews, model.previewPictures, transferring || leaving, if (leaving) 1f else imp.progress, onImport, m, problem, overBluetooth, ready)
                }
            } else null
            item(key = "hero") {
                val here = (ready && state.device != null) || importing
                val lastCapture = if (elsewhere) null else listOfNotNull(lastShotAt, captures.mapNotNull { it.takenAtMillis }.maxOrNull()).maxOrNull()
                val pages = memories.isNotEmpty() || waitingPage != null
                // Known once the numbers were shown: the moments keep their height as the numbers go, on the page for adding a pair.
                val room = maxHeight - stageHeight
                val momentsHeight = if (factsPx > 0) (room - with(density) { factsPx.toDp() } - FOOT).coerceAtLeast(0.dp) else null
                // With no moments yet, the first waiting page grows the block to the screen; the last one going shrinks it back.
                Column(
                    Modifier
                        .fillMaxWidth()
                        .animateContentSize(spring(dampingRatio = 0.9f, stiffness = 220f))
                        .then(if (pages && momentsHeight == null) Modifier.height(room) else Modifier),
                ) {
                    AnimatedVisibility(
                        visible = pages,
                        modifier = if (momentsHeight == null) Modifier.weight(1f, fill = false) else Modifier,
                        enter = fadeIn(tween(420, delayMillis = 120)) + expandVertically(spring(dampingRatio = 0.9f, stiffness = 220f)),
                        exit = fadeOut(tween(200)) + shrinkVertically(spring(dampingRatio = 0.9f, stiffness = 220f)),
                    ) {
                        Memories(
                            memories, model.shotPictures, model::dayWords, onMedia,
                            (if (momentsHeight == null) Modifier.fillMaxSize() else Modifier.fillMaxWidth().height(momentsHeight)).padding(top = GAP).appear(entrance, 1), waitingPage,
                            waitingCount = if (elsewhere) 0 else fresh.size, leaving = leaving && !elsewhere, onLeft = { leaving = false },
                        )
                    }
                    // Nothing to describe with no pair set up, or on the page for adding one.
                    AnimatedVisibility(
                        visible = paired != false && !adding,
                        enter = fadeIn(tween(220)) + expandVertically(spring(dampingRatio = 0.9f, stiffness = 220f)),
                        exit = fadeOut(tween(160)) + shrinkVertically(spring(dampingRatio = 0.9f, stiffness = 220f)),
                    ) {
                        Facts(lastFacts, live = here && !elsewhere, lastCapture = lastCapture, modifier = Modifier.onSizeChanged { factsPx = it.height }.padding(top = GAP).appear(entrance, 2))
                    }
                    Spacer(Modifier.height(FOOT))
                }
            }
            // The tool cards: captions and translation for every pair, the rest for a Display, known by its build
            // while connected and by what it last said while away.
            val shelf = host.shelf
            if (shelf != null && !elsewhere) {
                val display = isDisplayBuild(state.info?.build) || isDisplayProduct(selectedProduct)
                item(key = "display") { shelf(Modifier.padding(top = 4.dp, bottom = 8.dp).appear(entrance, 4), display) }
            }
            item(key = "places") {
                val camera = elsewhere || hasCamera(productId(state.info?.build) ?: selectedProduct)
                Places(onMedia, onLive, onMetaAi, onSettings, Modifier.appear(entrance, 5), forThisPair = !elsewhere, camera = camera)
            }
        }


        // Where the stage is: the feed's room above the sheet, where a drag scrolls the feed or turns the pair.
        Box(
            Modifier
                .fillMaxWidth()
                .layout { measurable, constraints ->
                    val h = (fullPx - fold * (fullPx - stripPx)).toInt()
                    val placeable = measurable.measure(constraints.copy(minHeight = h, maxHeight = h))
                    layout(placeable.width, h) { placeable.place(0, 0) }
                }
                .scrollable(list, Orientation.Vertical, reverseDirection = true)
                .turnsThePair(
                    // The pairs, then the page for adding one.
                    pages = if (pairs.isNotEmpty() && shownIndex >= 0) StagePages(
                        can = { d -> shownIndex + d in 0..(if (onSetUp != null) pairs.size else pairs.lastIndex) },
                        go = { d -> page = pairs.getOrNull(shownIndex + d)?.serial ?: ADD_PAGE },
                    ) else null,
                ) { haptics.tick(0.35f) },
        ) {
            val fade = Modifier.graphicsLayer { alpha = (1f - (fold * 2.5f).coerceIn(0f, 1f)) * stage.shown(spot) }
            // Above the pair, these two lines grow no further than 1.3 times, or they run into it.
            CompositionLocalProvider(LocalDensity provides Density(density.density, density.fontScale.coerceAtMost(1.3f))) {
                Column(Modifier.align(Alignment.TopStart).statusBarsPadding().padding(horizontal = 24.dp, vertical = 12.dp).then(fade).appear(entrance, 0)) {
                    Greeting(firstName)
                    // Which pair this is; a tap names it.
                    if (shown != null) {
                        PairName(pairName(shownSeen, looks[shown.serial]), if (model.naming) ({ renaming = shown.serial }) else null, Modifier.padding(top = 2.dp))
                    }
                }
            }
            Column(
                Modifier.align(Alignment.BottomCenter).padding(bottom = if (paging) 0.dp else 26.dp).then(fade).appear(entrance, 0),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // Paging, the old page's capsule gives way to the new one from the side the swipe came from.
                AnimatedContent(
                    targetState = if (adding) ADD_PAGE else shown?.serial,
                    transitionSpec = {
                        val order = { key: String? -> if (key == ADD_PAGE) pairs.size else pairs.indexOfFirst { it.serial == key } }
                        val step = if (order(targetState) >= order(initialState)) 1 else -1
                        (fadeIn(tween(260, delayMillis = 60)) + slideInHorizontally(tween(340, easing = SETTLE_EASE)) { step * it / 4 })
                            .togetherWith(fadeOut(tween(140)) + slideOutHorizontally(tween(220, easing = SETTLE_EASE)) { -step * it / 4 })
                            .using(SizeTransform(clip = false))
                    },
                    contentAlignment = Alignment.BottomCenter,
                    label = "pair page",
                ) { key ->
                    val pair = pairs.firstOrNull { it.serial == key }
                    when {
                        key == ADD_PAGE && pairs.isNotEmpty() && onSetUp != null -> ActionPill(stringResource(Res.string.glasses_set_up_new), onSetUp)
                        pair != null && current != null && pair.serial != current -> OtherPairPill(
                            if (pair.serial == shown?.serial) mood else Mood.FAR, seen[pair.serial], peeking = peeking == pair.serial,
                            onConnect = if (live || importing) null else ({
                                haptics.toggle()
                                model.connect(pair.serial)
                            }),
                        )
                        disconnected -> OffPill({
                            haptics.toggle()
                            model.start()
                        })
                        else -> StatusPill(
                            state, mood, lastBattery, paired = paired, keyLost = keyLost, allowed = allowed,
                            onAllow = host.onAllow, onSetUp = onSetUp ?: {}, onChangeOwner = onChangeOwner,
                            band = state.device?.bandBattery ?: band?.percent,
                            bandCharging = state.device?.bandCharging ?: (band?.charging == true),
                            metaAi = host.metaAi, onRemoveMetaAi = host.onRemoveMetaAi,
                        )
                    }
                }
                if (paging) {
                    val names = pairs.map { pairName(seen[it.serial], looks[it.serial]) }
                    PairPager(names, shownIndex, onGo = { i -> page = pairs.getOrNull(i)?.serial ?: ADD_PAGE }, adding = onSetUp != null)
                }
            }
            renaming?.let { serial ->
                TextSheet(
                    stringResource(Res.string.glasses_name), seen[serial]?.name.orEmpty(),
                    onSave = { model.seen.rename(serial, it.trim()) },
                    onDismiss = { renaming = null },
                    hint = pairName(null, looks[serial]),
                    valid = { it.isNotBlank() },
                    filter = { it.take(PAIR_NAME_MAX) },
                )
            }
        }
    }
}

private const val STAGE_FADE_FROM_MS = 60f
private const val STAGE_FADE_MS = 900f
/** Space between blocks on the sheet. */
private val GAP = 16.dp
/** The air under the four numbers when they close the screen. */
private val FOOT = 20.dp
private const val REFRESH_MS = 60_000L

/** The home's page after the last pair, for setting up another. */
private const val ADD_PAGE = "+"
// The ghost on the add page sways more than a pair at rest.
private const val GHOST_LIVELINESS = 1f
