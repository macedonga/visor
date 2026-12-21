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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.macedonga.visor.core.design.Visor
import com.macedonga.visor.core.link.LinkState
import com.macedonga.visor.desktop.App
import com.macedonga.visor.desktop.Autostart
import com.macedonga.visor.desktop.Os
import com.macedonga.visor.desktop.Platform
import com.macedonga.visor.desktop.T
import com.macedonga.visor.desktop.WRITTEN
import com.macedonga.visor.desktop.fill
import com.macedonga.visor.desktop.update.Release
import com.macedonga.visor.desktop.update.Updates
import kotlinx.coroutines.delay
import java.awt.FileDialog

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
    val online = state is LinkState.Connected
    val switching = rememberSwitch(app)
    val pair = shown(app, serial)
    // What the glasses report is of the pair in use; another pair has what the phone kept of it.
    val s = status?.takeIf { !pair.other && it.paired }
    val number = pair.pair?.serial ?: s?.serial
    // The phone's gallery lists what is still on the glasses too: its newest picture is the last one taken.
    val lastCapture = library?.maxOfOrNull { it.time }?.takeIf { !pair.other }

    Page(pair.name, phone = app, trailing = {
        if (pair.other) pair.pair?.serial?.let { wanted -> SwitchPill(switching, wanted, online, small = false) }
    }) {
        if (pair.pair == null && s == null) {
            Text(if (status == null) T.notConnected else T.noGlasses, style = Visor.type.body, color = Visor.colors.textSecondary)
            return@Page
        }
        // Only the numbers there are: an empty tile says nothing.
        val numbers = listOfNotNull<@Composable RowScope.() -> Unit>(
            pair.lastBattery?.let { { Number(T.battery, "$it%", pair.live, low = pair.live && it <= CRITICAL_PERCENT && !pair.charging, charging = pair.charging) } },
            pair.lastCase?.let { { Number(T.caseBattery, "$it%", pair.live, charging = pair.caseCharging) } },
            pair.freeMb?.let { { Number(T.factFree, roomWords(it * 1_048_576L), pair.live) } },
            pair.temperature?.let { { Number(T.factTemperature, temperatureWords(it), pair.live) } },
        )
        if (numbers.isNotEmpty()) {
            Row(horizontalArrangement = Arrangement.spacedBy(Frame.GROUP)) { numbers.forEach { it() } }
            Gap(Frame.BLOCK)
        }
        Rows(
            s?.firmware?.let { { RowFrame(T.firmware, value = it) } },
            number?.let { { Copied(T.serial, it) } },
            pair.volume?.let { { RowFrame(T.factVolume, value = "$it%") } },
            lastCapture?.let { { RowFrame(T.factLastCapture, value = ago(it)) } },
        )
        if (pairs.size > 1) {
            SectionLabel(T.pairs)
            Card {
                pairs.forEachIndexed { i, other ->
                    if (i > 0) Hairline()
                    val one = shown(app, other.serial)
                    // Named as on the phone, with how it is where a row's value goes; a click puts it on show.
                    RowFrame(
                        one.name, problem = T.notConnected.takeIf { switching.missed == other.serial },
                        value = if (other.active) T.inUse else pairWords(one, online).takeIf { switching.missed != other.serial },
                        onClick = { onSerial(other.serial.takeIf { !other.active }) },
                    ) {
                        if (!other.active) SwitchPill(switching, other.serial, online, small = true, Modifier.padding(start = 12.dp))
                    }
                }
            }
        }
    }
}

/**
 * A pair being made the one in use. The phone leaves one pair and looks for the other, so it takes a while: the
 * button that asked is busy until that pair is connected or did not come.
 */
class Switch(val pending: Pending, private val app: App) {
    var wanted by mutableStateOf<String?>(null)
        private set
    var missed by mutableStateOf<String?>(null)
        private set

    fun use(serial: String) {
        missed = null
        wanted = serial
        pending.run { if (!app.phone.use(serial)) missed = serial }
    }
}

@Composable
fun rememberSwitch(app: App): Switch {
    val pending = rememberPending()
    return remember { Switch(pending, app) }
}

/** The button that makes [serial] the pair in use: busy while it is asked for, and the way to try again after. */
@Composable
fun SwitchPill(switching: Switch, serial: String, online: Boolean, small: Boolean, modifier: Modifier = Modifier) {
    val busy = switching.pending.busy && switching.wanted == serial
    Pill(
        if (switching.missed == serial) T.tryAgain else T.connect, { switching.use(serial) }, modifier, quiet = small, small = small,
        enabled = online && !switching.pending.busy, busy = busy, other = T.tryAgain,
    )
}

/** A value that is asked for: a click takes it, and the row says it did. */
@Composable
private fun Copied(title: String, value: String) {
    val clipboard = LocalClipboardManager.current
    var taken by remember { mutableStateOf(0) }
    LaunchedEffect(taken) {
        if (taken > 0) {
            delay(1_500)
            taken = 0
        }
    }
    RowFrame(title, value = if (taken > 0) T.copied else value, onClick = {
        clipboard.setText(AnnotatedString(value))
        taken++
    })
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

/** This computer's side: how Visor lives on it, where imports go, the phone it is linked with, the version. */
@Composable
fun Preferences(app: App) {
    val choices by app.prefs.value.collectAsState()
    val state by app.phone.state.collectAsState()
    val release by app.updates.available.collectAsState()
    var unlinking by remember { mutableStateOf(false) }
    val unlink = rememberPending()
    val phone = when (val s = state) {
        is LinkState.Connected -> s.phone
        is LinkState.Searching -> s.phone
        is LinkState.Refused -> s.phone
        LinkState.Unlinked -> null
    }
    // The system's own list says whether Visor opens when the person signs in: read each time this page is opened.
    var start by remember { mutableStateOf(Autostart.read()) }
    var startMissed by remember { mutableStateOf(false) }
    fun starts(on: Boolean, hidden: Boolean) {
        startMissed = !Autostart.write(on, hidden)
        start = Autostart.read()
    }

    Page(T.preferences) {
        Rows(
            if (Autostart.possible) {
                { RowFrame(T.openAtLogin, problem = T.notSaved.takeIf { startMissed }) { Toggle(start.on, { on -> starts(on, start.hidden) }) } }
            } else null,
            if (Autostart.possible && start.on) {
                { RowFrame(T.noWindow) { Toggle(start.hidden, { hidden -> starts(true, hidden) }) } }
            } else null,
            { RowFrame(T.background) { Toggle(choices.stays, { on -> app.prefs.change { it.copy(stays = on) } }) } },
        )
        SectionLabel(T.importSection)
        Rows(
            {
                // The folder's own name is what tells it; the whole of where it is comes to a pointer that rests.
                Hint(app.prefs.folder.path) {
                    RowFrame(T.folder, value = app.prefs.folder.name.ifEmpty { app.prefs.folder.path }) {
                        Pill(T.open, { Platform.show(app.prefs.folder) }, Modifier.padding(start = 12.dp), quiet = true, small = true)
                        Pill(T.choose, { pickFolder(app.prefs.folder)?.let { picked -> app.prefs.change { it.copy(folder = picked.path) } } }, Modifier.padding(start = 8.dp), quiet = true, small = true)
                    }
                }
            },
            { RowFrame(T.autoImport) { Toggle(choices.autoImport, { on -> app.prefs.change { it.copy(autoImport = on) } }) } },
            { RowFrame(T.originals) { Toggle(choices.originals, { on -> app.prefs.change { it.copy(originals = on) } }) } },
        )
        if (phone != null) {
            SectionLabel(T.phone)
            Rows(
                {
                    RowFrame(if (unlinking) T.unlinkAsk.fill(phone.name) else phone.name) {
                        if (unlinking) {
                            Pill(T.cancel, { unlinking = false }, quiet = true, small = true, enabled = !unlink.busy)
                            Pill(T.unlink, { unlink.run { app.link.unlink() } }, Modifier.padding(start = 8.dp), small = true, busy = unlink.busy)
                        } else {
                            Pill(T.unlink, { unlinking = true }, quiet = true, small = true)
                        }
                    }
                },
            )
        }
        SectionLabel("Visor")
        Rows({ Version(app, release) })
    }
}

/** The version, the way to ask for a newer one, and what that came to. */
@Composable
private fun Version(app: App, release: Release?) {
    val checking = rememberPending()
    var checked by remember { mutableStateOf<Updates.Checked?>(null) }
    RowFrame(T.version, problem = T.checkFailed.takeIf { checked == Updates.Checked.FAILED }, value = if (checked == Updates.Checked.CURRENT) T.upToDate else Platform.version) {
        when {
            release != null -> Pill(T.updateTo.fill(release.version), { Platform.browse(release.page) }, Modifier.padding(start = 12.dp), small = true)
            app.updates.checks -> Pill(T.check, { checking.run { checked = app.updates.ask() } }, Modifier.padding(start = 12.dp), quiet = true, small = true, busy = checking.busy)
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
internal fun pickFolder(from: File): File? {
    if (Platform.os == Os.MAC) {
        System.setProperty("apple.awt.fileDialogForDirectories", "true")
        try {
            val dialog = FileDialog(null as java.awt.Frame?).apply {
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
