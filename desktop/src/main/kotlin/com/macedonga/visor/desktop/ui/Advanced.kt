package com.macedonga.visor.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.macedonga.visor.core.design.Visor
import com.macedonga.visor.core.link.LinkState
import com.macedonga.visor.desktop.App
import com.macedonga.visor.desktop.Asked
import com.macedonga.visor.desktop.Automation
import com.macedonga.visor.desktop.Local
import com.macedonga.visor.desktop.Os
import com.macedonga.visor.desktop.Platform
import com.macedonga.visor.desktop.Ran
import com.macedonga.visor.desktop.Serving
import com.macedonga.visor.desktop.T
import com.macedonga.visor.desktop.fill
import kotlinx.coroutines.launch
import java.net.URI
import java.util.UUID

// ----- Automations -----

/** What this computer does when the glasses do something: the list, and the sheet that writes one. */
@Composable
fun AutomationsPage(app: App) {
    val list by app.automations.list.collectAsState()
    val ran by app.automations.ran.collectAsState()
    // The one being written: a new one, or one of the list.
    var editing by remember { mutableStateOf<Automation?>(null) }

    Page(T.automations, phone = app.takeIf { list.isNotEmpty() }, trailing = { Pill(T.autoNew, { editing = Automation(UUID.randomUUID().toString()) }) }) {
        if (list.isEmpty()) {
            SectionLabel(T.autoStart, top = 0.dp)
            Rows(
                *templates().map { (title, made) ->
                    @Composable {
                        RowFrame(title, onClick = { editing = made.copy(id = UUID.randomUUID().toString()) }) {
                            Icon(Icons.Chevron, null, Modifier.size(18.dp), tint = Visor.colors.textTertiary)
                        }
                    }
                }.toTypedArray(),
            )
        } else {
            Rows(
                *list.map { one ->
                    @Composable {
                        val last = ran[one.id]
                        RowFrame(whenWords(one), problem = last?.failure?.let { T.autoFailed.fill(it) }, onClick = { editing = one }) {
                            if (last != null) Text(ago(last.at), style = Visor.type.label, color = Visor.colors.textTertiary, modifier = Modifier.padding(end = 14.dp))
                            Toggle(one.on, { on -> app.automations.put(one.copy(on = on)) })
                        }
                    }
                }.toTypedArray(),
            )
        }
    }
    editing?.let { start ->
        Editor(app, start, fresh = list.none { it.id == start.id }, last = ran[start.id]) { editing = null }
    }
}

@Composable
private fun templates(): List<Pair<String, Automation>> = listOf(
    T.tplImport to Automation("", event = Automation.CAPTURED, action = Automation.IMPORT),
    T.tplBattery to Automation("", event = Automation.BATTERY, level = 20, action = Automation.NOTIFY, text = T.batteryNotice),
    T.tplConnected to Automation("", event = Automation.CONNECTED, action = Automation.NOTIFY, text = T.connectedNotice),
)

private fun whenWords(one: Automation): String = when (one.event) {
    Automation.IMPORTED -> T.whenImported
    Automation.CAPTURED -> T.whenCaptured
    Automation.CONNECTED -> T.whenConnected
    Automation.DISCONNECTED -> T.whenDisconnected
    Automation.BATTERY -> T.whenBattery.fill(one.level)
    Automation.WORN -> T.whenWorn
    Automation.TAKEN_OFF -> T.whenTakenOff
    else -> one.event
}

private fun thenWords(one: Automation): String = when (one.action) {
    Automation.RUN -> T.thenRun.fill(middle(one.text, 56))
    Automation.OPEN -> T.thenOpen.fill(middle(one.text, 56))
    Automation.NOTIFY -> T.thenNotify.fill(one.text)
    // Where it goes, never the whole address: a webhook's address is often its key.
    Automation.WEBHOOK -> T.thenWebhook.fill(runCatching { URI(one.text.trim()).host }.getOrNull() ?: "…")
    Automation.IMPORT -> T.thenImport
    else -> one.action
}

private fun actionWords(action: String): String = when (action) {
    Automation.RUN -> T.actRun
    Automation.OPEN -> T.actOpen
    Automation.NOTIFY -> T.actNotify
    Automation.WEBHOOK -> T.actWebhook
    else -> T.thenImport
}

/** The sheet that writes one automation, tries it, and keeps it. Esc leaves it, Ctrl+Enter keeps it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Editor(app: App, start: Automation, fresh: Boolean, last: Ran?, onClose: () -> Unit) {
    var draft by remember { mutableStateOf(start) }
    // The words with where the cursor is, so a fact goes in where the person is writing.
    var words by remember { mutableStateOf(TextFieldValue(start.text, TextRange(start.text.length))) }
    var result by remember { mutableStateOf(last) }
    var trying by remember { mutableStateOf(false) }
    var output by remember { mutableStateOf(false) }
    var sure by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val focus = remember { FocusRequester() }
    val shape = RoundedCornerShape(16.dp)
    val made = draft.copy(text = words.text)
    val ready = made.action == Automation.IMPORT || made.text.isNotBlank()
    fun save() {
        if (!ready) return
        app.automations.put(made)
        onClose()
    }

    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        val outside = remember { MutableInteractionSource() }
        val inside = remember { MutableInteractionSource() }
        BoxWithConstraints(Modifier.fillMaxSize().clickable(outside, null, onClick = onClose), contentAlignment = Alignment.Center) {
            // Over the page it belongs to, not over the window.
            Column(
                Modifier.offset(x = LocalRail.current / 2).width(560.dp).clip(shape).background(Visor.colors.surface)
                    .border(1.dp, Visor.colors.hairline, shape).clickable(inside, null) {}
                    .onPreviewKeyEvent { event ->
                        if (event.type == KeyEventType.KeyDown && event.key == Key.Enter && (event.isCtrlPressed || event.isMetaPressed)) {
                            save()
                            true
                        } else false
                    }
                    .padding(24.dp),
            ) {
                Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(if (fresh) T.autoTitleNew else T.autoTitleEdit, style = Visor.type.heading, color = Visor.colors.textPrimary, modifier = Modifier.weight(1f))
                    Toggle(draft.on, { draft = draft.copy(on = it) })
                }
                SectionLabel(T.autoWhen, top = 0.dp)
                Rows(
                    { MenuRow(Automation.EVENTS.map { it to whenWords(draft.copy(event = it)) }, draft.event) { draft = draft.copy(event = it) } },
                    if (draft.event == Automation.BATTERY) {
                        { RowFrame(T.autoLevel) { Choice(LEVELS.map { it to "$it%" }, draft.level, true) { draft = draft.copy(level = it) } } }
                    } else null,
                )
                SectionLabel(T.autoThen, top = 20.dp)
                Rows({ MenuRow(Automation.ACTIONS.map { it to actionWords(it) }, draft.action) { draft = draft.copy(action = it) } })
                if (draft.action != Automation.IMPORT) {
                    Field(
                        words, { words = it }, example(draft.action, draft.event), Modifier.fillMaxWidth().padding(top = 10.dp).focusRequester(focus),
                        mono = draft.action != Automation.NOTIFY, tall = true,
                    )
                    FlowRow(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (fact in Automation.facts(draft.event)) {
                            Chip("{$fact}") {
                                val at = words.selection
                                words = TextFieldValue(words.text.replaceRange(at.min, at.max, "{$fact}"), TextRange(at.min + fact.length + 2))
                                focus.requestFocus()
                            }
                        }
                    }
                }
                // Trying it is part of writing it: its answer stands beside the button that asked.
                Row(Modifier.fillMaxWidth().padding(top = 16.dp).heightIn(min = 30.dp), verticalAlignment = Alignment.CenterVertically) {
                    val shown = result
                    Text(
                        shown?.let { it.failure?.let { why -> T.autoFailed.fill(why) } ?: T.autoWorked }.orEmpty(), style = Visor.type.label,
                        color = if (shown?.failure != null) Visor.colors.signal else Visor.colors.textSecondary,
                        maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(start = 2.dp),
                    )
                    if (shown != null && shown.output.isNotEmpty()) {
                        Pill(if (output) T.autoHideOutput else T.autoShowOutput, { output = !output }, Modifier.padding(start = 12.dp), quiet = true, small = true)
                    }
                    Pill(T.autoTry, {
                        trying = true
                        scope.launch {
                            result = app.automations.run(made)
                            trying = false
                        }
                    }, Modifier.padding(start = 8.dp), quiet = true, small = true, enabled = ready, busy = trying)
                }
                result?.takeIf { output && it.output.isNotEmpty() }?.let { said ->
                    SelectionContainer {
                        Text(
                            said.output, style = MONO.copy(fontSize = 12.sp, lineHeight = 17.sp), color = Visor.colors.textSecondary,
                            modifier = Modifier.padding(top = 10.dp).fillMaxWidth().heightIn(max = 126.dp).clip(RoundedCornerShape(8.dp))
                                .background(Visor.colors.raised).verticalScroll(rememberScrollState()).padding(12.dp),
                        )
                    }
                }
                Row(Modifier.fillMaxWidth().padding(top = 24.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (!fresh) {
                        // The first click asks, the second one does.
                        Pill(if (sure) T.deleteConfirm else T.delete, {
                            if (sure) {
                                app.automations.remove(draft.id)
                                onClose()
                            } else sure = true
                        }, quiet = true)
                    }
                    Spacer(Modifier.weight(1f))
                    Pill(T.cancel, onClose, quiet = true)
                    Pill(T.save, ::save, Modifier.padding(start = 8.dp), enabled = ready)
                }
            }
        }
        LaunchedEffect(draft.action) { if (draft.action != Automation.IMPORT) runCatching { focus.requestFocus() } }
    }
}

/** A word that goes into the field where the cursor is. */
@Composable
private fun Chip(text: String, onClick: () -> Unit) {
    val touch = remember { MutableInteractionSource() }
    val hovered by touch.collectIsHoveredAsState()
    Box(
        Modifier.height(24.dp).clip(RoundedCornerShape(6.dp)).background(if (hovered) Visor.colors.control else Visor.colors.raised)
            .hoverable(touch).pointerHoverIcon(PointerIcon.Hand).clickable(touch, null, onClick = onClick).padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = MONO.copy(fontSize = 12.sp), color = Visor.colors.textSecondary, maxLines = 1)
    }
}

// What to write, shown with something this event knows: only a file that landed has a {file}.
private fun example(action: String, event: String): String {
    val fact = "{" + Automation.facts(event).first() + "}"
    return when (action) {
        Automation.RUN -> if (Platform.os == Os.WINDOWS) "powershell -File C:\\scripts\\sync.ps1 \"$fact\"" else "~/bin/sync.sh \"$fact\""
        Automation.OPEN -> if (event == Automation.IMPORTED) "{file}" else "https://example.com"
        Automation.NOTIFY -> T.batteryNotice
        else -> "https://example.com/hook"
    }
}

private val LEVELS = listOf(50, 30, 20, 15, 10, 5)

/** One call to paste, in the shell each system opens: PowerShell has its own way with quotes. `%s` is the token. */
internal fun scriptLine(address: String, powershell: Boolean): String {
    val call = """{"jsonrpc":"2.0","id":1,"method":"glasses.status"}"""
    return if (powershell) "Invoke-RestMethod $address/rpc -Method Post -Headers @{Authorization='Bearer %s'} -Body '$call'"
    else "curl $address/rpc -H \"Authorization: Bearer %s\" -d '$call'"
}

// ----- The API -----

/** The door for other programs on this computer: on or off, how to get in, and what came through. */
@Composable
fun ApiPage(app: App) {
    val choices by app.prefs.value.collectAsState()
    val serving by app.local.state.collectAsState()
    val asked by app.local.asked.collectAsState()
    var renewing by remember { mutableStateOf(false) }
    var porting by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }

    Page(T.api) {
        val busy = serving as? Serving.Busy
        Card {
            RowFrame(T.apiServer, problem = busy?.takeIf { choices.api }?.let { T.portTaken.fill(it.port) }) {
                Toggle(choices.api, { on -> app.prefs.change { it.copy(api = on) } })
            }
        }
        if (!choices.api) return@Page
        val token = app.local.token
        Gap(Frame.BLOCK)
        Rows(
            {
                if (porting || busy != null) {
                    // The port is asked for here, where its address is; and without being asked when it is taken.
                    PortRow(choices.port, onCancel = { porting = false }.takeIf { busy == null }) { port ->
                        app.prefs.change { it.copy(port = port) }
                        porting = false
                    }
                } else {
                    RowFrame(T.apiAddress) {
                        Text(app.local.address, style = MONO, color = Visor.colors.textSecondary)
                        CopyPill({ app.local.address }, Modifier.padding(start = 12.dp))
                        Box {
                            RoundIcon(Icons.More, T.apiChangePort, { menu = true }, Modifier.padding(start = 4.dp), size = 30.dp, tint = Visor.colors.textSecondary)
                            DropdownMenu(menu, { menu = false }, containerColor = Visor.colors.control, shape = RoundedCornerShape(12.dp)) {
                                DropdownMenuItem(
                                    text = { Text(T.apiChangePort, style = Visor.type.label, color = Visor.colors.textPrimary) },
                                    onClick = {
                                        menu = false
                                        porting = true
                                    },
                                    modifier = Modifier.height(34.dp),
                                )
                            }
                        }
                    }
                }
            },
            {
                RowFrame(if (renewing) T.replaceTokenAsk else T.apiToken) {
                    if (renewing) {
                        Pill(T.cancel, { renewing = false }, quiet = true, small = true)
                        Pill(T.replace, {
                            app.local.renew()
                            renewing = false
                        }, Modifier.padding(start = 8.dp), small = true)
                    } else {
                        // Its end tells one from another; the whole of it only ever goes to the clipboard.
                        Text(masked(token), style = MONO, color = Visor.colors.textSecondary)
                        CopyPill({ token }, Modifier.padding(start = 12.dp))
                        Pill(T.replace, { renewing = true }, Modifier.padding(start = 8.dp), quiet = true, small = true)
                    }
                }
            },
        )
        val agents = """
            {
              "mcpServers": {
                "visor": {
                  "type": "http",
                  "url": "${app.local.address}/mcp",
                  "headers": { "Authorization": "Bearer %s" }
                }
              }
            }
        """.trimIndent()
        val scripts = scriptLine(app.local.address, Platform.os == Os.WINDOWS)
        SectionLabel(T.apiForAgents)
        Snippet(agents.format(masked(token))) { agents.format(token) }
        SectionLabel(T.apiForScripts)
        Snippet(scripts.format(masked(token))) { scripts.format(token) }
        SectionLabel(T.apiRecent)
        if (asked.isEmpty()) {
            Card { RowFrame(T.apiNoCalls, ink = Visor.colors.textSecondary) }
        } else {
            val now = clock(true)
            Rows(*asked.map { one -> @Composable { CallRow(one, now) } }.toTypedArray())
        }
    }
}

/** One call: what was asked, by which program, how long it took and when; and why it was refused when it was. */
@Composable
private fun CallRow(one: Asked, now: Long) {
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 16.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(one.what, style = MONO, color = if (one.ok) Visor.colors.textPrimary else Visor.colors.signal, maxLines = 1, overflow = TextOverflow.Ellipsis)
            one.why?.let { Text(it, style = Visor.type.label, color = Visor.colors.signal, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp)) }
        }
        val seconds = ((now - one.at) / 1000).coerceAtLeast(0)
        Text(
            listOfNotNull(one.by, T.milliseconds.fill(one.ms), if (seconds < 5) T.agoNow else if (seconds < 60) T.agoSeconds.fill(seconds) else ago(one.at)).joinToString(" · "),
            style = Visor.type.label, color = Visor.colors.textTertiary, maxLines = 1, modifier = Modifier.padding(start = 12.dp),
        )
    }
}

/** What a program is given to get in, shown with its token hidden; [whole] is all of it, for the clipboard. */
@Composable
private fun Snippet(shown: String, whole: () -> String) {
    Card {
        Box(Modifier.fillMaxWidth()) {
            Text(shown, style = MONO, color = Visor.colors.textSecondary, modifier = Modifier.padding(start = 16.dp, end = 104.dp, top = 14.dp, bottom = 14.dp))
            CopyPill(whole, Modifier.align(Alignment.TopEnd).padding(top = 12.dp, end = 12.dp))
        }
    }
}

/** The port, typed: it is the server's once it is one a program may have. */
@Composable
private fun PortRow(port: Int, onCancel: (() -> Unit)?, onPort: (Int) -> Unit) {
    var text by remember(port) { mutableStateOf(TextFieldValue(port.toString(), TextRange(0, port.toString().length))) }
    val focus = remember { FocusRequester() }
    val typed = text.text.toIntOrNull()?.takeIf { it in 1024..65535 }
    fun done() {
        if (typed != null) onPort(typed)
    }
    RowFrame(T.apiPort) {
        Field(
            text, { text = it.copy(text = it.text.filter(Char::isDigit).take(5)) }, Local.DEFAULT_PORT.toString(),
            Modifier.width(92.dp).focusRequester(focus).onPreviewKeyEvent { event ->
                if (event.key == Key.Enter && event.type == KeyEventType.KeyDown) {
                    done()
                    true
                } else false
            },
            mono = true, inset = true,
        )
        if (onCancel != null) Pill(T.cancel, onCancel, Modifier.padding(start = 12.dp), quiet = true, small = true)
        Pill(T.useThisPort, ::done, Modifier.padding(start = 8.dp), small = true, enabled = typed != null && typed != port)
    }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
}

internal fun masked(token: String): String = "vsr_••••" + token.takeLast(4)
