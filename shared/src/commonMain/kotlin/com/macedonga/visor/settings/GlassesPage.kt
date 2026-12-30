package com.macedonga.visor.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.macedonga.visor.core.connection.GlassesLink
import com.macedonga.visor.core.connection.GlassesState
import com.macedonga.visor.core.connection.parseBuild
import com.macedonga.visor.core.design.Visor
import com.macedonga.visor.core.session.LinkState
import com.macedonga.visor.home.PAIR_NAME_KEY
import com.macedonga.visor.home.PAIR_NAME_MAX
import com.macedonga.visor.home.SeenBook
import com.macedonga.visor.home.levelPercent
import com.macedonga.visor.home.pairName
import com.macedonga.visor.pairs.KnownPair
import com.macedonga.visor.pairs.LENS_WORDS
import com.macedonga.visor.pairs.LookBook
import com.macedonga.visor.pairs.LookProblem
import com.macedonga.visor.res.*
import com.macedonga.visor.res.Res
import com.macedonga.visor.ui.VisorIcons
import com.macedonga.visor.ui.byteWords
import com.macedonga.visor.ui.stringResource
import kotlinx.coroutines.flow.StateFlow
import org.jetbrains.compose.resources.StringResource

/** Whether this phone is logged in to Meta. */
enum class MetaAccount { OUT, WORKING, IN }

/** What the Glasses page asks of the phone. */
interface GlassesModel {
    val state: StateFlow<GlassesState>

    /** Visor is keeping the link to the glasses. */
    val running: StateFlow<Boolean>

    /** The pairs set up on this phone. */
    val pairs: StateFlow<List<KnownPair>>
    val seen: SeenBook
    val looks: LookBook
    val account: StateFlow<MetaAccount>

    /** The link is the LE one, not RFCOMM. */
    val overLe: StateFlow<Boolean>

    /** The page is in front again. */
    fun refresh()

    /** Keep the link to the pair Visor is for, or to [pair] in its place. */
    fun connect(pair: KnownPair? = null)
    fun disconnect()

    /** Drop [serial]'s key and what it last said, [then] go on. */
    fun forget(serial: String, then: () -> Unit)
    fun logOut()
}

/**
 * The glasses themselves: how charged, what they are, how they are linked, whose they are. [onPhoneSettings] where the
 * phone keeps a bond of its own in its Settings. Without [onLogin] and [onChangeOwner] the account is not shown, and
 * without [onSetUp] neither is setting up or forgetting.
 */
@Composable
fun GlassesPage(model: GlassesModel, onLogin: (() -> Unit)?, onChangeOwner: ((String?) -> Unit)?, onSetUp: (() -> Unit)?, onPhoneSettings: (() -> Unit)? = null, onWebLogin: (() -> Unit)? = null) {
    val back = LocalBack.current
    val glasses by model.state.collectAsStateWithLifecycle()
    val running by model.running.collectAsStateWithLifecycle()
    val pairs by model.pairs.collectAsStateWithLifecycle()
    val seen by model.seen.seen.collectAsStateWithLifecycle()
    val looks by model.looks.all.collectAsStateWithLifecycle()
    val login by model.account.collectAsStateWithLifecycle()
    val le by model.overLe.collectAsStateWithLifecycle()
    LifecycleResumeEffect(Unit) {
        model.refresh()
        onPauseOrDispose { }
    }
    val state by LocalSettingsDeck.current.settings.state.collectAsStateWithLifecycle()
    val look by model.looks.look.collectAsStateWithLifecycle()
    val lookAsking by model.looks.asking.collectAsStateWithLifecycle()
    val lookProblem by model.looks.problem.collectAsStateWithLifecycle()
    val ready = glasses.link == LinkState.READY
    val searching = running && !ready && glasses.link != LinkState.DISCONNECTED && glasses.link != LinkState.LOST
    val device = glasses.device
    val info = glasses.info
    val serial = glasses.target?.serial ?: info?.serial
    val name = pairName(serial?.let { seen[it] }, look)
    var renaming by remember { mutableStateOf(false) }
    var pickingLens by remember { mutableStateOf(false) }
    var forgetting by remember { mutableStateOf(false) }
    // The phone keeps a bond of its own with a pair just forgotten, which only its Settings end.
    var bondLeft by remember { mutableStateOf(false) }

    SettingsPage(
        name, light = 0.6f,
        sheet = {
            if (pickingLens && serial != null) {
                val chosen = remember { model.looks.lensChoice(serial) ?: "" }
                ChoiceSheet(
                    stringResource(Res.string.glasses_lenses),
                    listOf(Triple("", stringResource(Res.string.glasses_lens_meta), null)) +
                        LENS_WORDS.map { (code, name) -> Triple(code, stringResource(name), null) },
                    chosen,
                    onPick = { model.looks.setLens(serial, it.ifEmpty { null }) },
                    onDismiss = { pickingLens = false },
                )
            }
            if (renaming) {
                TextSheet(
                    stringResource(Res.string.glasses_name), serial?.let { seen[it]?.name }.orEmpty(),
                    onSave = { serial?.let { s -> model.seen.rename(s, it.trim()) } },
                    onDismiss = { renaming = false },
                    hint = pairName(null, look),
                    valid = { it.isNotBlank() },
                    filter = { it.take(PAIR_NAME_MAX) },
                )
            }
            if (forgetting && serial != null) {
                ConfirmSheet(
                    stringResource(Res.string.glasses_forget_title), stringResource(Res.string.glasses_forget_text), stringResource(Res.string.glasses_forget),
                    onConfirm = { if (onPhoneSettings != null) model.forget(serial) { bondLeft = true } else model.forget(serial, back) },
                    onDismiss = { forgetting = false },
                )
            }
            if (bondLeft && onPhoneSettings != null) {
                ConfirmSheet(
                    stringResource(Res.string.forget_phone_title), stringResource(Res.string.forget_phone_text), stringResource(Res.string.switches_settings),
                    onConfirm = onPhoneSettings,
                    onDismiss = {
                        bondLeft = false
                        back()
                    },
                    dismiss = stringResource(Res.string.done),
                )
            }
        },
    ) {
        item(key = "power") {
            FlowRow(
                Modifier.fillMaxWidth().padding(horizontal = SIDE).padding(bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(36.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                // Away, the last reading the home kept, dimmed.
                val last by model.seen.battery.collectAsStateWithLifecycle()
                val glassesNow = device?.battery?.percent?.toInt()
                val caseNow = device?.case?.levelPercent()
                Readout(
                    stringResource(Res.string.glasses_battery),
                    (glassesNow ?: last?.glasses)?.let { "$it%" },
                    device?.battery?.charging == true, fresh = glassesNow != null,
                    critical = glassesNow != null && glassesNow <= 10 && device.battery?.charging != true,
                )
                (caseNow ?: last?.case)?.let { case ->
                    Readout(
                        stringResource(Res.string.glasses_case_label), "$case%",
                        device?.case?.charging == true, fresh = caseNow != null,
                    )
                }
            }
        }
        item(key = "identity") {
            val heat = device?.thermal?.let { heatWords(it.health, it.throttling) }
            Column {
                SectionLabel(stringResource(Res.string.glasses_section_these))
                Rows(
                    {
                        ValueRow(
                            stringResource(Res.string.glasses_name), name, onClick = { renaming = true }, locked = !ready,
                            busy = PAIR_NAME_KEY in state.pending && PAIR_NAME_KEY !in state.quiet,
                            problem = if (PAIR_NAME_KEY in state.kept && PAIR_NAME_KEY !in state.quiet) stringResource(Res.string.settings_kept) else null,
                        )
                    },
                    // As Meta's records have them; nothing on the glasses says.
                    {
                        RowFrame(
                            stringResource(Res.string.glasses_frame), onClick = null,
                            value = look?.let { it.styleName ?: it.style } ?: if (lookAsking) null else stringResource(Res.string.settings_unknown),
                            busy = lookAsking,
                        ) {
                            if (look == null && !lookAsking && lookProblem == LookProblem.FAILED) {
                                ActionPill(stringResource(Res.string.try_again), model.looks::retry, quiet = true, modifier = Modifier.padding(start = 12.dp))
                            }
                        }
                    },
                    look?.let { l -> l.colorName ?: l.color }?.let { v -> @Composable { ValueRow(stringResource(Res.string.glasses_color), v, onClick = null) } },
                    // Meta knows the lenses the pair was made with; the person may have others put in.
                    look?.let { l -> l.lensName ?: l.lens }?.let { v ->
                        @Composable { ValueRow(stringResource(Res.string.glasses_lenses), v, onClick = serial?.let { { pickingLens = true } }) }
                    },
                    {
                        ValueRow(
                            stringResource(Res.string.glasses_firmware), info?.build?.let(::firmwareWords) ?: stringResource(Res.string.settings_unknown),
                            onClick = null,
                        )
                    },
                    { ValueRow(stringResource(Res.string.glasses_serial), serial ?: stringResource(Res.string.settings_unknown), onClick = null) },
                    heat?.let { v -> @Composable { ValueRow(stringResource(Res.string.glasses_heat), v, onClick = null) } },
                    device?.storage?.let { s -> @Composable { ValueRow(stringResource(Res.string.glasses_storage), stringResource(Res.string.glasses_storage_free, byteWords(s.freeMb * MIB), byteWords(s.totalMb * MIB)), onClick = null) } },
                )
            }
        }
        item(key = "link") {
            Column {
                SectionLabel(stringResource(Res.string.glasses_section_link))
                Rows(
                    {
                        RowFrame(
                            stringResource(
                                when {
                                    ready && glasses.target?.link is GlassesLink.Wifi -> Res.string.glasses_link_wifi
                                    ready -> if (le) Res.string.glasses_link_le else Res.string.glasses_link_rfcomm
                                    searching -> Res.string.glasses_searching
                                    else -> Res.string.glasses_link_off
                                },
                            ),
                            onClick = null,
                            busy = searching,
                        ) {
                            if (running) {
                                ActionPill(stringResource(Res.string.glasses_disconnect), model::disconnect, quiet = true, modifier = Modifier.padding(start = 12.dp))
                            } else if (serial != null) {
                                ActionPill(stringResource(Res.string.glasses_connect), { model.connect() }, modifier = Modifier.padding(start = 12.dp))
                            }
                        }
                    },
                    *pairs.filter { it.serial != serial && !it.demo }.map { b ->
                        @Composable {
                            val other = seen[b.serial]
                            RowFrame(
                                pairName(other, looks[b.serial]), onClick = null,
                                sub = other?.glasses?.let { g -> other.case?.let { c -> stringResource(Res.string.glasses_other_batteries, g, c) } ?: "$g%" },
                            ) {
                                ActionPill(stringResource(Res.string.glasses_connect), { model.connect(b) }, quiet = true, modifier = Modifier.padding(start = 12.dp))
                            }
                        }
                    }.toTypedArray(),
                )
            }
        }
        if (onLogin != null && onChangeOwner != null) item(key = "account") {
            Column {
                SectionLabel(stringResource(Res.string.glasses_section_account))
                Rows(
                    {
                        RowFrame(
                            stringResource(if (login == MetaAccount.IN) Res.string.glasses_logged_in else Res.string.glasses_logged_out),
                            onClick = null, busy = login == MetaAccount.WORKING,
                        ) {
                            if (login == MetaAccount.IN) {
                                ActionPill(stringResource(Res.string.glasses_log_out), model::logOut, quiet = true, modifier = Modifier.padding(start = 12.dp))
                            } else {
                                ActionPill(
                                    stringResource(Res.string.onboard_login_button), onLogin,
                                    modifier = Modifier.padding(start = 12.dp), enabled = login != MetaAccount.WORKING,
                                )
                            }
                        }
                    },
                    if (onWebLogin != null && login == MetaAccount.OUT) {
                        { ValueRow(stringResource(Res.string.web_login), null, onClick = onWebLogin) }
                    } else null,
                    { ValueRow(stringResource(Res.string.glasses_change_owner), null, onClick = { onChangeOwner((glasses.target?.link as? GlassesLink.Bluetooth)?.address) }) },
                )
            }
        }
        if (onSetUp != null) item(key = "setup") {
            Column {
                SectionLabel(stringResource(Res.string.glasses_section_setup))
                Rows(
                    {
                        ValueRow(
                            stringResource(if (serial == null && pairs.isEmpty()) Res.string.home_set_up else Res.string.glasses_set_up_new),
                            null, onClick = onSetUp,
                        )
                    },
                    if (serial != null) row {
                        RowFrame(stringResource(Res.string.glasses_forget), onClick = { forgetting = true })
                    } else null,
                )
            }
        }
    }
}

/** A large reading with its name over it, and a bolt while it charges. */
@Composable
private fun Readout(label: String, value: String?, charging: Boolean, fresh: Boolean, critical: Boolean = false) {
    Column(Modifier.alpha(if (fresh) 1f else 0.45f)) {
        Text(label, style = Visor.type.label, color = Visor.colors.textSecondary)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(value ?: "–", style = Visor.type.readout, color = if (critical) Visor.colors.signal else Visor.colors.textPrimary)
            if (charging) Icon(VisorIcons.Bolt, stringResource(Res.string.mood_charging), Modifier.padding(start = 6.dp).size(22.dp), tint = Visor.colors.textPrimary)
        }
    }
}

/** The firmware's own build number, or the whole fingerprint when it names none. */
fun firmwareWords(build: String): String = parseBuild(build)?.firmware?.ifEmpty { null } ?: build

// The glasses count their storage in mebibytes.
private const val MIB = 1_048_576L

@Composable
private fun heatWords(health: String, throttling: Boolean): String? {
    val words = stringResource(heatWord(health) ?: return null)
    return if (throttling) stringResource(Res.string.glasses_heat_throttling, words) else words
}

/** A THERMAL_HEALTH value in words; null when the glasses do not say. */
fun heatWord(health: String?): StringResource? = when (health?.uppercase()) {
    "NORMAL" -> Res.string.live_heat_normal
    "LIGHT" -> Res.string.live_heat_light
    "MODERATE" -> Res.string.live_heat_moderate
    "SEVERE" -> Res.string.live_heat_severe
    "CRITICAL", "SHUTDOWN" -> Res.string.live_heat_critical
    else -> null
}
