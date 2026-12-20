package com.macedonga.visor.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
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
import androidx.compose.ui.unit.sp
import com.macedonga.visor.core.design.Visor
import com.macedonga.visor.core.link.LinkState
import com.macedonga.visor.desktop.App
import com.macedonga.visor.desktop.Os
import com.macedonga.visor.desktop.Platform
import com.macedonga.visor.desktop.T
import com.macedonga.visor.desktop.WRITTEN
import com.macedonga.visor.desktop.fill
import kotlinx.coroutines.launch
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import javax.swing.JFileChooser

/**
 * One pair: its numbers as the phone last read them, what it says of itself, and the other pairs the phone knows.
 * [serial] is the pair picked in the rail; null is the pair in use.
 */
@Composable
fun GlassesPage(app: App, serial: String?, onSerial: (String?) -> Unit) {
    val state by app.phone.state.collectAsState()
    val status by app.phone.status.collectAsState()
    val pairs by app.phone.pairs.collectAsState()
    val library by app.phone.library.collectAsState()
    val scope = rememberCoroutineScope()
    val notice = LocalNotice.current
    val clipboard = LocalClipboardManager.current
    val online = state is LinkState.Connected
    var switching by remember { mutableStateOf<String?>(null) }
    val pair = shown(app, serial)
    // What the glasses report is of the pair in use; another pair has what the phone kept of it.
    val s = status?.takeIf { !pair.other && it.paired }
    val number = pair.pair?.serial ?: s?.serial
    // The phone's gallery lists what is still on the glasses too: its newest picture is the last one taken.
    val lastCapture = library?.maxOfOrNull { it.time }?.takeIf { !pair.other }
    fun use(wanted: String) {
        switching = wanted
        scope.launch {
            if (!app.phone.use(wanted)) notice.show(T.noAnswer)
            switching = null
        }
    }

    PageColumn(720.dp) {
        // The model for the pair in use: how it is stands in the rail and in the numbers under. Another pair says how it is.
        PageTitle(pair.name, sub = if (pair.other) pairWords(pair, online) else s?.model ?: pairWords(pair, online)) {
            if (pair.other) pair.pair?.serial?.let { wanted -> Pill(T.connect, { use(wanted) }, enabled = online && switching == null, busy = switching == wanted) }
        }
        LinkTrouble(app, Modifier.padding(bottom = 14.dp))
        if (pair.pair == null && s == null) {
            Text(if (status == null) T.notConnected else T.noGlasses, style = Visor.type.body, color = Visor.colors.textSecondary)
            return@PageColumn
        }
        // Only the numbers there are: an empty tile says nothing.
        val numbers = listOfNotNull<@Composable RowScope.() -> Unit>(
            pair.battery?.let { { Number(T.battery, "$it%", pair.live, low = pair.live && it <= CRITICAL_PERCENT && !pair.charging, charging = pair.charging) } },
            pair.case?.let { { Number(T.caseBattery, "$it%", pair.live, charging = pair.caseCharging) } },
            pair.freeMb?.let { { Number(T.factFree, roomWords(it * 1_048_576L), pair.live) } },
            pair.temperature?.let { { Number(T.factTemperature, temperatureWords(it), pair.live) } },
        )
        if (numbers.isNotEmpty()) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) { numbers.forEach { it() } }
            Gap(32.dp)
        }
        Rows(
            s?.firmware?.let { { Fact(T.firmware, it) } },
            number?.let {
                {
                    // A number that is asked for: a click takes it.
                    RowFrame(T.serial, onClick = {
                        clipboard.setText(AnnotatedString(it))
                        notice.show(T.copied)
                    }) { Text(it, style = Visor.type.body, color = Visor.colors.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                }
            },
            pair.volume?.let { { Fact(T.factVolume, "$it%") } },
            lastCapture?.let { { Fact(T.factLastCapture, ago(it)) } },
        )
        if (pairs.size > 1) {
            SectionLabel(T.pairs)
            Card {
                pairs.forEachIndexed { i, other ->
                    if (i > 0) Hairline()
                    val one = shown(app, other.serial)
                    // Named as on the phone, with how it is; a click puts it on show.
                    RowFrame(one.name, sub = pairWords(one, online), onClick = { onSerial(other.serial.takeIf { !other.active }) }) {
                        if (other.active) Icon(Icons.Check, T.inUse, Modifier.size(18.dp), tint = Visor.colors.textSecondary)
                        else Pill(T.connect, { use(other.serial) }, quiet = true, small = true, enabled = online && switching == null, busy = switching == other.serial)
                    }
                }
            }
        }
    }
}

/** One of a pair's numbers, in the Home's own light figures: as last read while the pair is away, and then quieter. */
@Composable
private fun RowScope.Number(label: String, value: String, live: Boolean, low: Boolean = false, charging: Boolean = false) {
    val ink = if (low) Visor.colors.signal else if (live) Visor.colors.textPrimary else Visor.colors.textSecondary
    Column(Modifier.weight(1f).height(92.dp).clip(RoundedCornerShape(CARD_RADIUS)).background(Visor.colors.raised).padding(16.dp)) {
        Text(label, style = Visor.type.label, color = Visor.colors.textTertiary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.weight(1f))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(value, style = Visor.type.readout.copy(fontSize = 24.sp, lineHeight = 28.sp), color = ink, maxLines = 1)
            if (charging) Icon(Icons.Bolt, T.charging, Modifier.padding(start = 2.dp).size(16.dp), tint = ink)
        }
    }
}

// Room on the glasses, to a tenth: the hundredths change with every photo and say nothing.
private fun roomWords(bytes: Long): String = if (bytes >= 1L shl 30) "%.1f GB".format(WRITTEN, bytes / 1073741824.0) else sizeWords(bytes)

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

    PageColumn(720.dp) {
        PageTitle(T.preferences)
        LinkTrouble(app, Modifier.padding(bottom = 14.dp))
        Column {
            Rows(
                {
                    // One line whatever the folder: its ends say which it is, and the whole of it comes to a pointer that rests.
                    Hint(app.prefs.folder.path) {
                        RowFrame(T.importTo, sub = middle(app.prefs.folder.path, 56)) {
                            Pill(T.openFolder, { Platform.show(app.prefs.folder) }, quiet = true, small = true)
                            Pill(T.choose, { pickFolder(app.prefs.folder)?.let { picked -> app.prefs.change { it.copy(folder = picked.path) } } }, Modifier.padding(start = 8.dp), quiet = true, small = true)
                        }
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

/** [path] with its middle left out when it is longer than [most]: the drive and the last folders are what tell it apart. */
internal fun middle(path: String, most: Int): String {
    if (path.length <= most) return path
    val head = path.take(most / 4).let { it.substring(0, (it.lastIndexOfAny(charArrayOf('\\', '/')) + 1).takeIf { at -> at > 0 } ?: it.length) }
    val tail = path.takeLast(most - head.length - 1).let { it.substring(it.indexOfAny(charArrayOf('\\', '/')).coerceAtLeast(0)) }
    return "$head…$tail"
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
