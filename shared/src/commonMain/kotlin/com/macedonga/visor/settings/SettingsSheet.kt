package com.macedonga.visor.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.macedonga.visor.core.design.Visor
import com.macedonga.visor.home.StatusPill
import com.macedonga.visor.res.*
import com.macedonga.visor.res.Res
import com.macedonga.visor.stage.Choreography
import com.macedonga.visor.stage.HOME_STRIP_SCALE
import com.macedonga.visor.stage.LocalStage
import com.macedonga.visor.stage.SHEET_RADIUS
import com.macedonga.visor.stage.STAGE_ASPECT
import com.macedonga.visor.stage.closedOf
import com.macedonga.visor.stage.liveliness
import com.macedonga.visor.stage.moodAway
import com.macedonga.visor.stage.sheetShape
import com.macedonga.visor.stage.stageSpot
import com.macedonga.visor.stage.turnsThePair
import com.macedonga.visor.ui.rememberTrailingFold
import com.macedonga.visor.ui.stringResource

/**
 * Settings: the lit pair on the stage, and a sheet with search that folds the stage as it scrolls. [rows] gives the
 * sheet's items for what is searched, and is told when one of them is taken.
 */
@Composable
fun SettingsSheet(
    onGlasses: (() -> Unit)?,
    onChangeOwner: (String?) -> Unit,
    rows: @Composable (query: String, taken: () -> Unit) -> (LazyListScope.() -> Unit),
) = SettingsHost(seeThrough = true) {
    val deck = LocalSettingsDeck.current
    val glasses by deck.glasses.collectAsStateWithLifecycle()
    var query by rememberSaveable { mutableStateOf("") }
    val list = rememberLazyListState()
    val focus = LocalFocusManager.current
    val content = rows(query) { focus.clearFocus() }
    val stage = LocalStage.current
    val host = LocalHost.current
    val colors = Visor.colors
    val mood = moodAway(glasses, live = false, last = stage.mood)
    Choreography(glasses, mood, stage.light, stage.pose, onConnected = host.haptics::connected, onShutter = host.haptics::shutter)

    val density = LocalDensity.current
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val stageHeight = maxWidth / STAGE_ASPECT
        val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
        val bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        val strip = top + BAR + STRIP + STRIP_GAP
        val fullPx = with(density) { stageHeight.toPx() }
        val stripPx = with(density) { strip.toPx() }
        val barPx = with(density) { (top + BAR).toPx() }
        val pairPx = with(density) { STRIP.toPx() }
        val screenPx = with(density) { maxHeight.toPx() }
        val scrollFold by rememberTrailingFold(fullPx - stripPx) {
            if (list.firstVisibleItemIndex == 0) list.firstVisibleItemScrollOffset.toFloat() else fullPx
        }
        fun restHeight() = fullPx - scrollFold * (fullPx - stripPx)
        // Folded, the pair sits in the strip under the bar.
        val spot = stageSpot(closedOf(glasses, mood, stage.lastFolded), liveliness(mood)) {
            folding(fullPx, stripPx, scrollFold, HOME_STRIP_SCALE, barPx + pairPx / 2)
        }
        val sheetTop = remember {
            derivedStateOf {
                list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == "stage" }?.let { (it.offset + it.size).toFloat() } ?: Float.NEGATIVE_INFINITY
            }
        }

        LazyColumn(
            state = list,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val restTop = maxOf(sheetTop.value, restHeight())
                    // Rises from below the screen as the pair arrives, and sinks again as it leaves.
                    translationY = (1f - stage.shown(spot)) * (screenPx - restTop)
                    clip = true
                    shape = sheetShape(restTop, SHEET_RADIUS.toPx())
                }
                .drawBehind { drawRect(colors.surface) },
            contentPadding = PaddingValues(bottom = bottom + 40.dp),
        ) {
            item(key = "stage") { Spacer(Modifier.fillMaxWidth().height(stageHeight)) }
            item(key = "search") {
                SearchField(query, { query = it }, stringResource(Res.string.settings_search), Modifier.padding(horizontal = 16.dp).padding(top = 20.dp, bottom = 18.dp))
            }
            content()
        }

        // Where the stage is: a drag scrolls the sheet or turns the pair, a tap opens the Glasses page.
        Box(
            Modifier
                .fillMaxWidth()
                .layout { measurable, constraints ->
                    val h = restHeight().toInt()
                    val placeable = measurable.measure(constraints.copy(minHeight = h, maxHeight = h))
                    layout(placeable.width, h) { placeable.place(0, 0) }
                }
                .scrollable(list, Orientation.Vertical, reverseDirection = true)
                .turnsThePair { host.haptics.tick(0.35f) }
                .then(
                    if (onGlasses == null) Modifier
                    else Modifier.clickable(
                        interactionSource = remember { MutableInteractionSource() }, indication = null,
                        onClickLabel = stringResource(Res.string.glasses_title), role = Role.Button,
                    ) { onGlasses() },
                ),
        ) {
            val remembered by deck.seen.battery.collectAsStateWithLifecycle()
            StatusPill(
                glasses, mood, remembered, onChangeOwner = onChangeOwner,
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 26.dp).graphicsLayer { alpha = (1f - (scrollFold * 2.5f).coerceIn(0f, 1f)) * stage.shown(spot) },
            )
        }
        TopBar(stringResource(Res.string.settings_title), modifier = Modifier.graphicsLayer { alpha = stage.shown(spot) })
    }
}

/** The strip the stage folds into under the bar, and the pair in it, never smaller than on the home. */
private val STRIP = 148.dp
/** Under the folded pair, before the sheet. */
private val STRIP_GAP = 20.dp
