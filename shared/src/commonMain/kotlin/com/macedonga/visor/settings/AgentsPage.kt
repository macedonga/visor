package com.macedonga.visor.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.macedonga.visor.AgentKey
import com.macedonga.visor.MUSE_AGENT
import com.macedonga.visor.PlaceKey
import com.macedonga.visor.core.assistant.Provider
import com.macedonga.visor.core.assistant.agents.Agent
import com.macedonga.visor.core.assistant.agents.AgentError
import com.macedonga.visor.core.assistant.agents.AgentHub
import com.macedonga.visor.core.assistant.agents.AgentKind
import com.macedonga.visor.core.assistant.agents.AgentStatus
import com.macedonga.visor.core.assistant.agents.Approval
import com.macedonga.visor.core.assistant.agents.Joining
import com.macedonga.visor.core.assistant.muse.MuseAccount
import com.macedonga.visor.core.design.Visor
import com.macedonga.visor.metaai.LocalAssistantPhone
import com.macedonga.visor.res.Res
import com.macedonga.visor.res.*
import com.macedonga.visor.core.assistant.offline
import com.macedonga.visor.ui.VisorIcons
import com.macedonga.visor.ui.lineLimit
import com.macedonga.visor.ui.stringResource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private const val MANUS_KEYS = "https://manus.im/app?show_settings=integrations&app_name=api"
private const val PAIR_COMMAND = "openclaw qr --limited"

/** The person's agents, each with how it is in a line, and under them the kinds that can be added. */
@Composable
fun AgentsPage(model: AssistantSettings, open: (PlaceKey) -> Unit) {
    val hub = model.agents
    val agents by hub.store.agents.collectAsStateWithLifecycle()
    val statuses by hub.status.collectAsStateWithLifecycle()
    val approvals by hub.approvals.collectAsStateWithLifecycle()
    val config by model.store.config.collectAsStateWithLifecycle()
    var adding by rememberSaveable { mutableStateOf<AgentKind?>(null) }
    val muse = config.muse.isNotEmpty() || config.provider == Provider.MUSE
    LifecycleResumeEffect(Unit) {
        agents.filter { it.enabled && it.kind != AgentKind.DOT }.forEach { if (!offline) hub.check(it.id) }
        onPauseOrDispose { }
    }
    Box(Modifier.fillMaxSize()) {
        SettingsPage(stringResource(Res.string.agents_title)) {
            item(key = "agents") {
                Rows(
                    *agents.map { a ->
                        row {
                            val answers = config.provider == Provider.AGENT && config.agent == a.id
                            AgentRow(a.name, line(a, statuses[a.id], approvals.any { it.agentId == a.id }, answers), dot(a, statuses[a.id]), statuses[a.id]?.working ?: 0 > 0) { open(AgentKey(a.id)) }
                        }
                    }.toTypedArray(),
                    if (muse) row {
                        val on = config.provider == Provider.MUSE
                        AgentRow(Provider.MUSE.title, stringResource(if (on) Res.string.agent_answers else Res.string.mcp_phase_ready) to false, null, false) { open(AgentKey(MUSE_AGENT)) }
                    } else null,
                )
            }
            item(key = "add") {
                Column {
                    if (agents.isNotEmpty() || muse) SectionLabel(stringResource(Res.string.adv_add))
                    Rows(
                        *AgentKind.entries.filter { it != AgentKind.DOT || hub.takesDots }.map { kind ->
                            row { NavRow(VisorIcons.Plus, kindName(kind), null, onClick = { hub.cancelJoin(); adding = kind }, onCard = true) }
                        }.toTypedArray(),
                        if (!muse) row { NavRow(VisorIcons.Plus, Provider.MUSE.title, null, onClick = { open(AgentKey(MUSE_AGENT)) }, onCard = true) } else null,
                    )
                }
            }
        }
        adding?.let { kind -> Join(hub, kind, null, onDismiss = { adding = null }, onDone = { adding = null; open(AgentKey(it)) }) }
    }
}

/** For the assistant's settings: what the agents come to, in a line. */
@Composable
fun agentsSummary(model: AssistantSettings): String? {
    val agents by model.agents.store.agents.collectAsStateWithLifecycle()
    return agents.filter { it.enabled }.joinToString(", ") { it.name }.ifEmpty { null }
}

@Composable
private fun kindName(kind: AgentKind): String = kind.title.ifEmpty { stringResource(Res.string.agents_other) }

/** How [agent] is, and whether that needs the person. */
@Composable
private fun line(agent: Agent, status: AgentStatus?, asks: Boolean, answers: Boolean): Pair<String, Boolean> = when {
    !agent.enabled -> stringResource(Res.string.mcp_phase_off) to false
    asks -> stringResource(Res.string.agent_needs_approval) to true
    (status?.working ?: 0) > 0 -> stringResource(Res.string.agent_working) to false
    status?.phase == AgentStatus.Phase.REFUSED ->
        stringResource(if (agent.kind == AgentKind.OPENCLAW) Res.string.agent_refused_phone else Res.string.mcp_phase_refused) to true
    status?.phase == AgentStatus.Phase.SIGN_IN -> stringResource(Res.string.mcp_phase_sign_in) to true
    status?.phase == AgentStatus.Phase.UNREACHABLE -> stringResource(Res.string.mcp_phase_unreachable) to true
    answers -> stringResource(Res.string.agent_answers) to false
    else -> stringResource(Res.string.mcp_phase_ready) to false
}

@Composable
private fun dot(agent: Agent, status: AgentStatus?): Color? = when {
    !agent.enabled || status == null -> null
    status.phase == AgentStatus.Phase.READY -> Color.White
    status.phase == AgentStatus.Phase.IDLE || status.phase == AgentStatus.Phase.CONNECTING -> null
    else -> Visor.colors.signal
}

@Composable
private fun AgentRow(name: String, state: Pair<String, Boolean>, dot: Color?, busy: Boolean, onClick: () -> Unit) {
    val colors = Visor.colors
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AgentMark(name, dot, 40, onCard = true)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(name, style = Visor.type.body, color = colors.textPrimary, maxLines = lineLimit(1), overflow = TextOverflow.Ellipsis)
            Text(state.first, style = Visor.type.label, color = if (state.second) colors.signal else colors.textSecondary, maxLines = lineLimit(1), overflow = TextOverflow.Ellipsis)
        }
        if (busy) Spinner(Modifier.padding(start = 12.dp))
        Icon(VisorIcons.Chevron, null, Modifier.padding(start = 8.dp).size(16.dp), tint = colors.textTertiary)
    }
}

/** The agent's initial on a tile, with a dot at its corner for how it is. */
@Composable
private fun AgentMark(name: String, dot: Color?, size: Int, onCard: Boolean = false) {
    val colors = Visor.colors
    Box(Modifier.size(size.dp)) {
        Box(
            Modifier.size(size.dp).clip(RoundedCornerShape((size * 0.3f).dp)).background(if (onCard) colors.control else colors.raised),
            contentAlignment = Alignment.Center,
        ) {
            Text(name.trim().firstOrNull()?.uppercase() ?: "·", style = if (size > 44) Visor.type.heading else Visor.type.body, color = colors.textPrimary)
        }
        if (dot != null) {
            Box(
                Modifier.align(Alignment.BottomEnd).offset(3.dp, 3.dp).size(12.dp).clip(CircleShape).background(if (onCard) colors.raised else colors.surface).padding(2.5.dp)
                    .clip(CircleShape).background(dot),
            )
        }
    }
}

/** What agents wait to be allowed, the exact command on each. Allowing counts for this one time. */
@Composable
fun ApprovalCards(approvals: List<Approval>, onAnswer: (Approval, Boolean) -> Unit, modifier: Modifier = Modifier) {
    val colors = Visor.colors
    Column(modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        for (approval in approvals) {
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(CARD_RADIUS)).background(colors.raised).padding(18.dp)) {
                Text(stringResource(Res.string.agent_wants, approval.agent), style = Visor.type.label, color = colors.textSecondary)
                // All of it can be read before it is allowed.
                SelectionContainer(Modifier.padding(top = 8.dp).heightIn(max = 240.dp).verticalScroll(rememberScrollState())) {
                    Text(approval.what, style = Visor.type.body.copy(fontFamily = FontFamily.Monospace), color = colors.textPrimary)
                }
                if (approval.detail.isNotEmpty()) Text(approval.detail, style = Visor.type.label, color = colors.textTertiary, modifier = Modifier.padding(top = 6.dp))
                Row(Modifier.fillMaxWidth().padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End)) {
                    ActionPill(stringResource(Res.string.agent_deny), { onAnswer(approval, false) }, quiet = true)
                    ActionPill(stringResource(Res.string.agent_allow_once), { onAnswer(approval, true) })
                }
            }
        }
    }
}

/** One agent: how it is, whether it answers everything, what it is called, and its connection. */
@Composable
fun AgentPage(model: AssistantSettings, id: String, onLogin: () -> Unit, onGone: () -> Unit) {
    if (id == MUSE_AGENT) return MusePage(model, onLogin)
    val hub = model.agents
    val agents by hub.store.agents.collectAsStateWithLifecycle()
    val statuses by hub.status.collectAsStateWithLifecycle()
    val approvals by hub.approvals.collectAsStateWithLifecycle()
    val config by model.store.config.collectAsStateWithLifecycle()
    val agent = agents.firstOrNull { it.id == id }
    if (agent == null) {
        LaunchedEffect(Unit) { onGone() }
        return
    }
    val status = statuses[id]
    val answers = config.provider == Provider.AGENT && config.agent == id
    val waiting = approvals.filter { it.agentId == id }
    var sheet by rememberSaveable { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    var trying by remember { mutableStateOf(false) }
    var trial by remember { mutableStateOf("") }
    var trialError by remember { mutableStateOf<AgentError?>(null) }
    LaunchedEffect(id) { if (!offline) hub.check(id) }
    fun rename(name: String) {
        hub.store.update(id) { it.copy(name = name) }
        if (answers) model.store.answerWith(id, name)
    }

    Box(Modifier.fillMaxSize()) {
        SettingsPage(
            agent.name,
            actions = {
                if (status?.phase == AgentStatus.Phase.CONNECTING) Spinner(Modifier.padding(horizontal = 13.dp))
                else if (agent.enabled) RoundIcon(VisorIcons.Refresh, stringResource(Res.string.mcp_check_again), { hub.check(id) })
            },
        ) {
            item(key = "head") {
                val (words, problem) = line(agent, status, waiting.isNotEmpty(), answers)
                Row(Modifier.fillMaxWidth().padding(horizontal = SIDE).padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    AgentMark(agent.name, dot(agent, status), 56)
                    Spacer(Modifier.width(16.dp))
                    Text(words, style = Visor.type.heading, color = if (problem) Visor.colors.signal else Visor.colors.textPrimary)
                }
            }
            if (waiting.isNotEmpty()) item(key = "approvals") { ApprovalCards(waiting, hub::resolve, Modifier.padding(top = 24.dp)) }
            item(key = "use") {
                Column(Modifier.padding(top = 24.dp)) {
                    Rows(
                        {
                            ToggleRow(stringResource(Res.string.mcp_use), agent.enabled, onChange = { on ->
                                if (!on && answers) model.store.answerWith(null)
                                hub.store.update(id) { it.copy(enabled = on) }
                            })
                        },
                        if (agent.enabled) row {
                            ToggleRow(stringResource(Res.string.agent_answer_all), answers, onChange = { on -> model.store.answerWith(id.takeIf { on }, agent.name) })
                        } else null,
                        { ValueRow(stringResource(Res.string.agent_name_say), agent.name, onClick = { sheet = "name" }) },
                        if (agent.kind.pushes) row {
                            ToggleRow(stringResource(Res.string.agent_read_aloud), agent.readAloud, onChange = { on -> hub.store.update(id) { it.copy(readAloud = on) } })
                        } else null,
                        if (agent.enabled) row {
                            val prompt = stringResource(Res.string.ai_try_prompt)
                            RowFrame(
                                stringResource(Res.string.ai_try), busy = trying, sub = trial.ifEmpty { null }, problem = trialError?.let { why(it.why, agent.kind) },
                                onClick = {
                                    if (!trying && !offline) {
                                        trying = true
                                        trial = ""
                                        trialError = null
                                        scope.launch {
                                            try {
                                                trial = hub.say(id, prompt)
                                            } catch (e: CancellationException) {
                                                throw e
                                            } catch (e: AgentError) {
                                                trialError = e
                                            } finally {
                                                trying = false
                                            }
                                        }
                                    }
                                },
                            )
                        } else null,
                    )
                }
            }
            item(key = "connection") {
                Column {
                    SectionLabel(stringResource(Res.string.mcp_section_server))
                    Rows(
                        if (agent.url.isNotEmpty()) row {
                            ValueRow(stringResource(Res.string.mcp_address), null, onClick = if (agent.kind == AgentKind.OPENCLAW) null else ({ sheet = "url" }), keyLine = agent.url)
                        } else null,
                        when (agent.kind) {
                            AgentKind.OPENCLAW -> row { RowFrame(stringResource(Res.string.agent_pair_again), onClick = { hub.cancelJoin(); sheet = "join" }) }
                            AgentKind.DOT -> row { RowFrame(stringResource(Res.string.mcp_sign_in_again), onClick = { hub.cancelJoin(); sheet = "join" }) }
                            else -> row {
                                ValueRow(stringResource(Res.string.ai_key), masked(agent.secret) ?: stringResource(Res.string.settings_not_set), onClick = { sheet = "key" })
                            }
                        },
                        { RowFrame(stringResource(Res.string.agent_disconnect), onClick = { sheet = "remove" }) },
                    )
                }
            }
        }
        if (sheet == "join") Join(hub, agent.kind, id, onDismiss = { sheet = null }, onDone = { sheet = null; hub.check(it) })
    }
    when (sheet) {
        "name" -> TextSheet(stringResource(Res.string.agent_name_say), agent.name, onSave = { n -> n.trim().takeIf { it.isNotEmpty() }?.let(::rename) }, onDismiss = { sheet = null })
        "url" -> TextSheet(
            stringResource(Res.string.mcp_address), agent.url, onSave = { u -> hub.store.update(id) { it.copy(url = u.trim().trimEnd('/')) }; hub.check(id) }, onDismiss = { sheet = null },
            keyboard = KeyboardType.Uri, valid = ::isWebAddress,
        )
        "key" -> TextSheet(
            stringResource(Res.string.ai_key), agent.secret, onSave = { k -> hub.store.update(id) { it.copy(secret = k.trim()) }; hub.check(id) }, onDismiss = { sheet = null },
            secret = true, keyboard = KeyboardType.Password,
        )
        "remove" -> ConfirmSheet(
            stringResource(Res.string.agent_disconnect_title, agent.name), null, stringResource(Res.string.agent_disconnect),
            onConfirm = {
                if (answers) model.store.answerWith(null)
                hub.remove(id)
            },
            onDismiss = { sheet = null },
        )
    }
}

/** The person's Muse, which answers everything or nothing. */
@Composable
private fun MusePage(model: AssistantSettings, onLogin: () -> Unit) {
    val config by model.store.config.collectAsStateWithLifecycle()
    val link by model.muse.link.collectAsStateWithLifecycle()
    val loginEnded by model.muse.loginEnded.collectAsStateWithLifecycle()
    val on = config.provider == Provider.MUSE
    var before by rememberSaveable { mutableStateOf(Provider.CLAUDE.name) }
    var atLogin by rememberSaveable { mutableStateOf(false) }
    LifecycleResumeEffect(on) {
        if (atLogin) model.muse.backFromLogin()
        atLogin = false
        if (on && !offline && config.muse.isEmpty() && model.muse.canConnect && model.muse.link.value == MuseAccount.Link.Idle) model.muse.connect()
        onPauseOrDispose { }
    }
    SettingsPage(Provider.MUSE.title) {
        item(key = "use") {
            Rows(
                {
                    ToggleRow(stringResource(Res.string.agent_answer_all), on, onChange = { turnOn ->
                        if (turnOn) {
                            // An agent that answers everything steps back first, for the provider under it.
                            model.store.answerWith(null)
                            before = model.store.config.value.provider.name
                            model.store.switchProvider(Provider.MUSE)
                        } else model.store.switchProvider(Provider.valueOf(before))
                    })
                },
                if (on) row {
                    MuseRow(config.muse, link, KeyCheck.None, needsLogin = loginEnded || !model.muse.canConnect, onConnect = model.muse::connect, onLogin = { atLogin = true; onLogin() })
                } else null,
            )
        }
    }
}

@Composable
private fun why(why: AgentError.Why, kind: AgentKind): String = stringResource(
    when (why) {
        AgentError.Why.UNREACHABLE -> Res.string.mcp_phase_unreachable
        AgentError.Why.REFUSED -> if (kind == AgentKind.OPENCLAW) Res.string.agent_refused_phone else Res.string.mcp_phase_refused
        AgentError.Why.SIGN_IN -> Res.string.mcp_phase_sign_in
        AgentError.Why.EXPIRED -> Res.string.agent_expired
        AgentError.Why.NOT_A_CODE -> Res.string.agent_not_code
        AgentError.Why.NOT_AN_AGENT -> if (kind == AgentKind.DOT) Res.string.agent_no_dot else Res.string.agent_not_agent
        AgentError.Why.NOT_SECURE -> Res.string.agent_not_secure
        AgentError.Why.GONE, AgentError.Why.FAILED -> Res.string.mcp_phase_failed
    },
)

/** Connecting an agent of [kind], or the one with [id] again. */
@Composable
private fun Join(hub: AgentHub, kind: AgentKind, id: String?, onDismiss: () -> Unit, onDone: (String) -> Unit) {
    val phone = LocalAssistantPhone.current
    val joining by hub.joining.collectAsStateWithLifecycle()
    val state = joining
    var scanning by rememberSaveable { mutableStateOf(false) }
    var signedIn by rememberSaveable { mutableStateOf(kind != AgentKind.DOT) }
    // What waits for the phone's leave to reach the local network.
    var held by remember { mutableStateOf<(() -> Unit)?>(null) }
    val lan = phone.localNetwork(onGranted = { held?.invoke(); held = null })
    fun reach(address: String, join: () -> Unit) {
        if (lan.allowed || !hub.isLocal(address)) return join()
        held = join
        lan.ask()
    }
    fun leave() {
        hub.cancelJoin()
        onDismiss()
    }
    LaunchedEffect(state) {
        if (state is Joining.Done) {
            hub.cancelJoin()
            onDone(state.id)
        }
    }
    if (!signedIn) {
        phone.ChatGptSignIn(onSignedIn = { signedIn = true; hub.joinDot() }, onClose = ::leave)
        return
    }
    if (scanning) {
        phone.CodeScan(
            onRead = { text -> hub.isCode(text).also { if (it) { scanning = false; reach(text) { hub.joinOpenClaw(text, id) } } } },
            onClose = { scanning = false },
        )
        return
    }
    if (state is Joining.Pick) {
        return ChoiceSheet(stringResource(Res.string.agent_pick_dot), state.dots.map { Triple(it, it.name, null) }, null, onPick = hub::pick, onDismiss = { if (hub.joining.value is Joining.Pick) leave() })
    }
    VisorSheet(::leave) {
        val problem = (state as? Joining.Failed)?.why
        val busy = state is Joining.Trying
        if (state is Joining.Approve) {
            Approve(state.command, onCancel = ::leave)
            return@VisorSheet
        }
        var code by remember { mutableStateOf("") }
        var address by remember { mutableStateOf("") }
        var key by remember { mutableStateOf("") }
        fun connect() {
            when (kind) {
                AgentKind.OPENCLAW -> reach(code) { hub.joinOpenClaw(code, id) }
                AgentKind.HERMES, AgentKind.CHAT -> reach(address) { hub.joinServer(kind, address, key) }
                AgentKind.MANUS -> hub.joinManus(key)
                AgentKind.DOT -> hub.joinDot()
            }
        }
        SheetTitle(kindName(kind))
        SheetBody {
            when (kind) {
                AgentKind.OPENCLAW -> {
                    SheetField(code, { code = it }, hint = stringResource(Res.string.agent_code), focus = true)
                    CommandLine(PAIR_COMMAND)
                }
                AgentKind.HERMES, AgentKind.CHAT -> {
                    SheetField(address, { address = it.trim() }, hint = "http://192.168.1.20:8642".takeIf { kind == AgentKind.HERMES } ?: "https://…", keyboard = KeyboardType.Uri, focus = true, label = stringResource(Res.string.mcp_address))
                    Spacer(Modifier.size(10.dp))
                    SheetField(key, { key = it }, hint = stringResource(Res.string.ai_key), secret = true, keyboard = KeyboardType.Password)
                }
                AgentKind.MANUS -> SheetField(key, { key = it }, hint = stringResource(Res.string.ai_key), secret = true, keyboard = KeyboardType.Password, focus = true)
                AgentKind.DOT -> Unit
            }
            Box(Modifier.padding(horizontal = 32.dp).padding(top = 14.dp)) {
                when {
                    busy -> Row(verticalAlignment = Alignment.CenterVertically) {
                        Spinner()
                        Text(stringResource(Res.string.mcp_phase_checking), style = Visor.type.label, color = Visor.colors.textSecondary, modifier = Modifier.padding(start = 10.dp))
                    }
                    problem != null -> Text(why(problem, kind), style = Visor.type.label, color = Visor.colors.signal)
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = SIDE).padding(top = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            when (kind) {
                AgentKind.OPENCLAW -> {
                    ActionPill(stringResource(Res.string.ai_paste), { phone.paste()?.let { code = it.trim() } }, quiet = true)
                    ActionPill(stringResource(Res.string.agent_scan), { scanning = true }, quiet = true)
                }
                AgentKind.MANUS -> {
                    ActionPill(stringResource(Res.string.ai_paste), { phone.paste()?.let { key = it.trim() } }, quiet = true)
                    ActionPill(stringResource(Res.string.ai_get_key), { phone.browse(MANUS_KEYS) }, quiet = true)
                }
                AgentKind.HERMES, AgentKind.CHAT, AgentKind.DOT -> Unit
            }
            Spacer(Modifier.weight(1f))
            val ready = when (kind) {
                AgentKind.OPENCLAW -> code.isNotBlank()
                AgentKind.HERMES -> address.isNotBlank() && key.isNotBlank()
                AgentKind.CHAT -> address.isNotBlank()
                AgentKind.MANUS -> key.isNotBlank()
                AgentKind.DOT -> problem != null
            }
            if (kind == AgentKind.DOT && problem == AgentError.Why.SIGN_IN) ActionPill(stringResource(Res.string.mcp_sign_in), { signedIn = false })
            else ActionPill(stringResource(if (problem != null) Res.string.try_again else Res.string.mcp_connect), ::connect, enabled = ready && !busy)
        }
    }
}

/** The gateway holds this phone until its owner runs [command]. */
@Composable
private fun ColumnScope.Approve(command: String, onCancel: () -> Unit) {
    SheetTitle(stringResource(Res.string.agent_approve_title))
    SheetBody {
        CommandLine(command)
        Row(Modifier.padding(horizontal = 32.dp).padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Spinner()
            Text(stringResource(Res.string.agent_waiting), style = Visor.type.label, color = Visor.colors.textSecondary, modifier = Modifier.padding(start = 10.dp))
        }
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = SIDE).padding(top = 16.dp), horizontalArrangement = Arrangement.End) {
        ActionPill(stringResource(Res.string.cancel), onCancel, quiet = true)
    }
}

/** A command to run on the computer the agent is on, with Copy. */
@Composable
private fun CommandLine(command: String) {
    val phone = LocalAssistantPhone.current
    var copied by remember(command) { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(start = 32.dp, end = SIDE, top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) { KeyLine(command) }
        ActionPill(stringResource(if (copied) Res.string.mcp_copied else Res.string.meta_ai_copy), { phone.copy(command); copied = true }, Modifier.padding(start = 12.dp), quiet = true)
    }
}
