package com.macedonga.visor.link

import android.Manifest
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.macedonga.visor.R
import com.macedonga.visor.core.design.Visor
import com.macedonga.visor.core.link.LinkCode
import com.macedonga.visor.core.link.Peer
import com.macedonga.visor.core.media.localNetworkAllowed
import com.macedonga.visor.core.media.localNetworkPermissions
import com.macedonga.visor.settings.ActionPill
import com.macedonga.visor.settings.ConfirmSheet
import com.macedonga.visor.settings.Footnote
import com.macedonga.visor.settings.RowFrame
import com.macedonga.visor.settings.Rows
import com.macedonga.visor.settings.SettingsPage
import com.macedonga.visor.settings.Spinner
import com.macedonga.visor.settings.WidePill
import com.macedonga.visor.settings.openAppPage
import com.macedonga.visor.ui.allows
import com.macedonga.visor.ui.rememberHaptics
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

@HiltViewModel
class ComputersModel @Inject constructor(val door: DesktopDoor) : ViewModel() {
    private val _problem = MutableStateFlow<Int?>(null)

    /** Why the last try did not link, as a string resource. */
    val problem: StateFlow<Int?> = _problem.asStateFlow()

    private var expected: String? = null

    // The code the person said yes to, kept while Android asks for the local network.
    private var held: LinkCode? = null

    init {
        viewModelScope.launch {
            var was = false
            door.waiting.collect { now ->
                // The wait ended and the computer is not in the list: it never reached the phone.
                val missed = expected?.takeIf { was && !now }?.let { id -> door.computers.value.none { it.id == id } } == true
                if (missed) _problem.value = R.string.computers_no_answer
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

    /** Keeps [code] for [acceptHeld]: its sheet is gone by the time Android answers. */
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

    fun say(problem: Int?) {
        _problem.value = problem
    }
}

/** The computers Visor is linked with, and the way to link one more: read the code it shows. */
@Composable
fun ComputersScreen(model: ComputersModel = hiltViewModel()) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val haptics = rememberHaptics()
    val computers by model.door.computers.collectAsStateWithLifecycle()
    val connected by model.door.connected.collectAsStateWithLifecycle()
    val asked by model.door.asked.collectAsStateWithLifecycle()
    val waiting by model.door.waiting.collectAsStateWithLifecycle()
    val blocked by model.door.blocked.collectAsStateWithLifecycle()
    val problem by model.problem.collectAsStateWithLifecycle()
    var scanning by rememberSaveable { mutableStateOf(false) }
    var leaving by remember { mutableStateOf<Peer?>(null) }

    LaunchedEffect(Unit) { model.door.linked.collect { haptics.done() } }

    val askCamera = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        when {
            granted -> scanning = true
            // Refused for good: only the system's page can turn it back on.
            activity?.shouldShowRequestPermissionRationale(Manifest.permission.CAMERA) == false -> openAppPage(context)
            else -> model.say(R.string.computers_camera_denied)
        }
    }
    val askNetwork = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        when {
            localNetworkAllowed(context) -> model.acceptHeld()
            localNetworkPermissions.all { activity?.shouldShowRequestPermissionRationale(it) == false } -> openAppPage(context)
            else -> model.say(R.string.computers_network_denied)
        }
    }

    SettingsPage(
        stringResource(R.string.computers_title),
        light = 0f,
        sheet = {
            asked?.let { code ->
                ConfirmSheet(
                    stringResource(R.string.computers_ask_title), stringResource(R.string.computers_ask_text), stringResource(R.string.computers_ask_confirm),
                    // The sheet dismisses before it confirms, so the answer carries the code itself.
                    onConfirm = {
                        if (localNetworkAllowed(context)) {
                            model.accept(code)
                        } else {
                            model.hold(code)
                            askNetwork.launch(localNetworkPermissions)
                        }
                    },
                    onDismiss = { model.door.decline() },
                )
            }
            leaving?.let { computer ->
                ConfirmSheet(
                    stringResource(R.string.computers_unlink_title, computer.name), null, stringResource(R.string.computers_unlink),
                    onConfirm = {
                        model.door.unlink(computer.id)
                        leaving = null
                    },
                    onDismiss = { leaving = null },
                )
            }
        },
    ) {
        if (computers.isNotEmpty()) item(key = "computers") {
            Rows(computers) { computer ->
                RowFrame(
                    computer.name, onClick = null,
                    sub = if (computer.id in connected) stringResource(R.string.computers_connected) else null,
                ) {
                    ActionPill(stringResource(R.string.computers_unlink), { leaving = computer }, Modifier.padding(start = 12.dp), quiet = true)
                }
            }
        }
        if (waiting) item(key = "waiting") {
            Rows(
                {
                    RowFrame(stringResource(R.string.computers_waiting), onClick = null, leading = { Spinner(Modifier.size(20.dp)) }) {
                        ActionPill(stringResource(R.string.cancel), { model.stopWaiting() }, Modifier.padding(start = 12.dp), quiet = true)
                    }
                },
            )
        }
        item(key = "link") {
            WidePill(
                stringResource(R.string.computers_link),
                onClick = {
                    model.say(null)
                    if (context.allows(Manifest.permission.CAMERA)) scanning = true else askCamera.launch(Manifest.permission.CAMERA)
                },
                Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = if (computers.isEmpty() && !waiting) 0.dp else 20.dp),
                quiet = computers.isNotEmpty(),
            )
        }
        val trouble = problem ?: R.string.computers_port_taken.takeIf { blocked }
        if (trouble != null) item(key = "problem") { Footnote(stringResource(trouble), Visor.colors.signal) }
        else if (computers.isEmpty() && !waiting) item(key = "get") { Footnote(stringResource(R.string.computers_get)) }
    }

    if (scanning) {
        BackHandler { scanning = false }
        CodeScanner(
            onRead = { text -> model.door.read(text).also { if (it) scanning = false } },
            onClose = { scanning = false },
        )
    }
}
