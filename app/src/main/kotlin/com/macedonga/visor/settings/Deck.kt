package com.macedonga.visor.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import com.macedonga.visor.R
import com.macedonga.visor.core.connection.GlassesConnection
import com.macedonga.visor.core.media.RecordingLength
import com.macedonga.visor.core.settings.Control
import com.macedonga.visor.core.settings.GlassesSettings
import com.macedonga.visor.features.Feature
import com.macedonga.visor.features.FeatureDetails
import com.macedonga.visor.features.HOLD_KEY
import com.macedonga.visor.home.LastSeen
import com.macedonga.visor.language.VOICE_KEY
import com.macedonga.visor.language.isPhoneVoice
import com.macedonga.visor.language.unavailableLanguageSettings
import com.macedonga.visor.outside.HoldIntent
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.delay

@HiltViewModel
class PageModel @Inject constructor(
    val connection: GlassesConnection,
    val settings: GlassesSettings,
    val pins: Pins,
    val toggles: VisorToggles,
    val lastSeen: LastSeen,
    val hold: HoldIntent,
    val recordingLength: RecordingLength,
) : ViewModel()

/** The shared settings pages over this phone's services, with what only Android has: voices, locales, apps, its own switches. */
@Composable
fun rememberSettingsDeck(model: PageModel = hiltViewModel()): SettingsDeck {
    val context = LocalContext.current
    return remember(model) {
        SettingsDeck(
            glasses = model.connection.state,
            settings = model.settings,
            pins = model.pins,
            seen = model.lastSeen,
            // A phone language speaks with the phone's voice, so its speed is set in Android's text-to-speech settings.
            elsewhere = { key ->
                languageRestriction(key)?.let { why ->
                    Elsewhere(why) { runCatching { context.startActivity(Intent("com.android.settings.TTS_SETTINGS").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }
                }
            },
            phoneOptions = { phoneOptions(it) },
            editor = { spec, value, enabled, write ->
                when (val c = spec.control) {
                    is Control.PhoneList -> PhoneListControl(c, value, enabled, write)
                    else -> CommonEditor(spec, model.settings, value, enabled, write)
                }
            },
            ownOption = OwnOption(
                HOLD_KEY, HoldIntent.CARRIER, HoldIntent.ID,
                label = { stringResource(R.string.hold_to_app) }, detail = { stringResource(R.string.hold_intent) },
                chosen = model.hold.pairs, choose = model.hold::set, more = { HoldIntentRow(model.hold) },
            ),
            otherDetails = { id, onDismiss -> OtherDetails(id, model.toggles, onDismiss) },
            recordingLength = model.recordingLength,
        )
    }
}

/** The broadcast's name, for the app that is to receive it. */
@Composable
private fun HoldIntentRow(hold: HoldIntent) {
    val step by hold.step.collectAsState()
    val clipboard = LocalContext.current.getSystemService(ClipboardManager::class.java)
    var copied by remember { mutableStateOf(false) }
    if (copied) LaunchedEffect(Unit) {
        delay(COPIED_MS)
        copied = false
    }
    Hairline()
    RowFrame(
        stringResource(R.string.hold_intent), onClick = null, sub = HoldIntent.EVENT,
        busy = step?.working == true, problem = step?.problem?.let { stringResource(it) },
    ) {
        ActionPill(
            stringResource(if (copied) R.string.mcp_copied else R.string.meta_ai_copy),
            {
                clipboard.setPrimaryClip(ClipData.newPlainText(HoldIntent.EVENT, HoldIntent.EVENT))
                copied = true
            },
            modifier = Modifier.padding(start = 12.dp), quiet = true,
        )
    }
}

private const val COPIED_MS = 2_000L

@Composable
internal fun languageRestriction(key: String): String? {
    val host = LocalHost.current
    val voice = host.settings.value(VOICE_KEY)
    return when {
        key == "glasses_voice" && isPhoneVoice(voice) -> stringResource(R.string.language_partner_voice)
        key in unavailableLanguageSettings(voice) -> stringResource(R.string.language_partner_speed)
        else -> null
    }
}


/** One of Visor's own switches: lives on the phone, so it works with the glasses away. */
@Composable
fun VisorToggleRow(toggle: VisorToggle, overline: String? = null, sub: String? = null, problem: String? = null) {
    val host = LocalHost.current
    val on by toggle.on.collectAsState()
    val restriction = languageRestriction(toggle.id)
    if (restriction != null) ValueRow(
        stringResource(toggle.label), stringResource(R.string.ai_voice_phone), onClick = null,
        onLongClick = { host.openDetails(Pins.visor(toggle.id)) }, overline = overline, sub = restriction, dim = true,
    ) else ToggleRow(stringResource(toggle.label), on, toggle.set, onLongClick = { host.openDetails(Pins.visor(toggle.id)) }, overline = overline, sub = sub, problem = problem)
}

/** This app always has tiles to pin to. */
val PageHost.pins: PinBook get() = deck.pins!!

/** The details of a feature or of one of Visor's own switches, from a long press. */
@Composable
private fun OtherDetails(id: String, toggles: VisorToggles, onDismiss: () -> Unit) {
    val host = LocalHost.current
    when (val pin = pinOf(id)) {
        is FeaturePin -> Feature.byId(pin.id)?.let { FeatureDetails(it, onDismiss) }
        is TogglePin -> {
            val toggle = toggles.byId(pin.id) ?: return
            val pinned = host.pins.has(id)
            VisorSheet(onDismiss) {
                SheetTitle(stringResource(toggle.label), languageRestriction(toggle.id))
                Row(Modifier.padding(horizontal = SIDE), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    ActionPill(stringResource(if (pinned) R.string.settings_unpin else R.string.settings_pin), { host.pins.toggle(id); onDismiss() }, quiet = true)
                }
            }
        }
        else -> Unit
    }
}
