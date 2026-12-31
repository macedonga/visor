package com.macedonga.visor.computers

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.macedonga.visor.core.design.Visor
import com.macedonga.visor.core.link.Link
import com.macedonga.visor.core.link.LinkCode
import com.macedonga.visor.core.link.Peer
import com.macedonga.visor.res.Res
import com.macedonga.visor.res.cancel
import com.macedonga.visor.res.computers_ask_confirm
import com.macedonga.visor.res.computers_ask_text
import com.macedonga.visor.res.computers_ask_title
import com.macedonga.visor.res.computers_connected
import com.macedonga.visor.res.computers_empty_text
import com.macedonga.visor.res.computers_empty_title
import com.macedonga.visor.res.computers_get
import com.macedonga.visor.res.computers_link
import com.macedonga.visor.res.computers_no_answer
import com.macedonga.visor.res.computers_port_taken
import com.macedonga.visor.res.computers_title
import com.macedonga.visor.res.computers_unlink
import com.macedonga.visor.res.computers_unlink_title
import com.macedonga.visor.res.computers_waiting
import com.macedonga.visor.settings.ActionPill
import com.macedonga.visor.settings.ConfirmSheet
import com.macedonga.visor.settings.Footnote
import com.macedonga.visor.settings.RowFrame
import com.macedonga.visor.settings.Rows
import com.macedonga.visor.settings.SettingsPage
import com.macedonga.visor.settings.Spinner
import com.macedonga.visor.settings.WidePill
import com.macedonga.visor.ui.VisorIcons
import com.macedonga.visor.ui.asHeading
import com.macedonga.visor.ui.rememberHaptics
import com.macedonga.visor.ui.stringResource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.StringResource

/** A phone's door for Visor on a computer, as the Computers page works it. */
interface ComputerDoor {
    /** The linked computers. */
    val computers: StateFlow<List<Peer>>

    /** The ids of the ones connected now. */
    val connected: StateFlow<Set<String>>

    /** A code that was read, until the person says whether to link its computer. */
    val asked: StateFlow<LinkCode?>

    /** True while the phone waits for the computer whose code it read. */
    val waiting: StateFlow<Boolean>

    /** The door's port is taken by something else on the phone. */
    val blocked: StateFlow<Boolean>

    /** A computer that just linked. */
    val linked: SharedFlow<Peer>

    /** Takes a scanned code or an opened link. False when it is not a computer's code. */
    fun read(text: String): Boolean

    /** The person said yes to [code]: its computer may link for the next two minutes. */
    fun accept(code: LinkCode)
    fun decline()
    fun stopWaiting()
    fun unlink(id: String)
}

/** The Computers page's own memory over [door]: why the last try did not link, and a code held while the phone asks for the network. */
class ComputersPageModel(val door: ComputerDoor, scope: CoroutineScope) {
    private val _problem = MutableStateFlow<StringResource?>(null)

    /** Why the last try did not link. */
    val problem: StateFlow<StringResource?> = _problem.asStateFlow()

    private var expected: String? = null

    // The code the person said yes to, kept while the phone asks for the local network.
    private var held: LinkCode? = null

    init {
        scope.launch {
            var was = false
            door.waiting.collect { now ->
                // The wait ended and the computer is not in the list: it never reached the phone.
                val missed = expected?.takeIf { was && !now }?.let { id -> door.computers.value.none { it.id == id } } == true
                if (missed) _problem.value = Res.string.computers_no_answer
                if (!now) expected = null
                was = now
            }
        }
    }

    fun accept(code: LinkCode) {
        held = null
        expected = code.computer
        _problem.value = null
        door.accept(code)
    }

    /** Keeps [code] for [acceptHeld]: its sheet is gone by the time the phone answers. */
    fun hold(code: LinkCode) {
        held = code
    }

    fun acceptHeld() {
        held?.let(::accept)
    }

    fun stopWaiting() {
        expected = null
        door.stopWaiting()
    }

    fun say(problem: StringResource?) {
        _problem.value = problem
    }
}

/**
 * The computers Visor is linked with, and the way to link one more: read the code it shows. [onLink] opens the phone's
 * reader, asking for the camera first; [onAccept] links the code the person said yes to, asking for the network first
 * where the phone does.
 */
@Composable
fun ComputersPage(model: ComputersPageModel, onLink: () -> Unit, onAccept: (LinkCode) -> Unit) {
    val haptics = rememberHaptics()
    val computers by model.door.computers.collectAsStateWithLifecycle()
    val connected by model.door.connected.collectAsStateWithLifecycle()
    val asked by model.door.asked.collectAsStateWithLifecycle()
    val waiting by model.door.waiting.collectAsStateWithLifecycle()
    val blocked by model.door.blocked.collectAsStateWithLifecycle()
    val problem by model.problem.collectAsStateWithLifecycle()
    var leaving by remember { mutableStateOf<Peer?>(null) }

    LaunchedEffect(Unit) { model.door.linked.collect { haptics.done() } }

    val empty = computers.isEmpty()
    SettingsPage(
        stringResource(Res.string.computers_title),
        sheet = {
            asked?.let { code ->
                ConfirmSheet(
                    stringResource(Res.string.computers_ask_title), stringResource(Res.string.computers_ask_text), stringResource(Res.string.computers_ask_confirm),
                    // The sheet dismisses before it confirms, so the answer carries the code itself.
                    onConfirm = { onAccept(code) },
                    onDismiss = { model.door.decline() },
                )
            }
            leaving?.let { computer ->
                ConfirmSheet(
                    stringResource(Res.string.computers_unlink_title, computer.name), null, stringResource(Res.string.computers_unlink),
                    onConfirm = {
                        model.door.unlink(computer.id)
                        leaving = null
                    },
                    onDismiss = { leaving = null },
                )
            }
        },
    ) {
        if (empty) item(key = "empty") { NoComputers() }
        else item(key = "computers") {
            Rows(computers) { computer ->
                RowFrame(
                    computer.name, onClick = null,
                    sub = if (computer.id in connected) stringResource(Res.string.computers_connected) else null,
                ) {
                    ActionPill(stringResource(Res.string.computers_unlink), { leaving = computer }, Modifier.padding(start = 12.dp), quiet = true)
                }
            }
        }
        if (waiting) item(key = "waiting") {
            Rows(
                {
                    RowFrame(stringResource(Res.string.computers_waiting), onClick = null, leading = { Spinner(Modifier.size(20.dp)) }) {
                        ActionPill(stringResource(Res.string.cancel), { model.stopWaiting() }, Modifier.padding(start = 12.dp), quiet = true)
                    }
                },
            )
        }
        // With no computer yet the page has one thing to press: the code to read, or the wait to end.
        if (!(empty && waiting)) item(key = "link") {
            WidePill(
                stringResource(Res.string.computers_link),
                onClick = {
                    model.say(null)
                    onLink()
                },
                Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = if (empty) 0.dp else 20.dp),
                quiet = !empty,
            )
        }
        val trouble: (@Composable () -> String)? = problem?.let { { stringResource(it) } }
            ?: if (blocked) ({ stringResource(Res.string.computers_port_taken, Link.PORT.toString()) }) else null
        when {
            trouble != null && empty -> item(key = "problem") { Under(trouble(), Visor.colors.signal) }
            trouble != null -> item(key = "problem") { Footnote(trouble(), Visor.colors.signal) }
            empty && !waiting -> item(key = "get") { Under(stringResource(Res.string.computers_get)) }
        }
    }
}

/** No computer yet: what the page is for, and how one gets here. */
@Composable
private fun NoComputers() {
    val colors = Visor.colors
    Column(
        Modifier.fillMaxWidth().padding(start = 32.dp, end = 32.dp, top = 40.dp, bottom = 30.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.size(64.dp).clip(RoundedCornerShape(20.dp)).background(colors.control), contentAlignment = Alignment.Center) {
            Icon(VisorIcons.Computer, null, Modifier.size(30.dp), tint = colors.textPrimary)
        }
        Text(
            stringResource(Res.string.computers_empty_title), style = Visor.type.title, color = colors.textPrimary, textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 22.dp).asHeading(),
        )
        Text(
            stringResource(Res.string.computers_empty_text), style = Visor.type.body, color = colors.textSecondary, textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 10.dp),
        )
    }
}

/** A line under the page's one button, centred as the words over it are. */
@Composable
private fun Under(text: String, color: Color = Visor.colors.textSecondary) {
    Text(text, style = Visor.type.label, color = color, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(start = 32.dp, end = 32.dp, top = 14.dp))
}
