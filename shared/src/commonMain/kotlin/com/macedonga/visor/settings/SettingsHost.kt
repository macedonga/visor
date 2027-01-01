package com.macedonga.visor.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.macedonga.visor.core.connection.GlassesState
import com.macedonga.visor.core.design.Visor
import com.macedonga.visor.core.design.lookOf
import com.macedonga.visor.core.media.RecordingLength
import com.macedonga.visor.core.session.LinkState
import com.macedonga.visor.core.settings.Control
import com.macedonga.visor.core.settings.SettingsBook
import com.macedonga.visor.core.settings.SettingSpec
import com.macedonga.visor.core.settings.SettingsState
import com.macedonga.visor.core.settings.same
import com.macedonga.visor.home.SeenBook
import com.macedonga.visor.stage.LightPool
import com.macedonga.visor.stage.LocalStage
import com.macedonga.visor.stage.StageHolder
import com.macedonga.visor.stage.StageLight
import com.macedonga.visor.stage.moodAway
import com.macedonga.visor.stage.nod
import com.macedonga.visor.stage.shake
import com.macedonga.visor.ui.Haptics
import com.macedonga.visor.ui.rememberHaptics
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** A setting this phone sets somewhere else: [why] it is not set here, and what a tap on its row opens. */
class Elsewhere(val why: String, val open: () -> Unit)

/** What the settings pages stand on. Each app provides one; what only one phone has comes as a slot. */
class SettingsDeck(
    val glasses: StateFlow<GlassesState>,
    val settings: SettingsBook,
    /** What the pair last said: its model for when its settings are not read yet, its battery for the stage. */
    val seen: SeenBook,
    /** The quick tiles; null where the app has none to pin a setting to. */
    val pins: PinBook? = null,
    /** A setting this phone has no row for. */
    val unshown: (SettingSpec) -> Boolean = { false },
    val elsewhere: @Composable (key: String) -> Elsewhere? = { null },
    /** What a setting the phone fills can take: its locales, or its apps. */
    val phoneOptions: @Composable (Control) -> List<Control.Option> = { emptyList() },
    /** The editor under the row of a rarer encoding: value, enabled, write. */
    val editor: @Composable (SettingSpec, String?, Boolean, (String) -> Unit) -> Unit = { _, _, _, _ -> },
    /** The details of a pin that is not a glasses setting. */
    val otherDetails: @Composable (id: String, onDismiss: () -> Unit) -> Unit = { _, _ -> },
    /** An action of the phone's own that a setting of the glasses can also stand for. */
    val ownOption: OwnOption? = null,
    /** How long a Display recording runs, which the glasses keep in their configuration and not with their settings. */
    val recordingLength: RecordingLength? = null,
)

/**
 * One more choice under [key], which the glasses store as [carrier], a value with another meaning of its own. The phone
 * keeps which of the two is meant: [chosen] for the pairs it is [id].
 */
class OwnOption(
    val key: String,
    val carrier: String,
    val id: String,
    val label: @Composable () -> String,
    val detail: @Composable () -> String,
    val chosen: StateFlow<Set<String>>,
    val choose: (Boolean) -> Unit,
    /** Under the setting's row while it is chosen. */
    val more: @Composable () -> Unit,
)

/** The [OwnOption] of [key] when [value] stands for it in this pair. */
@Composable
fun SettingsDeck.ownChosen(key: String, value: String?): OwnOption? {
    val own = ownOption?.takeIf { it.key == key } ?: return null
    val pairs by own.chosen.collectAsStateWithLifecycle()
    val state by settings.state.collectAsStateWithLifecycle()
    return own.takeIf { value?.trim() == own.carrier && state.pair in pairs }
}

/** [value] of the setting [key] in the phone's language. */
@Composable
fun SettingsDeck.words(key: String, value: String): String = ownChosen(key, value)?.label?.invoke() ?: specOf(settings, key).words(value)

val LocalSettingsDeck = staticCompositionLocalOf<SettingsDeck> { error("no settings deck above this page") }

/** What every settings row reads: the settings, the pair's model, readiness, the page's notice and the details sheet. */
class PageHost(
    val deck: SettingsDeck,
    override val haptics: Haptics,
    val state: SettingsState,
    val product: Int?,
    val ready: Boolean,
    override val notice: PageNotice,
    val engineering: Boolean = false,
    val openDetails: (String) -> Unit,
) : RowHost {
    val settings: SettingsBook get() = deck.settings
}

val LocalHost = staticCompositionLocalOf<PageHost> { error("no settings page above this row") }

/** The frame under every settings screen: rows' host, light, write nods, notice and details; [seeThrough] leaves the canvas out. */
@Composable
fun SettingsHost(seeThrough: Boolean = false, engineering: Boolean = false, content: @Composable BoxScope.() -> Unit) {
    val model = LocalSettingsDeck.current
    val colors = Visor.colors
    val stage = LocalStage.current
    val haptics = rememberHaptics()
    val glasses by model.glasses.collectAsStateWithLifecycle()
    val state by model.settings.state.collectAsStateWithLifecycle()
    val product = rememberProduct(model)
    val ready = glasses.link == LinkState.READY
    ReadSettingsWhenReady(model.settings, ready)
    StageLight(lookOf(moodAway(glasses, live = false, last = stage.mood), colors))
    Nods(model.settings, stage, haptics)

    val notice = remember { PageNotice() }
    var details by remember { mutableStateOf<String?>(null) }
    val host = remember(model, state, product, ready, engineering) {
        PageHost(model, haptics, state, product, ready, notice, engineering) { key ->
            haptics.tick(0.5f)
            details = key
        }
    }
    CompositionLocalProvider(LocalHost provides host, LocalRowHost provides host) {
        Box(if (seeThrough) Modifier.fillMaxSize() else Modifier.fillMaxSize().background(colors.canvas)) {
            content()
            val bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
            NoticePill(notice, Modifier.align(Alignment.BottomCenter).padding(bottom = bottom + 20.dp))
        }
        details?.let { key -> SettingDetails(key, onDismiss = { details = null }) }
    }
}

/** A settings page: back and title in a bar that darkens on scroll, then the rows. */
@Composable
fun SettingsPage(
    title: String,
    light: Float = 0.55f,
    list: LazyListState = rememberLazyListState(),
    actions: @Composable RowScope.() -> Unit = {},
    sheet: @Composable () -> Unit = {},
    engineering: Boolean = false,
    content: LazyListScope.() -> Unit,
) = SettingsHost(engineering = engineering) {
    val stage = LocalStage.current
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
        val bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        val fadePx = with(density) { 160.dp.toPx() }
        val scrolled by remember { derivedStateOf { if (list.firstVisibleItemIndex > 0) 1f else (list.firstVisibleItemScrollOffset / fadePx).coerceIn(0f, 1f) } }

        if (light > 0f) {
            LightPool(
                stage.light, Offset(0.5f, 0.1f), Size(0.6f, 0.3f), Size(0.001f, 0.001f),
                Modifier.fillMaxWidth().height(maxWidth * 0.95f).graphicsLayer { alpha = light * (1f - scrolled * 0.85f) },
            )
        }

        LazyColumn(
            state = list,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = top + BAR, bottom = bottom + 48.dp),
        ) {
            item(key = "page-head") { Spacer(Modifier.height(12.dp)) }
            content()
        }

        BarShade { scrolled }
        TopBar(title, actions = actions)
    }
    sheet()
}

/** The pair nods when a write is kept and shakes its head when one is refused. */
@Composable
private fun Nods(settings: SettingsBook, stage: StageHolder, haptics: Haptics) {
    LaunchedEffect(settings) {
        var before = settings.state.value
        settings.state.collect { now ->
            val settled = before.pending.keys - now.pending.keys - before.quiet
            val refused = now.kept - before.kept - now.quiet
            if (refused.isNotEmpty()) {
                stage.light.flicker()
                haptics.error()
                launch { stage.pose.shake() }
            } else if (settled.any { key -> key !in now.kept && same(settings.catalogue[key]?.kind, now.stored[key] ?: settings.catalogue[key]?.default, before.pending.getValue(key)) }) {
                stage.light.pulse(0.55f)
                haptics.tick(0.35f)
                launch { stage.pose.nod() }
            }
            before = now
        }
    }
}
