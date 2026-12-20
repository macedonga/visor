package com.macedonga.visor.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.macedonga.visor.core.design.Visor
import com.macedonga.visor.core.link.LinkState
import com.macedonga.visor.desktop.App
import com.macedonga.visor.desktop.Os
import com.macedonga.visor.desktop.Platform
import com.macedonga.visor.desktop.T
import com.macedonga.visor.desktop.fill
import com.macedonga.visor.kit.protocol.Link
import kotlinx.coroutines.launch
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import javax.swing.JFileChooser

/** What the glasses say of themselves, and the other pairs the phone knows. */
@Composable
fun GlassesPage(app: App) {
    val state by app.phone.state.collectAsState()
    val status by app.phone.status.collectAsState()
    val pairs by app.phone.pairs.collectAsState()
    val library by app.phone.library.collectAsState()
    val scope = rememberCoroutineScope()
    val notice = LocalNotice.current
    val online = state is LinkState.Connected
    var switching by remember { mutableStateOf<String?>(null) }
    // The numbers of the phone's Home, as it last read them.
    val pair = shown(app, null)
    // The phone's gallery lists what is still on the glasses too: its newest picture is the last one taken.
    val lastCapture = library?.maxOfOrNull { it.time }

    PageColumn(680.dp) {
        PageTitle(T.about)
        LinkTrouble(app, Modifier.padding(bottom = 14.dp))
        Column {
            val s = status
            if (s == null || !s.paired) {
                Text(if (s == null) T.notConnected else T.noGlasses, style = Visor.type.body, color = Visor.colors.textSecondary, modifier = Modifier.padding(start = 16.dp))
            } else {
                val there = online && s.link == Link.CONNECTED
                Rows(
                    // The name the phone's Home gives the pair, its own or the frame's.
                    { Fact(T.name, pairName(s.name, pairs.firstOrNull { it.serial == s.serial }?.look)) },
                    s.model?.let { { Fact(T.model, it) } },
                    s.serial?.let { { Fact(T.serial, it) } },
                    s.firmware?.let { { Fact(T.firmware, it) } },
                    s.battery?.takeIf { there }?.let { { Fact(T.battery, "$it%" + if (s.charging == true) " · ${T.charging}" else "") } },
                    s.caseBattery?.takeIf { there }?.let { { Fact(T.caseBattery, "$it%") } },
                    pair.freeMb?.let { { Fact(T.factFree, sizeWords(it * 1_048_576L)) } },
                    pair.volume?.let { { Fact(T.factVolume, "$it%") } },
                    pair.temperature?.let { { Fact(T.factTemperature, temperatureWords(it)) } },
                    lastCapture?.let { { Fact(T.factLastCapture, ago(it)) } },
                )
            }
            if (pairs.size > 1) {
                SectionLabel(T.pairs)
                Card {
                    pairs.forEachIndexed { i, pair ->
                        if (i > 0) Hairline()
                        // Named as on the phone; a pair with a name of its own says its frame under it.
                        RowFrame(pairName(pair.name, pair.look), sub = listOfNotNull(pair.look?.styleName, pair.look?.colorName).joinToString(" · ").ifEmpty { null }?.takeIf { !pair.name.isNullOrBlank() } ?: pair.serial) {
                            if (pair.active) Text(T.inUse, style = Visor.type.label, color = Visor.colors.textSecondary)
                            else Pill(T.use, {
                                switching = pair.serial
                                scope.launch {
                                    if (!app.phone.use(pair.serial)) notice.show(T.noAnswer)
                                    switching = null
                                }
                            }, quiet = true, small = true, enabled = online && switching == null, busy = switching == pair.serial)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Fact(title: String, value: String) {
    RowFrame(title) {
        Text(value, style = Visor.type.body, color = Visor.colors.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** This computer's side: where imports go, what comes on its own, the phone it is linked with, the version. */
@Composable
fun Preferences(app: App) {
    val choices by app.prefs.value.collectAsState()
    val state by app.phone.state.collectAsState()
    val release by app.updates.available.collectAsState()
    val scope = rememberCoroutineScope()
    var unlinking by remember { mutableStateOf(false) }
    val phone = when (val s = state) {
        is LinkState.Connected -> s.phone
        is LinkState.Searching -> s.phone
        is LinkState.Refused -> s.phone
        LinkState.Unlinked -> null
    }

    PageColumn(680.dp) {
        PageTitle(T.preferences)
        LinkTrouble(app, Modifier.padding(bottom = 14.dp))
        Column {
            Rows(
                {
                    RowFrame(T.importTo, sub = app.prefs.folder.path) {
                        Pill(T.openFolder, { Platform.show(app.prefs.folder) }, quiet = true, small = true)
                        Pill(T.choose, { pickFolder(app.prefs.folder)?.let { picked -> app.prefs.change { it.copy(folder = picked.path) } } }, Modifier.padding(start = 8.dp), quiet = true, small = true)
                    }
                },
                { RowFrame(T.autoImport) { Toggle(choices.autoImport, { on -> app.prefs.change { it.copy(autoImport = on) } }) } },
                { RowFrame(T.originals, sub = T.originalsNote) { Toggle(choices.originals, { on -> app.prefs.change { it.copy(originals = on) } }) } },
                { RowFrame(T.background) { Toggle(choices.background, { on -> app.prefs.change { it.copy(background = on) } }) } },
            )
            if (phone != null) {
                SectionLabel(T.phone)
                Rows(
                    {
                        RowFrame(if (unlinking) T.unlinkAsk.fill(phone.name) else phone.name) {
                            if (unlinking) {
                                Pill(T.cancel, { unlinking = false }, quiet = true, small = true)
                                Pill(T.unlink, { scope.launch { app.link.unlink() } }, Modifier.padding(start = 8.dp), small = true)
                            } else {
                                Pill(T.unlink, { unlinking = true }, quiet = true, small = true)
                            }
                        }
                    },
                )
            }
            SectionLabel("Visor")
            Rows(
                {
                    RowFrame(T.version) {
                        Text(Platform.version, style = Visor.type.body, color = Visor.colors.textSecondary)
                        release?.let { new -> Pill(T.updateTo.fill(new.version), { Platform.browse(new.page) }, Modifier.padding(start = 12.dp), small = true) }
                    }
                },
            )
        }
    }
}

/** The system's own folder dialog where Java has one, else Swing's. Blocks until the person answers. */
private fun pickFolder(from: File): File? {
    if (Platform.os == Os.MAC) {
        System.setProperty("apple.awt.fileDialogForDirectories", "true")
        try {
            val dialog = FileDialog(null as Frame?).apply {
                directory = from.parent
                isVisible = true
            }
            return dialog.file?.let { File(dialog.directory, it) }
        } finally {
            System.setProperty("apple.awt.fileDialogForDirectories", "false")
        }
    }
    val chooser = JFileChooser(from.takeIf { it.isDirectory } ?: from.parentFile).apply { fileSelectionMode = JFileChooser.DIRECTORIES_ONLY }
    return if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) chooser.selectedFile else null
}
