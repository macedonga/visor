package com.macedonga.visor.programs

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.macedonga.visor.core.design.Visor
import com.macedonga.visor.kit.protocol.Scope
import com.macedonga.visor.kit.protocol.Topics
import com.macedonga.visor.res.Res
import com.macedonga.visor.res.apps_build
import com.macedonga.visor.res.apps_done
import com.macedonga.visor.res.apps_sheet_none
import com.macedonga.visor.res.cancel
import com.macedonga.visor.res.computers_port_taken
import com.macedonga.visor.res.kit_scope_name_assistant
import com.macedonga.visor.res.kit_scope_name_band
import com.macedonga.visor.res.kit_scope_name_camera
import com.macedonga.visor.res.kit_scope_name_conversations
import com.macedonga.visor.res.kit_scope_name_display
import com.macedonga.visor.res.kit_scope_name_inputs
import com.macedonga.visor.res.kit_scope_name_listening
import com.macedonga.visor.res.kit_scope_name_microphone
import com.macedonga.visor.res.kit_scope_name_motion
import com.macedonga.visor.res.kit_scope_name_notify
import com.macedonga.visor.res.kit_scope_name_pairs
import com.macedonga.visor.res.kit_scope_name_raw
import com.macedonga.visor.res.kit_scope_name_settings
import com.macedonga.visor.res.kit_scope_name_state
import com.macedonga.visor.res.kit_scope_name_voice
import com.macedonga.visor.res.mcp_address
import com.macedonga.visor.res.mcp_copied
import com.macedonga.visor.res.mcp_remove_confirm
import com.macedonga.visor.res.mcp_remove_title
import com.macedonga.visor.res.meta_ai_copy
import com.macedonga.visor.res.meta_ai_share
import com.macedonga.visor.res.on_phone_wifi
import com.macedonga.visor.res.settings_developer_token
import com.macedonga.visor.res.settings_developer_token_new
import com.macedonga.visor.res.settings_developer_token_new_title
import com.macedonga.visor.res.settings_kit_client_add
import com.macedonga.visor.res.settings_kit_client_create
import com.macedonga.visor.res.settings_kit_client_name
import com.macedonga.visor.res.settings_kit_client_new
import com.macedonga.visor.res.settings_kit_client_posts
import com.macedonga.visor.res.settings_kit_client_token
import com.macedonga.visor.res.settings_kit_client_token_once
import com.macedonga.visor.res.settings_kit_client_webhook
import com.macedonga.visor.res.settings_kit_network
import com.macedonga.visor.res.settings_kit_network_lan
import com.macedonga.visor.res.settings_kit_network_lan_ask
import com.macedonga.visor.res.settings_kit_network_lan_confirm
import com.macedonga.visor.res.settings_kit_network_lan_warning
import com.macedonga.visor.res.settings_kit_network_on
import com.macedonga.visor.settings.ConfirmSheet
import com.macedonga.visor.settings.Footnote
import com.macedonga.visor.settings.LocalHost
import com.macedonga.visor.settings.NavRow
import com.macedonga.visor.settings.RoundIcon
import com.macedonga.visor.settings.RowFrame
import com.macedonga.visor.settings.Rows
import com.macedonga.visor.settings.SIDE
import com.macedonga.visor.settings.SettingsPage
import com.macedonga.visor.settings.SheetAnswers
import com.macedonga.visor.settings.SheetBody
import com.macedonga.visor.settings.SheetField
import com.macedonga.visor.settings.SheetTitle
import com.macedonga.visor.settings.ToggleRow
import com.macedonga.visor.settings.VisorSheet
import com.macedonga.visor.settings.row
import com.macedonga.visor.ui.VisorIcons
import com.macedonga.visor.ui.stringResource
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow

/** Where a person starts building for the glasses. */
const val DEVELOPERS_URL = "https://visor.macedonga.com/developers/"

/** Every scope Visor grants, in the order its screens list them. */
val SCOPES: List<Scope> = listOf(
    Scope.STATE, Scope.PAIRS, Scope.INPUTS, Scope.MOTION, Scope.MICROPHONE, Scope.CAMERA, Scope.BAND, Scope.DISPLAY,
    Scope.VOICE, Scope.ASSISTANT, Scope.NOTIFY, Scope.SETTINGS, Scope.CONVERSATIONS, Scope.LISTENING, Scope.RAW,
)

private val SCOPE_NAMES = mapOf(
    Scope.STATE to Res.string.kit_scope_name_state,
    Scope.PAIRS to Res.string.kit_scope_name_pairs,
    Scope.INPUTS to Res.string.kit_scope_name_inputs,
    Scope.MOTION to Res.string.kit_scope_name_motion,
    Scope.MICROPHONE to Res.string.kit_scope_name_microphone,
    Scope.CAMERA to Res.string.kit_scope_name_camera,
    Scope.BAND to Res.string.kit_scope_name_band,
    Scope.DISPLAY to Res.string.kit_scope_name_display,
    Scope.VOICE to Res.string.kit_scope_name_voice,
    Scope.ASSISTANT to Res.string.kit_scope_name_assistant,
    Scope.NOTIFY to Res.string.kit_scope_name_notify,
    Scope.SETTINGS to Res.string.kit_scope_name_settings,
    Scope.CONVERSATIONS to Res.string.kit_scope_name_conversations,
    Scope.LISTENING to Res.string.kit_scope_name_listening,
    Scope.RAW to Res.string.kit_scope_name_raw,
)

@Composable
fun scopeName(scope: Scope): String = SCOPE_NAMES[scope]?.let { stringResource(it) } ?: scope.id

@Composable
fun scopeNames(scopes: Set<Scope>): String = SCOPES.filter { it in scopes }.map { scopeName(it) }.joinToString(", ")

/** A phone's door for programs, as its settings work it. */
interface ProgramsModel {
    val clients: NetworkClients
    val door: StateFlow<DoorState>

    /** What a program can be let do on this phone. */
    val scopes: List<Scope>

    /** Whether the door can open to this phone's own apps alone. Without it, one switch opens it to the local network. */
    val local: Boolean

    /** Whether Visor posts events to a program's own URL here. */
    val webhooks: Boolean

    /** Where programs reach the door as it stands, or null while the phone is on no local network. */
    fun address(): String?
}

/** What [client] may do on this phone: a backup from the other phone can bring scopes that this one has nothing for. */
private fun ProgramsModel.held(client: NetworkClient): Set<Scope> = if (local) client.scopes else client.scopes intersect scopes.toSet()

/** Copies a text; one that is [secret] stays out of the clipboard's preview, where the phone has one. */
typealias CopyText = (text: String, secret: Boolean) -> Unit

/** Programs and agents, on a page of their own. [copy], [share] and [open] are the phone's. */
@Composable
fun ProgramsPage(model: ProgramsModel, copy: CopyText, share: (String) -> Unit, open: (String) -> Unit) =
    SettingsPage(stringResource(Res.string.settings_kit_network)) {
        item(key = "programs") { ProgramRows(model, copy, share) }
        item(key = "build") {
            Column(Modifier.padding(top = 12.dp)) {
                Rows({ NavRow(VisorIcons.Code, stringResource(Res.string.apps_build), null, onClick = { open(DEVELOPERS_URL) }, onCard = true) })
            }
        }
    }

/** The door's switch, where programs reach it, and each program with what it may do. */
@Composable
fun ProgramRows(model: ProgramsModel, copy: CopyText, share: (String) -> Unit) {
    val clients = model.clients
    val on by clients.on.collectAsStateWithLifecycle()
    val lan by clients.lan.collectAsStateWithLifecycle()
    val all by clients.all.collectAsStateWithLifecycle()
    val door by model.door.collectAsStateWithLifecycle()
    // Read again while the page shows: the phone changes networks without a word here.
    val address by produceState(model.address(), on, lan) {
        while (true) {
            value = model.address()
            delay(ADDRESS_MS)
        }
    }
    var adding by remember { mutableStateOf(false) }
    var askLan by remember { mutableStateOf(false) }
    var made by remember { mutableStateOf<Pair<String, String>?>(null) }
    var replacing by remember { mutableStateOf<NewClient?>(null) }
    var shown by remember { mutableStateOf<String?>(null) }
    var removing by remember { mutableStateOf<String?>(null) }
    val create = { new: NewClient ->
        adding = false
        made = new.name to clients.add(new.name, new.scopes, new.webhook, new.topics)
    }
    Column {
        Rows(
            {
                ToggleRow(
                    stringResource(Res.string.settings_kit_network_on), on,
                    { want ->
                        when {
                            model.local -> clients.setOn(want)
                            want -> askLan = true
                            else -> {
                                clients.setOn(false)
                                clients.setLan(false)
                            }
                        }
                    },
                    busy = on && door == DoorState.OPENING,
                )
            },
            if (on && model.local) row { ToggleRow(stringResource(Res.string.settings_kit_network_lan), lan, { want -> if (want) askLan = true else clients.setLan(false) }) } else null,
            if (on && door != DoorState.TAKEN) row { AddressRow(address, copy) } else null,
            if (on) row { NavRow(VisorIcons.Plus, stringResource(Res.string.settings_kit_client_add), null, onClick = { adding = true }, onCard = true, chevron = false) } else null,
        )
        if (on && door == DoorState.TAKEN) Footnote(stringResource(Res.string.computers_port_taken, ProgramDoor.PORT.toString()), Visor.colors.signal)
        if (all.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            Rows(all) { client ->
                val posts = client.webhook?.takeIf { model.webhooks }?.let { " · " + stringResource(Res.string.settings_kit_client_posts, it) }.orEmpty()
                RowFrame(client.name, onClick = { shown = client.name }, sub = scopeNames(model.held(client)).ifEmpty { stringResource(Res.string.apps_sheet_none) } + posts) {
                    Icon(VisorIcons.Chevron, null, Modifier.padding(start = 8.dp).size(16.dp), tint = Visor.colors.textTertiary)
                }
            }
        }
    }
    if (adding) {
        NewClientSheet(
            model,
            onDismiss = { adding = false },
            // The program that has the name now loses its token to the new one: the person says so, over this sheet.
            onCreate = { new -> if (all.any { it.name == new.name }) replacing = new else create(new) },
        )
    }
    replacing?.let { new ->
        ConfirmSheet(
            stringResource(Res.string.settings_developer_token_new_title), new.name, stringResource(Res.string.settings_developer_token_new),
            onConfirm = { create(new) },
            onDismiss = { replacing = null },
        )
    }
    made?.let { (name, token) -> TokenSheet(name, token, address, copy, share, onDismiss = { made = null }) }
    all.firstOrNull { it.name == shown }?.let { client ->
        ClientSheet(
            client, model,
            onNewToken = { replacing = NewClient(client.name, client.scopes, client.webhook, client.topics) },
            onRemove = { removing = client.name },
            onDismiss = { shown = null },
        )
    }
    removing?.let { name ->
        ConfirmSheet(
            stringResource(Res.string.mcp_remove_title, name), null, stringResource(Res.string.mcp_remove_confirm),
            onConfirm = { clients.remove(name) },
            onDismiss = { removing = null },
        )
    }
    // The whole Wi-Fi reaches the door then, over plain HTTP: the person says yes knowing it.
    if (askLan) {
        ConfirmSheet(
            stringResource(Res.string.settings_kit_network_lan_ask),
            stringResource(Res.string.settings_kit_network_lan_warning),
            stringResource(Res.string.settings_kit_network_lan_confirm),
            onConfirm = {
                clients.setLan(true)
                clients.setOn(true)
            },
            onDismiss = { askLan = false },
        )
    }
}

/** Where programs reach the door; a tap copies it. */
@Composable
private fun AddressRow(address: String?, copy: CopyText) {
    val host = LocalHost.current
    val copied = stringResource(Res.string.mcp_copied)
    val take = address?.let {
        {
            copy(it, false)
            host.notice.show(copied)
        }
    }
    RowFrame(
        stringResource(Res.string.mcp_address), onClick = take, value = address,
        sub = if (address == null) stringResource(Res.string.on_phone_wifi) else null,
    ) {
        if (take != null) RoundIcon(VisorIcons.Copy, stringResource(Res.string.meta_ai_copy), take, size = 40.dp)
    }
}

/** A program about to be made. */
private class NewClient(val name: String, val scopes: Set<Scope>, val webhook: String?, val topics: List<String>)

/** A name and the scopes for a new program. */
@Composable
private fun NewClientSheet(model: ProgramsModel, onDismiss: () -> Unit, onCreate: (NewClient) -> Unit) {
    var name by remember { mutableStateOf("") }
    var scopes by remember { mutableStateOf(setOf<Scope>()) }
    var webhook by remember { mutableStateOf("") }
    var topics by remember { mutableStateOf(setOf<String>()) }
    VisorSheet(onDismiss) {
        SheetTitle(stringResource(Res.string.settings_kit_client_new))
        // A webhook posts the events of the topics the program's scopes allow.
        val offered = Topics.all.filter { it.scope != null && it.scope in scopes && it.params.descriptor.elementsCount == 0 }
        SheetBody {
            SheetField(name, { name = it }, hint = stringResource(Res.string.settings_kit_client_name), focus = true)
            Spacer(Modifier.height(8.dp))
            for (scope in model.scopes) {
                ToggleRow(scopeName(scope), scope in scopes, { scopes = if (it) scopes + scope else scopes - scope })
            }
            if (model.webhooks) {
                Spacer(Modifier.height(8.dp))
                SheetField(webhook, { webhook = it }, hint = stringResource(Res.string.settings_kit_client_webhook), keyboard = KeyboardType.Uri)
                if (webhook.isNotBlank()) {
                    for (topic in offered) {
                        ToggleRow(topic.name, topic.name in topics, { topics = if (it) topics + topic.name else topics - topic.name })
                    }
                }
            }
        }
        SheetAnswers(
            stringResource(Res.string.settings_kit_client_create),
            { onCreate(NewClient(name.trim(), scopes, webhook.trim().ifEmpty { null }, offered.map { it.name }.filter { it in topics })) },
            stringResource(Res.string.cancel),
            onDismiss,
            enabled = name.isNotBlank() && scopes.isNotEmpty(),
        )
    }
}

/** One program: what it may do, to change at any time, a new token for one it lost, and its way out. */
@Composable
private fun ClientSheet(client: NetworkClient, model: ProgramsModel, onNewToken: () -> Unit, onRemove: () -> Unit, onDismiss: () -> Unit) {
    val held = model.held(client)
    VisorSheet(onDismiss) {
        SheetTitle(client.name)
        SheetBody {
            for (scope in SCOPES.filter { it in model.scopes || it in held }) {
                ToggleRow(scopeName(scope), scope in held, { model.clients.setScopes(client.name, if (it) client.scopes + scope else client.scopes - scope) })
            }
            RowFrame(
                stringResource(Res.string.settings_developer_token_new),
                onClick = {
                    onDismiss()
                    onNewToken()
                },
            )
        }
        SheetAnswers(
            stringResource(Res.string.apps_done),
            onDismiss,
            stringResource(Res.string.mcp_remove_confirm),
            {
                onDismiss()
                onRemove()
            },
        )
    }
}

/** A new program's token, which Visor shows this once, and where it is used. Only Done closes it. */
@Composable
private fun TokenSheet(name: String, token: String, address: String?, copy: CopyText, share: (String) -> Unit, onDismiss: () -> Unit) {
    var copied by remember { mutableStateOf(false) }
    VisorSheet(onDismiss, held = true) {
        SheetBody {
            SheetTitle(stringResource(Res.string.settings_kit_client_token, name), stringResource(Res.string.settings_kit_client_token_once))
            Row(Modifier.padding(start = SIDE, end = 12.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (address != null) Labelled(stringResource(Res.string.mcp_address), address)
                    Labelled(stringResource(Res.string.settings_developer_token), token)
                }
                RoundIcon(VisorIcons.Share, stringResource(Res.string.meta_ai_share), { share(listOfNotNull(address, token).joinToString("\n")) })
            }
        }
        // The page's own notice would show behind this sheet.
        SheetAnswers(
            stringResource(if (copied) Res.string.mcp_copied else Res.string.meta_ai_copy),
            {
                copy(token, true)
                copied = true
            },
            stringResource(Res.string.apps_done),
            onDismiss,
        )
    }
}

@Composable
private fun Labelled(label: String, text: String) = Column {
    Text(label, style = Visor.type.label, color = Visor.colors.textSecondary)
    Text(text, style = Visor.type.body, color = Visor.colors.textPrimary)
}

private const val ADDRESS_MS = 3_000L
