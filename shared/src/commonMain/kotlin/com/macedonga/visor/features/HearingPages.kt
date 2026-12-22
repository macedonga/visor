package com.macedonga.visor.features

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.macedonga.visor.core.assistant.CorrectionTone
import com.macedonga.visor.core.assistant.FocusStyle
import com.macedonga.visor.core.assistant.HearingMode
import com.macedonga.visor.core.assistant.HearingRun
import com.macedonga.visor.core.assistant.HearingState
import com.macedonga.visor.core.design.Visor
import com.macedonga.visor.core.settings.SettingsState
import com.macedonga.visor.res.*
import com.macedonga.visor.res.Res
import com.macedonga.visor.settings.ActionPill
import com.macedonga.visor.settings.Card
import com.macedonga.visor.settings.LocalHost
import com.macedonga.visor.settings.Spinner
import com.macedonga.visor.ui.asHeading
import com.macedonga.visor.ui.stringResource
import kotlinx.coroutines.flow.StateFlow
import org.jetbrains.compose.resources.StringResource

/** Where a feature stands, from what the glasses last said. */
enum class Standing {
    /** Visor has not read the glasses' configuration yet, so it cannot tell. */
    UNKNOWN,
    OFF,

    /** Some of its switches are on, not all. */
    PARTLY,

    /** Being written. */
    SENDING,

    /** Sent; the glasses' configuration is being read to see whether they kept it. */
    CHECKING,

    /** Sent, with no reading since to say whether it landed. */
    UNCONFIRMED,

    /** The glasses kept their old values. */
    REFUSED,
    ON,

    /** The glasses hold no configuration Visor can read, so this switch is not theirs to change. */
    UNAVAILABLE,
}

/** The hearing features with a page of their own. */
enum class HearingPage { FOCUS, CORRECTION }

/** Where the two stand with the switches that allow them, and whether those are being read or written. */
data class HearingAllow(
    val focus: Standing = Standing.UNKNOWN,
    val correction: Standing = Standing.UNKNOWN,
    val busy: Boolean = false,
    /** The phone holds the glasses' configuration, which Meta's switches need. */
    val configRead: Boolean = false,
    /** The pages this phone holds a switch for, to take the allowing back. */
    val held: Set<HearingPage> = HearingPage.entries.toSet(),
)

/** What the hearing pages ask of the phone. */
interface HearingModel {
    val allow: StateFlow<HearingAllow>
    val hearing: StateFlow<HearingState>

    /** Conversation focus's style and how much louder the voice is, as last chosen here. */
    val focus: StateFlow<Pair<FocusStyle, Int>>

    /** Whether putting the glasses on starts conversation focus. */
    val focusOnWear: StateFlow<Boolean>

    /** Whether a hearing test made hearing correction's profile. */
    val tested: StateFlow<Boolean>

    /** Read again where the two stand. */
    fun check()

    /** Turn the switches that allow [page] on or off. */
    fun setAllowed(page: HearingPage, on: Boolean)
    fun startFocus()

    /** Choose the style and volume; the glasses take them at once, or keep them for the next start. */
    fun tuneFocus(style: FocusStyle, volume: Int)
    fun setFocusOnWear(on: Boolean)

    /** Whether tap and hold on the touchpad starts conversation focus. */
    fun holdStartsFocus(s: SettingsState): Boolean
    fun setHoldStartsFocus(on: Boolean)
    fun startCorrection()
    fun tuneCorrection(tone: CorrectionTone)
    fun stop()
    fun resume()
}

/** The touchpad's tap and hold setting. */
const val HOLD_KEY = "tap_and_hold_mapping"

/** [page]'s run: the hearing app runs one mode at a time. */
fun HearingState.runFor(page: HearingPage): HearingRun {
    val modes = if (page == HearingPage.FOCUS) setOf(HearingMode.FOCUS, HearingMode.UNSET) else setOf(HearingMode.CORRECTION, HearingMode.CORRECTION_NARROW)
    return if (mode in modes) run else HearingRun.OFF
}

fun signed(n: Int) = if (n > 0) "+$n" else "$n"

/** The feature's icon on a rounded tile, which lights up white while the feature is on. */
@Composable
fun FeatureTile(icon: ImageVector, lit: Boolean, size: Int = 40) {
    val back by animateColorAsState(if (lit) Color.White else Visor.colors.control, tween(240), label = "tile")
    val ink by animateColorAsState(if (lit) Color.Black else Visor.colors.textPrimary, tween(240), label = "ink")
    Box(
        Modifier.size(size.dp).clip(RoundedCornerShape((size * 0.3f).dp)).background(back),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, null, Modifier.size((size / 2).dp), tint = ink)
    }
}

/** A hearing feature's status card: its tile, where it stands, and the one pill that changes it, or a spinner while [busy]. */
@Composable
internal fun NowCard(
    icon: ImageVector,
    lit: Boolean,
    title: String,
    sub: String?,
    warn: Boolean,
    action: StringResource,
    quiet: Boolean = false,
    busy: Boolean = false,
    onAction: () -> Unit,
) {
    val host = LocalHost.current
    val connectFirst = stringResource(Res.string.settings_locked)
    Card {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            FeatureTile(icon, lit = lit, size = 52)
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, style = Visor.type.heading, color = Visor.colors.textPrimary, modifier = Modifier.asHeading())
                if (sub != null) Text(sub, style = Visor.type.label, color = if (warn) Visor.colors.signal else Visor.colors.textSecondary)
            }
            if (busy) {
                Spinner(Modifier.padding(start = 12.dp))
            } else {
                Spacer(Modifier.width(12.dp))
                ActionPill(
                    stringResource(action),
                    {
                        if (!host.ready) {
                            host.notice.show(connectFirst)
                        } else {
                            host.haptics.toggle()
                            onAction()
                        }
                    },
                    Modifier.minimumInteractiveComponentSize(),
                    quiet = quiet,
                )
            }
        }
    }
}
