package com.macedonga.visor.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.macedonga.visor.core.assistant.ModelState
import com.macedonga.visor.core.assistant.OnPhone
import com.macedonga.visor.core.assistant.PhoneModel
import com.macedonga.visor.core.assistant.Provider
import com.macedonga.visor.res.Res
import com.macedonga.visor.res.*
import com.macedonga.visor.ui.VisorIcons
import com.macedonga.visor.ui.byteWords
import com.macedonga.visor.ui.stringResource

/** The models that answer on the phone itself, and whether they stand in for the provider without internet. */
@Composable
fun OnPhonePage(model: AssistantSettings) {
    val phone = model.onPhone
    val states by phone.state.collectAsStateWithLifecycle()
    val config by model.store.config.collectAsStateWithLifecycle()
    var getting by rememberSaveable { mutableStateOf("") }
    var deleting by rememberSaveable { mutableStateOf("") }
    LifecycleResumeEffect(Unit) {
        phone.look()
        onPauseOrDispose { }
    }
    Box(Modifier.fillMaxSize()) {
        SettingsPage(stringResource(Res.string.on_phone_title)) {
            item(key = "models") {
                Rows(
                    if (config.provider != Provider.PHONE && states[config.onPhone] == ModelState.Ready) row {
                        ToggleRow(stringResource(Res.string.on_phone_answer), config.withoutInternet, { on -> model.store.update { it.copy(withoutInternet = on) } })
                    } else null,
                    *phone.models.map { m ->
                        row { ModelRow(m, states[m.id] ?: ModelState.Absent, onGet = { getting = m.id }, onStop = { phone.remove(m) }, onRetry = { phone.get(m, false) }, onDelete = { deleting = m.id }) }
                    }.toTypedArray(),
                )
            }
        }
    }
    phone.models.firstOrNull { it.id == getting }?.let { GetSheet(phone, it) { getting = "" } }
    phone.models.firstOrNull { it.id == deleting }?.let { m ->
        ConfirmSheet(
            stringResource(Res.string.on_phone_delete, m.title), stringResource(Res.string.on_phone_frees, byteWords(m.bytes)),
            stringResource(Res.string.gallery_delete), onConfirm = { phone.remove(m) }, onDismiss = { deleting = "" },
        )
    }
}

@Composable
private fun ModelRow(m: PhoneModel, state: ModelState, onGet: () -> Unit, onStop: () -> Unit, onRetry: () -> Unit, onDelete: () -> Unit) {
    val size = if (m.bytes > 0) byteWords(m.bytes) else null
    val coming = state as? ModelState.Coming
    RowFrame(
        m.title,
        onClick = when (state) {
            ModelState.Absent, is ModelState.Failed -> onGet
            else -> null
        },
        sub = when (state) {
            ModelState.Absent -> size
            is ModelState.Coming -> when {
                state.forWifi -> stringResource(Res.string.on_phone_wifi)
                state.stalled -> stringResource(Res.string.on_phone_network)
                else -> stringResource(Res.string.on_phone_so_far, byteWords(state.done), size.orEmpty())
            }
            ModelState.Checking -> stringResource(Res.string.on_phone_checking)
            ModelState.Ready -> listOfNotNull(stringResource(Res.string.mcp_phase_ready), size).joinToString(" · ")
            ModelState.TurnedOff -> stringResource(Res.string.on_phone_turned_off)
            ModelState.Preparing -> stringResource(Res.string.on_phone_preparing)
            else -> null
        },
        problem = when (state) {
            is ModelState.Failed -> stringResource(if (state.noSpace) Res.string.on_phone_full else Res.string.on_phone_failed, m.title)
            ModelState.Broken -> stringResource(Res.string.on_phone_broken)
            else -> null
        },
        busy = state == ModelState.Checking,
        below = coming?.let { { ProgressBar(it.done.toFloat() / m.bytes, Modifier.fillMaxWidth().padding(top = 10.dp)) } },
    ) {
        when (state) {
            ModelState.Absent -> RoundIcon(VisorIcons.Download, stringResource(Res.string.language_download), onGet)
            is ModelState.Coming -> RoundIcon(VisorIcons.Close, stringResource(Res.string.meta_ai_stop), onStop)
            is ModelState.Failed -> RoundIcon(VisorIcons.Refresh, stringResource(Res.string.on_phone_again), onGet)
            ModelState.Broken -> RoundIcon(VisorIcons.Refresh, stringResource(Res.string.on_phone_again), onRetry)
            else -> Unit
        }
        if (m.bytes > 0 && (state == ModelState.Ready || state == ModelState.Broken)) RoundIcon(VisorIcons.Trash, stringResource(Res.string.gallery_delete), onDelete)
    }
}

/** Asked before a download: whether there is room, and on mobile data whether to wait for Wi-Fi. */
@Composable
private fun GetSheet(phone: OnPhone, m: PhoneModel, onDone: () -> Unit) {
    val lacks = phone.lacks(m)
    if (lacks > 0) {
        VisorSheet(onDone) {
            SheetBody { SheetTitle(stringResource(Res.string.on_phone_full, m.title), stringResource(Res.string.on_phone_needs, byteWords(lacks))) }
            WidePill(stringResource(Res.string.cancel), onDone, Modifier.fillMaxWidth().padding(horizontal = SIDE), quiet = true)
        }
        return
    }
    if (phone.metered) MobileDataSheet(m.title, m.bytes, { phone.get(m, it) }, onDone)
    else ConfirmSheet(stringResource(Res.string.on_phone_get, m.title), byteWords(m.bytes), stringResource(Res.string.language_download), onConfirm = { phone.get(m, false) }, onDismiss = onDone)
}

/** Asked before [name] is downloaded on mobile data: now, or once there is Wi-Fi. [onGet] hears whether any network will do. */
@Composable
internal fun MobileDataSheet(name: String, bytes: Long, onGet: (Boolean) -> Unit, onDone: () -> Unit) {
    val get = { anyNetwork: Boolean ->
        onDone()
        onGet(anyNetwork)
    }
    VisorSheet(onDone) {
        SheetBody { SheetTitle(stringResource(Res.string.on_phone_get, name), stringResource(Res.string.on_phone_mobile_data, byteWords(bytes))) }
        SheetAnswers(stringResource(Res.string.language_download), { get(true) }, stringResource(Res.string.on_phone_wait), { get(false) })
    }
}

/** What answers without internet, in a word for the settings; null on a phone that can run no model. */
@Composable
fun onPhoneSummary(model: AssistantSettings): String? {
    val states by model.onPhone.state.collectAsStateWithLifecycle()
    val config by model.store.config.collectAsStateWithLifecycle()
    val models = model.onPhone.models.ifEmpty { return null }
    val picked = models.firstOrNull { it.id == config.onPhone && states[it.id] == ModelState.Ready }
    return when {
        picked != null && (config.withoutInternet || config.provider == Provider.PHONE) -> picked.title
        states.values.any { it is ModelState.Coming || it == ModelState.Checking } -> stringResource(Res.string.on_phone_downloading)
        config.provider == Provider.PHONE -> stringResource(Res.string.settings_not_set)
        else -> stringResource(Res.string.on_phone_no_answer)
    }
}
