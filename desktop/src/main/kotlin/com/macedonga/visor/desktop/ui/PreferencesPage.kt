package com.macedonga.visor.desktop.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.macedonga.visor.core.design.Visor
import com.macedonga.visor.core.link.LinkState
import com.macedonga.visor.core.link.Peer
import com.macedonga.visor.core.link.Refusal
import com.macedonga.visor.desktop.App
import com.macedonga.visor.desktop.Assist
import com.macedonga.visor.desktop.Auto
import com.macedonga.visor.desktop.Automation
import com.macedonga.visor.desktop.Autostart
import com.macedonga.visor.desktop.Choices
import com.macedonga.visor.desktop.Did
import com.macedonga.visor.desktop.LANGUAGES
import com.macedonga.visor.desktop.Os
import com.macedonga.visor.desktop.Platform
import com.macedonga.visor.desktop.SYSTEM_LANGUAGE
import com.macedonga.visor.desktop.T
import com.macedonga.visor.desktop.WRITTEN
import com.macedonga.visor.desktop.fill
import com.macedonga.visor.desktop.speak
import com.macedonga.visor.desktop.title
import com.macedonga.visor.desktop.update.Release
import com.macedonga.visor.desktop.update.Updates
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** The places of the Preferences page: the page, and the two it opens. */
enum class Corner { MAIN, SHORTCUTS, LICENCES }

/**
 * This computer's side: how Visor lives on it, where imports go, the phone it is linked with, what Visor is and where
 * it comes from, and the file to send when something broke.
 */
@Composable
fun Preferences(app: App, corner: Corner, onCorner: (Corner) -> Unit) {
    // Back from a place it opened, the page stands where it was left.
    val scroll = rememberScrollState()
    Crossfade(corner, animationSpec = tween(150)) { shown ->
        when (shown) {
            Corner.MAIN -> Main(app, scroll, onCorner)
            Corner.SHORTCUTS -> Shortcuts { onCorner(Corner.MAIN) }
            Corner.LICENCES -> Licences { onCorner(Corner.MAIN) }
        }
    }
}

@Composable
private fun Main(app: App, scroll: ScrollState, onCorner: (Corner) -> Unit) {
    val choices by app.prefs.value.collectAsState()
    Page(T.preferences, scroll = scroll) {
        Living(app, choices)
        SectionLabel(T.importSection)
        Importing(app, choices)
        SectionLabel(T.assistantGroup)
        Assisting(app, choices)
        PhoneRows(app)
        SectionLabel(T.thisComputer)
        Computer(app)
        SectionLabel("Visor")
        About(app, choices, onCorner)
        SectionLabel(T.diagnostics)
        Diagnosing(app, choices)
    }
}

/** What a row holds, where [RowFrame]'s own grey words will not do: a colour that says something, or an address. */
@Composable
private fun Value(text: String, color: Color = Visor.colors.textSecondary, mono: Boolean = false) {
    Text(text, style = if (mono) MONO else Visor.type.body, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable
private fun Living(app: App, choices: Choices) {
    // The system's own list says whether Visor opens when the person signs in: read each time this page is opened.
    var start by remember { mutableStateOf(Autostart.read()) }
    var startMissed by remember { mutableStateOf(false) }
    fun starts(on: Boolean, hidden: Boolean) {
        startMissed = !Autostart.write(on, hidden)
        start = Autostart.read()
    }
    Rows(
        if (Autostart.possible) {
            { RowFrame(T.openAtLogin, problem = T.notSaved.takeIf { startMissed }) { Toggle(start.on, { on -> starts(on, start.hidden) }) } }
        } else null,
        if (Autostart.possible && start.on) {
            { RowFrame(T.noWindow) { Toggle(start.hidden, { hidden -> starts(true, hidden) }) } }
        } else null,
        { RowFrame(T.background) { Toggle(choices.stays, { on -> app.prefs.change { it.copy(stays = on) } }) } },
        {
            RowFrame(T.language) {
                // Each language by its own name, so it is found by someone who cannot read the one on show.
                Choice(listOf("" to T.systemLanguage.fill(SYSTEM_LANGUAGE)) + LANGUAGES, choices.language.orEmpty(), enabled = true, max = 220.dp) { picked ->
                    val language = picked.ifEmpty { null }
                    app.prefs.change { it.copy(language = language) }
                    speak(language)
                }
            }
        },
    )
}

@Composable
private fun Importing(app: App, choices: Choices) {
    val folder = app.prefs.folder
    Rows(
        {
            // The folder's own name is what tells it; the whole of where it is comes to a pointer that rests.
            Hint(folder.path) {
                RowFrame(T.folder) {
                    // A drive that is not plugged in, a share that is away: said here, before an import fails on it.
                    if (folder.isDirectory || !folder.exists() && folder.parentFile?.isDirectory == true) Value(folder.name.ifEmpty { folder.path })
                    else Value(T.notAvailable, Visor.colors.signal)
                    Pill(T.open, { Platform.show(folder) }, Modifier.padding(start = 12.dp), quiet = true, small = true)
                    Pill(T.choose, { pickFolder(folder)?.let { picked -> app.prefs.change { it.copy(folder = picked.path) } } }, Modifier.padding(start = 8.dp), quiet = true, small = true)
                }
            }
        },
        { RowFrame(T.autoImport) { Toggle(choices.autoImport, { on -> app.prefs.change { it.copy(autoImport = on) } }) } },
        { RowFrame(T.originals) { Toggle(choices.originals, { on -> app.prefs.change { it.copy(originals = on) } }) } },
    )
}

/** The phone this computer is linked with: how the link is, which Visor runs there, where it answered, since when. */
/** What the glasses' assistant may do on this computer, each kind with its switch, and what it did. */
@Composable
private fun Assisting(app: App, choices: Choices) {
    val state by app.assist.state.collectAsState()
    val done by app.assist.done.collectAsState()
    val list by app.automations.list.collectAsState()
    var open by remember { mutableStateOf(false) }
    val off = !choices.assistant
    fun kind(key: String, title: String): @Composable () -> Unit = {
        RowFrame(title, locked = off) {
            Toggle(key !in choices.assistantOff, { on -> app.prefs.change { it.copy(assistantOff = if (on) it.assistantOff - key else it.assistantOff + key) } }, locked = off)
        }
    }
    val asked = list.filter { one -> one.triggers.any { it.kind == Auto.ASSISTANT } }
    Rows(
        {
            val problem = when (state) {
                Assist.State.Old -> T.updatePhone
                is Assist.State.Refused -> T.notDone
                else -> null
            }
            RowFrame(T.assistantMaster, problem = problem.takeIf { !off }) { Toggle(choices.assistant, { on -> app.prefs.change { it.copy(assistant = on) } }) }
        },
        kind(Assist.GROUP_OPEN, T.toolOpen),
        kind(Assist.GROUP_MEDIA, T.toolMedia),
        kind(Assist.GROUP_TEXT, T.toolText),
        kind(Assist.GROUP_CAPTURES, T.toolCaptures),
        kind(Assist.GROUP_LIVE, T.toolLive),
        kind(Assist.GROUP_POWER, T.toolPower),
        kind(Assist.READ, T.toolRead),
        // The person's automations that the assistant may ask for: the switch is the automation's own.
        *asked.map<Automation, @Composable () -> Unit> { one ->
            { RowFrame(title(one), locked = off) { Toggle(one.on, { on -> app.automations.put(one.copy(on = on, paused = false)) }, locked = off) } }
        }.toTypedArray(),
        {
            RowFrame(T.lastActions, onClick = ({ open = !open }).takeIf { done.isNotEmpty() }, value = done.firstOrNull()?.let { ago(it.at) }) {
                if (done.isNotEmpty()) {
                    Icon(Icons.ChevronDown, null, Modifier.padding(start = 8.dp).size(16.dp).graphicsLayer { rotationZ = if (open) 180f else 0f }, tint = Visor.colors.textTertiary)
                }
            }
        },
        *(if (open) done else emptyList()).map<Did, @Composable () -> Unit> { did ->
            {
                val said = when {
                    did.tool.startsWith(Assist.RUN) -> T.didAutomation
                    else -> when (did.tool) {
                        Assist.LINK -> T.didLink
                        Assist.APP -> T.didApp
                        Assist.FIND -> T.didFind
                        Assist.FILE -> T.didFile
                        Assist.SHOW -> T.didShow
                        Assist.BRING -> T.didImport
                        Assist.MEDIA -> T.toolMedia
                        Assist.COPY -> T.didCopy
                        Assist.TYPE -> T.didType
                        Assist.NOTICE -> T.didNotify
                        Assist.LOCK -> T.didLock
                        Assist.SLEEP -> T.didSleep
                        Assist.LIVE -> T.toolLive
                        Assist.READ_CLIPBOARD -> T.didRead
                        else -> did.tool
                    }
                }
                RowFrame(said, problem = T.notDone.takeIf { !did.ok }, value = listOf(did.about, ago(did.at)).filter { it.isNotEmpty() }.joinToString(" · "))
            }
        }.toTypedArray(),
    )
}

@Composable
private fun PhoneRows(app: App) {
    val state by app.phone.state.collectAsState()
    val phone: Peer = when (val s = state) {
        is LinkState.Connected -> s.phone
        is LinkState.Searching -> s.phone
        is LinkState.Refused -> s.phone
        // No phone, no section: the window is on the code then.
        LinkState.Unlinked -> return
    }
    val asking = held(app.link.asking.collectAsState().value)
    val connected = state is LinkState.Connected
    val refusal = (state as? LinkState.Refused)?.refusal?.code.takeIf { !asking }
    val looking = !connected && (asking || (state is LinkState.Searching && !away(state)))
    var unlinking by remember { mutableStateOf(false) }
    val unlink = rememberPending()
    // Where it answers now, else where it last did, without the door's number: that one is always the same.
    val address = (state as? LinkState.Connected)?.session?.address?.hostString
        ?: phone.addresses.firstOrNull()?.let { if (it.startsWith("[")) it.substringAfter('[').substringBefore(']') else it.substringBeforeLast(':') }

    SectionLabel(T.phone)
    Rows(
        {
            RowFrame(if (unlinking) T.unlinkAsk.fill(phone.name) else phone.name) {
                if (unlinking) {
                    Pill(T.cancel, { unlinking = false }, quiet = true, small = true, enabled = !unlink.busy)
                    Pill(T.unlink, { unlink.run { app.link.unlink() } }, Modifier.padding(start = 8.dp), small = true, busy = unlink.busy)
                } else {
                    if (looking) Spinner(14.dp, Visor.colors.textSecondary)
                    Box(Modifier.padding(start = if (looking) 8.dp else 0.dp)) {
                        when {
                            connected -> Value(T.phoneLinked)
                            looking -> Value(T.looking)
                            refusal == Refusal.PHONE_TOO_OLD -> Value(T.updatePhone, Visor.colors.signal)
                            refusal == Refusal.DESKTOP_TOO_OLD -> Value(T.updateThis, Visor.colors.signal)
                            refusal != null -> Value(T.refusedShort, Visor.colors.signal)
                            else -> Value(T.unreachable)
                        }
                    }
                    Pill(T.unlink, { unlinking = true }, Modifier.padding(start = 12.dp), quiet = true, small = true)
                }
            }
        },
        if (phone.app.isNotEmpty()) {
            { RowFrame(T.visorOnPhone) { Value(phone.app, if (refusal == Refusal.PHONE_TOO_OLD) Visor.colors.signal else Visor.colors.textSecondary) } }
        } else null,
        if (address != null) {
            { RowFrame(T.address) { Value(address, if (connected) Visor.colors.textSecondary else Visor.colors.textTertiary, mono = true) } }
        } else null,
        if (phone.added > 0) {
            { RowFrame(T.linkedSince, value = dayWords(phone.added)) }
        } else null,
    )
}

@Composable
private fun Computer(app: App) {
    var size by remember { mutableStateOf<Long?>(null) }
    var stuck by remember { mutableStateOf(false) }
    val clearing = rememberPending()
    LaunchedEffect(Unit) { size = app.cached() }
    val measuring = late(size == null)
    Rows(
        { RowFrame(T.computerNameRow, value = Platform.computerName) },
        {
            Hint(app.dir.path) {
                RowFrame(T.dataFolder, value = app.dir.name) {
                    Pill(T.open, { Platform.show(app.dir) }, Modifier.padding(start = 12.dp), quiet = true, small = true)
                }
            }
        },
        {
            RowFrame(T.cache, problem = T.notCleared.takeIf { stuck }, value = size?.let { if (it < 1024) "0 KB" else sizeWords(it) }) {
                if (measuring) Spinner(14.dp, Visor.colors.textSecondary)
                // No asking first: all of it can be made again.
                Pill(
                    T.clearCache,
                    {
                        clearing.run {
                            stuck = !app.emptyCaches()
                            size = app.cached()
                        }
                    },
                    Modifier.padding(start = 12.dp), quiet = true, small = true, busy = clearing.busy, enabled = (size ?: 0) >= 1024,
                )
            }
        },
    )
}

@Composable
private fun About(app: App, choices: Choices, onCorner: (Corner) -> Unit) {
    val release by app.updates.available.collectAsState()
    Rows(
        { Version(app, release) },
        { RowFrame(T.autoCheck) { Toggle(choices.autoCheck, { on -> app.prefs.change { it.copy(autoCheck = on) } }) } },
        { Outside(T.website, "visor.macedonga.com", "https://visor.macedonga.com") },
        { Outside(T.sourceCode, "github.com/macedonga/visor", SOURCE) },
        { Outside(T.releaseNotes, null, "$SOURCE/releases") },
        { Inside(T.shortcuts) { onCorner(Corner.SHORTCUTS) } },
        { Inside(T.licences) { onCorner(Corner.LICENCES) } },
    )
}

/** The version, the way to ask for a newer one, and what that came to. */
@Composable
private fun Version(app: App, release: Release?) {
    val checking = rememberPending()
    var checked by remember { mutableStateOf<Updates.Checked?>(null) }
    RowFrame(T.version, problem = T.checkFailed.takeIf { checked == Updates.Checked.FAILED }, value = listOfNotNull(Platform.version, T.upToDate.takeIf { checked == Updates.Checked.CURRENT }).joinToString(" · ")) {
        when {
            release != null -> Pill(T.updateTo.fill(release.version), { Platform.browse(release.page) }, Modifier.padding(start = 12.dp), small = true)
            app.updates.checks -> Pill(T.check, { checking.run { checked = app.updates.ask() } }, Modifier.padding(start = 12.dp), quiet = true, small = true, busy = checking.busy)
        }
    }
}

/** A row that leaves the app for the browser: where it goes as its words, and the mark of a way out. */
@Composable
private fun Outside(title: String, shown: String?, address: String) {
    var missed by remember { mutableStateOf(false) }
    RowFrame(title, problem = T.notOpened.takeIf { missed }, onClick = { missed = !Platform.browse(address) }, value = shown) {
        Icon(Icons.Out, null, Modifier.padding(start = 10.dp).size(14.dp), tint = Visor.colors.textTertiary)
    }
}

/** A row that opens a place of this page. */
@Composable
private fun Inside(title: String, onOpen: () -> Unit) {
    RowFrame(title, onClick = onOpen) { Icon(Icons.Chevron, null, Modifier.size(16.dp), tint = Visor.colors.textTertiary) }
}

/** What to send when something broke: the log with its details for a day, the file, and the way to the report. */
@Composable
private fun Diagnosing(app: App, choices: Choices) {
    val detailed = choices.detailedUntil > rememberNow()
    val saved by app.diagnostics.saved.collectAsState()
    val saving = rememberPending()
    val reporting = rememberPending()
    var missed by remember { mutableStateOf(false) }
    // The report's address, when the browser did not take it: the person can carry it there.
    var unopened by remember { mutableStateOf<String?>(null) }
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(0) }
    LaunchedEffect(copied) {
        if (copied > 0) {
            delay(1_500)
            copied = 0
        }
    }
    Rows(
        {
            RowFrame(T.detailedLog, value = untilWords(choices.detailedUntil).takeIf { detailed }) {
                Toggle(detailed, { on -> app.detail(on) }, Modifier.padding(start = 12.dp))
            }
        },
        {
            RowFrame(T.diagnosticsFile, problem = T.notSaved.takeIf { missed }, value = saved?.let { T.savedAt.fill(timeWords(it)) }) {
                Pill(
                    T.save,
                    {
                        saving.run {
                            val file = app.diagnostics.save()
                            missed = file == null
                            if (file != null) Platform.reveal(file)
                        }
                    },
                    Modifier.padding(start = 12.dp), quiet = true, small = true, busy = saving.busy, enabled = !reporting.busy,
                )
            }
        },
        {
            RowFrame(T.reportProblem, problem = T.browserNotOpened.takeIf { unopened != null }) {
                unopened?.let { address ->
                    Pill(if (copied > 0) T.copied else T.copyLink, {
                        clipboard.setText(AnnotatedString(address))
                        copied++
                    }, Modifier.padding(end = 8.dp), quiet = true, small = true, other = T.copied)
                }
                // The file first, shown where it was put, then the form it is dragged onto.
                Pill(
                    T.report,
                    {
                        reporting.run {
                            val file = app.diagnostics.save()
                            missed = file == null
                            if (file != null) {
                                Platform.reveal(file)
                                val address = app.diagnostics.report()
                                unopened = address.takeIf { !Platform.browse(it) }
                            }
                        }
                    },
                    small = true, busy = reporting.busy, enabled = !saving.busy,
                )
            }
        },
    )
}

/** Every key the app answers to, by where it answers. */
@Composable
private fun Shortcuts(onBack: () -> Unit) {
    val mac = Platform.os == Os.MAC
    Page(T.shortcuts, back = onBack) {
        Keys(
            T.pagesGroup, top = 0.dp,
            T.home to chord("1"), T.gallery to chord("2"), T.live to chord("3"), T.settings to chord("4"), T.about to chord("5"),
            T.automations to chord("6"), T.api to chord("7"), T.preferences to chord(","), T.shortcuts to "F1",
        )
        Keys(
            T.windowGroup, top = Frame.SECTION,
            T.fullScreen to if (mac) "⌃⌘F" else "F11", T.refreshAll to chord("R"), T.back to "Alt+←", T.closeWindow to chord("W"), T.quit to chord("Q"),
        )
        Keys(
            T.gallery, top = Frame.SECTION,
            T.selectAll to chord("A"), T.larger to chord("+"), T.smaller to chord("−"), T.details to "I", T.fullScreen to "F",
            T.previous to "←", T.next to "→", T.play to "Space", T.mute to "M",
        )
        Keys(T.settings, top = Frame.SECTION, T.search to chord("F"))
        Keys(
            T.automations, top = Frame.SECTION,
            T.autoNew to chord("N"), T.save to chord("S"), T.autoTry to chord("Enter"), T.undo to chord("Z"), T.redo to if (mac) "⇧⌘Z" else chord("Y"),
        )
    }
}

@Composable
private fun Keys(title: String, top: androidx.compose.ui.unit.Dp, vararg keys: Pair<String, String>) {
    SectionLabel(title, top = top)
    Card {
        keys.forEachIndexed { i, (what, key) ->
            if (i > 0) Hairline()
            RowFrame(what, value = key)
        }
    }
}

/** What Visor is built from, and the words each of those comes under. Nothing is fetched: the words are in the app. */
@Composable
private fun Licences(onBack: () -> Unit) {
    val list = remember { resource("index.txt").orEmpty().lines().mapNotNull { line -> line.split('|').takeIf { it.size == 3 } } }
    var open by remember { mutableStateOf<Int?>(null) }
    Page(T.licences, back = onBack) {
        Card {
            list.forEachIndexed { i, (name, licence, file) ->
                if (i > 0) Hairline()
                RowFrame(name, onClick = { open = if (open == i) null else i }, value = licence) {
                    val turn = if (open == i) 90f else 0f
                    Icon(Icons.Chevron, null, Modifier.padding(start = 10.dp).size(16.dp).graphicsLayer { rotationZ = turn }, tint = Visor.colors.textTertiary)
                }
                AnimatedVisibility(open == i, enter = expandVertically(tween(200)) + fadeIn(tween(200)), exit = shrinkVertically(tween(160)) + fadeOut(tween(120))) {
                    val words = remember(file) { resource(file).orEmpty() }
                    Box(Modifier.fillMaxWidth().background(Visor.colors.surface).heightIn(max = 320.dp).verticalScroll(rememberScrollState()).padding(16.dp)) {
                        Text(words, style = MONO.copy(fontSize = 12.sp, lineHeight = 17.sp), color = Visor.colors.textSecondary)
                    }
                }
            }
        }
    }
}

private fun resource(name: String): String? = Corner::class.java.getResourceAsStream("/licences/$name")?.use { it.readBytes().toString(Charsets.UTF_8) }

private const val SOURCE = "https://github.com/macedonga/visor"

private fun timeWords(at: Long): String = Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(WRITTEN))

// The month in full: a row has the room, and "20 dic 2026" reads as a stamp.
private fun dayWords(at: Long): String = Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG).withLocale(WRITTEN))

// When the details end: the hour, and that it is tomorrow's when it is.
private fun untilWords(at: Long): String {
    val day = Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()).toLocalDate()
    return (if (day == LocalDate.now()) T.untilTime else T.untilTomorrow).fill(timeWords(at))
}
