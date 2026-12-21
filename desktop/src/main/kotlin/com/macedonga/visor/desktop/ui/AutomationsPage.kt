package com.macedonga.visor.desktop.ui

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.zIndex
import com.macedonga.visor.core.design.Visor
import com.macedonga.visor.core.link.LinkState
import com.macedonga.visor.desktop.App
import com.macedonga.visor.desktop.Auto
import com.macedonga.visor.desktop.AutoWords
import com.macedonga.visor.desktop.Automation
import com.macedonga.visor.desktop.Automations
import com.macedonga.visor.desktop.Condition
import com.macedonga.visor.desktop.Mark
import com.macedonga.visor.desktop.Run
import com.macedonga.visor.desktop.Step
import com.macedonga.visor.desktop.T
import com.macedonga.visor.desktop.Trigger
import com.macedonga.visor.desktop.fill
import com.macedonga.visor.desktop.title
import com.macedonga.visor.kit.protocol.GlassesPair
import com.macedonga.visor.kit.protocol.GlassesSetting
import com.macedonga.visor.kit.protocol.SettingKind
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.awt.FileDialog
import java.io.File
import java.time.LocalTime
import java.util.UUID
import kotlin.math.roundToInt

/** A few words that come up at the page's foot and go by themselves; with [action], one thing to do about them. */
private class Said(val text: String, val action: String? = null, val act: (() -> Unit)? = null)

private class Notices {
    var now by mutableStateOf<Said?>(null)

    fun say(text: String, action: String? = null, act: (() -> Unit)? = null) {
        now = Said(text, action, act)
    }
}

/** What this computer does by itself: the list, and the page that writes one. */
@Composable
fun AutomationsPage(app: App) {
    val list by app.automations.list.collectAsState()
    // The one being written, as it was when it was opened.
    var editing by remember { mutableStateOf<Automation?>(null) }
    val notices = remember { Notices() }
    Box(Modifier.fillMaxSize()) {
        Crossfade(editing, animationSpec = tween(160)) { open ->
            if (open == null) Listed(app, list, notices) { editing = it } else Editor(app, open, notices) { editing = null }
        }
        NoticeBar(notices, Modifier.align(Alignment.BottomCenter).padding(bottom = 28.dp))
    }
}

@Composable
private fun NoticeBar(notices: Notices, modifier: Modifier) {
    val now = notices.now
    var last by remember { mutableStateOf(now) }
    if (now != null) last = now
    LaunchedEffect(now) {
        if (now == null) return@LaunchedEffect
        delay(if (now.act != null) 6_000 else 3_200)
        if (notices.now === now) notices.now = null
    }
    Fades(now != null, modifier) {
        val said = last ?: return@Fades
        val shape = RoundedCornerShape(50)
        Row(
            Modifier.height(42.dp).clip(shape).background(Visor.colors.raised).border(1.dp, Visor.colors.hairline, shape)
                .padding(start = 18.dp, end = if (said.action != null) 6.dp else 18.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(said.text, style = Visor.type.body, color = Visor.colors.textPrimary, maxLines = 1)
            if (said.action != null) Pill(said.action, {
                notices.now = null
                said.act?.invoke()
            }, Modifier.padding(start = 14.dp), quiet = true, small = true)
        }
    }
}

// ----- The list -----

@Composable
private fun Listed(app: App, list: List<Automation>, notices: Notices, onOpen: (Automation) -> Unit) {
    val runs by app.automations.runs.collectAsState()
    val running by app.automations.running.collectAsState()
    val state by app.phone.state.collectAsState()
    var menu by remember { mutableStateOf(false) }
    fun fresh(from: Automation = Automation("")) = onOpen(from.copy(id = UUID.randomUUID().toString()))
    KeyLayer { event ->
        if (event.type == KeyEventType.KeyDown && event.isCommand && event.key == Key.N) {
            fresh()
            true
        } else false
    }
    Page(
        T.automations, scrolls = list.isNotEmpty(),
        trailing = {
            Box {
                NewPill { menu = true }
                Menu(menu, { menu = false }, T.autoBlank to { fresh() }, RULE, *templates().map { (name, made) -> name to { fresh(made) } }.toTypedArray(), width = 320.dp)
            }
        },
    ) {
        if (list.isEmpty()) {
            // One grey line in the middle of the room under the title.
            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                if (app.automations.unread) Text(T.autoUnread, style = Visor.type.body, color = Visor.colors.signal)
                else Text(T.autoEmpty, style = Visor.type.body, color = Visor.colors.textSecondary)
            }
            return@Page
        }
        Card {
            list.forEachIndexed { i, one ->
                if (i > 0) Hairline()
                Listing(app, one, runs[one.id]?.firstOrNull { it.state != Mark.SKIPPED }, one.id in running, state is LinkState.Connected) { onOpen(one) }
            }
        }
    }
}

/** The white pill that opens what can be made: a word and a chevron, since it opens a menu. */
@Composable
private fun NewPill(onClick: () -> Unit) {
    val touch = remember { MutableInteractionSource() }
    val hovered by touch.collectIsHoveredAsState()
    Row(
        Modifier.height(38.dp).clip(RoundedCornerShape(50)).background(if (hovered) Color(0xFFE6E6E8) else Visor.colors.textPrimary)
            .hoverable(touch).pointerHoverIcon(PointerIcon.Hand).clickable(touch, null, onClick = onClick).padding(start = 18.dp, end = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(T.autoNew, style = Visor.type.body, color = Visor.colors.canvas, maxLines = 1)
        Icon(Icons.ChevronDown, null, Modifier.padding(start = 6.dp).size(14.dp), tint = Visor.colors.canvas)
    }
}

@Composable
private fun Listing(app: App, one: Automation, last: Run?, running: Boolean, there: Boolean, onOpen: () -> Unit) {
    val touch = remember { MutableInteractionSource() }
    val hovered by touch.collectIsHoveredAsState()
    Box(Modifier.hoverable(touch)) {
        RowFrame(title(one), ink = if (one.on) Visor.colors.textPrimary else Visor.colors.textSecondary, onClick = onOpen) {
            if (hovered && one.steps.isNotEmpty() && !running) {
                RoundIcon(Icons.Play, T.runNow, { app.automations.begin(one, Auto.MANUAL) }, Modifier.padding(end = 10.dp), size = 28.dp, tint = Visor.colors.textSecondary)
            }
            when {
                one.paused -> Text(T.autoPaused, style = Visor.type.label, color = Visor.colors.signal)
                running -> {
                    Spinner(14.dp, Visor.colors.textSecondary)
                    Text(T.autoRunning, style = Visor.type.label, color = Visor.colors.textSecondary, modifier = Modifier.padding(start = 8.dp))
                }
                last?.state == Mark.FAILED -> Text(T.autoFailedShort, style = Visor.type.label, color = Visor.colors.signal)
                one.on && !there && one.triggers.any { it.kind in Auto.GLASSES } -> Text(T.waitingForPhone, style = Visor.type.label, color = Visor.colors.textTertiary)
                last != null -> Text(ago(last.at), style = Visor.type.label, color = Visor.colors.textTertiary)
            }
            Toggle(one.on, { on -> app.automations.put(one.copy(on = on, paused = false)) }, Modifier.padding(start = 14.dp))
        }
    }
}

private fun templates(): List<Pair<String, Automation>> = listOf(
    T.tplImport to Automation("", triggers = listOf(Trigger(Auto.CAPTURED)), steps = listOf(Step(Auto.IMPORT, mapOf("what" to Auto.EVENT)))),
    T.tplBattery to Automation(
        "", triggers = listOf(Trigger(Auto.BATTERY, 20)), cooldown = 3_600,
        steps = listOf(Step(Auto.NOTIFY, mapOf("text" to T.batteryNotice.replace("{battery}", "{trigger.battery}")))),
    ),
    T.tplConnected to Automation("", triggers = listOf(Trigger(Auto.CONNECTED)), steps = listOf(Step(Auto.NOTIFY, mapOf("text" to T.connectedNotice)))),
    T.tplEvening to Automation("", triggers = listOf(Trigger(Auto.DAILY, text = "22:00")), steps = listOf(Step(Auto.IMPORT, mapOf("what" to Auto.NEW)))),
    T.tplStopLive to Automation("", triggers = listOf(Trigger(Auto.TAKEN_OFF)), steps = listOf(Step(Auto.LIVE_STOP))),
    T.tplWeb to Automation(
        "", triggers = listOf(Trigger(Auto.IMPORTED)),
        steps = listOf(Step(Auto.WEB, mapOf("method" to "POST", "address" to "https://", "body" to Auto.MULTIPART, "file" to "{trigger.file}"))),
    ),
)

// ----- The editor -----

/** What the editor's parts share: the automation being written, how to change it, and how its last run stands. */
private class Draft(
    val app: App,
    val one: Automation,
    val open: String?,
    val onOpen: (String?) -> Unit,
    val marks: Map<String, Mark>,
    val errors: Map<String, String>,
    val values: Map<String, String>,
    val settings: Map<String, GlassesSetting>,
    val pairs: List<GlassesPair>,
    val tryStep: (Step) -> Unit,
) {
    private val flat = Auto.flat(one.steps)
    val numbers: Map<String, Int> = flat.withIndex().associate { (i, step) -> step.id to i + 1 }
    val parents: Map<String, String> = flat.flatMap { step -> (step.then + step.otherwise.orEmpty()).map { it.id to step.id } }.toMap()

    /** The open step and the Ifs it sits in. */
    val opened: Set<String> = generateSequence(open) { parents[it] }.toSet()

    /** The values a field may take: the event's, and those of the steps before [before]. None of the steps for null. */
    fun offered(before: String?): List<Pair<String?, List<Pick>>> {
        val names = one.triggers.flatMap { Auto.gives(it.kind) }.ifEmpty { Auto.gives("") }.distinct()
        val event = names.map { Pick("trigger.$it", AutoWords.value(it), Automations.shown(it, values["trigger.$it"].orEmpty())) }
        val earlier = if (before == null) emptyList() else flat.takeWhile { it.id != before }
        return listOf<Pair<String?, List<Pick>>>(T.groupEvent to event) + earlier.filter { Auto.leaves(it.kind).isNotEmpty() }.map { step ->
            "${numbers[step.id]} · ${AutoWords.step(step.kind)}" to Auto.leaves(step.kind).map { Pick("${step.id}.$it", AutoWords.value(it), values["${step.id}.$it"]) }
        }
    }

    /** What a value is called in a field of [before]; null for one that is not there to be read. */
    fun label(name: String, form: String?, before: String?): String? {
        val owner = name.substringBefore('.')
        val what = AutoWords.value(name.substringAfter('.'))
        val base = if (owner == "trigger") what else {
            val number = numbers[owner] ?: return null
            if (before != null && number >= (numbers[before] ?: Int.MAX_VALUE)) return null
            "$number · $what"
        }
        return if (form == null) base else "$base · ${AutoWords.form(form)}"
    }

    fun settingPicks(writable: Boolean): List<Pick> = settings.values.filter { !writable || it.writable }.sortedBy { (it.label ?: it.key).lowercase() }
        .map { Pick(it.key, it.label ?: it.key, it.value) }
}

// What would stop a run before it starts, by step: a field left empty, a program that is not there, a value from nowhere.
private fun problems(one: Automation, programs: MutableMap<String, Boolean>): Map<String, String> {
    val out = LinkedHashMap<String, String>()
    val flat = Auto.flat(one.steps)
    val at = flat.withIndex().associate { it.value.id to it.index }
    for ((i, step) in flat.withIndex()) {
        fun field(name: String) = step.fields[name].orEmpty().trim()
        val why = when (step.kind) {
            Auto.RUN -> when {
                field("program").isEmpty() -> T.needed
                !Auto.TOKEN.containsMatchIn(field("program")) && !programs.getOrPut(field("program")) { Automations.program(field("program")) != null } -> T.autoNoProgram
                else -> null
            }
            Auto.WEB -> field("address").let { if (it.startsWith("{") || Regex("^https?://[^/\\s]").containsMatchIn(it)) null else T.autoNoAddress }
            Auto.MOVE, Auto.COPY -> if (field("folder").isEmpty() || field("file").isEmpty()) T.needed else null
            Auto.RENAME -> if (field("name").isEmpty() || field("file").isEmpty()) T.needed else null
            Auto.LINE -> if (field("file").isEmpty() || field("text").isEmpty()) T.needed else null
            Auto.SET -> if (field("key").isEmpty()) T.autoNoSetting else null
            Auto.USE -> if (field("serial").isEmpty()) T.needed else null
            Auto.CLIPBOARD, Auto.NOTIFY, Auto.REPLY -> if (field("text").isEmpty()) T.needed else null
            else -> null
        } ?: step.fields.values.firstNotNullOfOrNull { text ->
            Auto.TOKEN.findAll(text).firstNotNullOfOrNull { match ->
                val owner = match.groupValues[1]
                when {
                    owner == "trigger" -> null
                    owner !in at -> T.stepGone
                    at.getValue(owner) >= i -> T.stepLater
                    else -> null
                }
            }
        }
        if (why != null) out[step.id] = why
    }
    for (trigger in one.triggers) if (trigger.kind == Auto.DAILY && runCatching { LocalTime.parse(trigger.text) }.isFailure) out[trigger.id] = T.needed
    // The model goes by these words to know when to ask for it.
    for (trigger in one.triggers) if (trigger.kind == Auto.ASSISTANT && trigger.text.isBlank()) out[trigger.id] = T.needed
    return out
}

@Composable
private fun Editor(app: App, start: Automation, notices: Notices, onClose: () -> Unit) {
    val list by app.automations.list.collectAsState()
    val kept = list.firstOrNull { it.id == start.id }
    var draft by remember { mutableStateOf(start) }
    val past = remember { ArrayList<Automation>() }
    val future = remember { ArrayList<Automation>() }
    var stamp by remember { mutableStateOf(0L) }
    var open by remember { mutableStateOf<String?>(null) }
    // After the first Save or Try, what is wrong is said on the steps themselves.
    var strict by remember { mutableStateOf(false) }
    var trying by remember { mutableStateOf(false) }
    var flash by remember { mutableStateOf(0) }
    var menu by remember { mutableStateOf(false) }
    // Leaving with changes not kept: what to go on with once the person has answered.
    var asking by remember { mutableStateOf<(() -> Unit)?>(null) }
    // The event the values come from: null for the newest there is, 0 for made-up ones.
    var data by remember { mutableStateOf<Long?>(null) }
    val scope = rememberCoroutineScope()
    val marks by app.automations.marks.collectAsState()
    val runs by app.automations.runs.collectAsState()
    val recent by app.automations.recent.collectAsState()
    val settings by app.phone.settings.collectAsState()
    val pairs by app.phone.pairs.collectAsState()
    val programs = remember { HashMap<String, Boolean>() }
    val problems = remember(draft) { problems(draft, programs) }
    val changed = kept == null || draft != kept
    val dirty = draft != (kept ?: start)

    fun change(next: Automation) {
        if (next == draft) return
        val now = System.currentTimeMillis()
        // Typing is one step back, not one a letter.
        if (now - stamp > 700 || past.isEmpty()) past += draft
        stamp = now
        future.clear()
        draft = next
    }

    val kinds = draft.triggers.map { it.kind }
    val events = recent.filter { it.kind in kinds }.take(5)
    val chosen = if (data == 0L) null else events.firstOrNull { it.at == data } ?: events.firstOrNull()
    val facts = chosen?.facts ?: app.automations.sample(kinds.firstOrNull() ?: Auto.MANUAL)
    val values = facts.mapKeys { "trigger." + it.key } + app.automations.left(draft.id)

    fun save(): Boolean {
        strict = true
        problems.keys.firstOrNull()?.let {
            open = it
            return false
        }
        if (draft.steps.isEmpty()) return false
        app.automations.put(draft.copy(paused = false))
        flash++
        return true
    }

    fun attempt(with: Map<String, String> = facts, force: Boolean = false) {
        strict = true
        problems.keys.firstOrNull()?.let {
            open = it
            return
        }
        if (trying || draft.steps.isEmpty()) return
        trying = true
        scope.launch {
            val made = draft
            val run = try {
                app.automations.test(made, with, force)
            } finally {
                trying = false
            }
            when (run.state) {
                Run.UNMET -> notices.say(T.autoUnmet, T.tryAnyway) { attempt(with, true) }
                Mark.OK -> notices.say(T.autoWorked)
                else -> {
                    run.step?.let { Auto.flat(made.steps).getOrNull(it - 1) }?.let { open = it.id }
                    notices.say(run.step?.let { T.tryFailedAt.fill(it) } ?: T.autoFailedShort)
                }
            }
        }
    }

    fun leave(then: () -> Unit) {
        if (dirty) asking = then else then()
    }

    // Leaving by the rail or by closing the window asks the same question.
    val guarded by rememberUpdatedState(dirty)
    DisposableEffect(Unit) {
        app.leave.ask = { then ->
            if (guarded) {
                asking = then
                true
            } else false
        }
        onDispose { app.leave.ask = null }
    }
    LaunchedEffect(flash) {
        if (flash > 0) {
            delay(1_200)
            flash = 0
        }
    }
    KeyLayer { event ->
        if (event.type != KeyEventType.KeyDown) return@KeyLayer false
        when {
            event.isCommand && event.key == Key.S -> save()
            event.isCommand && (event.key == Key.Enter || event.key == Key.NumPadEnter) -> attempt()
            event.isCommand && event.key == Key.Z && !event.isShiftPressed -> past.removeLastOrNull()?.let {
                future += draft
                draft = it
                stamp = 0
            }
            event.isCommand && (event.key == Key.Y || (event.key == Key.Z && event.isShiftPressed)) -> future.removeLastOrNull()?.let {
                past += draft
                draft = it
                stamp = 0
            }
            event.isAltPressed && event.key == Key.DirectionLeft -> leave(onClose)
            event.key == Key.Escape && asking == null -> if (open != null) open = null else leave(onClose)
            else -> return@KeyLayer false
        }
        true
    }

    val d = Draft(
        app, draft, open, { open = it }, marks[draft.id].orEmpty(), if (strict) problems else emptyMap(), values, settings, pairs,
        tryStep = { step ->
            if (!trying) {
                trying = true
                scope.launch {
                    try {
                        app.automations.testStep(draft, step, facts)
                    } finally {
                        trying = false
                    }
                }
            }
        },
    )
    Page(
        draft.name, place = draft.id, rename = { change(draft.copy(name = it.trimStart().take(80))) }, unnamed = title(draft.copy(name = "")),
        back = { leave(onClose) },
        trailing = {
            Box {
                RoundIcon(Icons.More, T.more, { menu = true }, size = 30.dp, tint = Visor.colors.textSecondary)
                Menu(
                    menu, { menu = false },
                    T.duplicate to {
                        val copy = draft.copy(id = UUID.randomUUID().toString(), name = draft.name.ifBlank { "" })
                        app.automations.put(copy.copy(on = false))
                        notices.say(T.duplicated)
                    },
                    (T.delete to {
                        val at = list.indexOfFirst { it.id == draft.id }
                        val gone = kept ?: draft
                        app.automations.remove(draft.id)
                        onClose()
                        notices.say(T.deleted, T.undo) { app.automations.put(gone, at) }
                    }).takeIf { kept != null },
                )
            }
            Pill(T.autoTry, { attempt() }, quiet = true, busy = trying, enabled = draft.steps.isNotEmpty())
            Pill(if (flash > 0) T.autoSaved else T.save, { save() }, enabled = flash > 0 || (changed && draft.steps.isNotEmpty()), other = T.autoSaved)
            Toggle(draft.on, { change(draft.copy(on = it, paused = false)) }, Modifier.padding(start = 6.dp))
        },
    ) {
        SectionLabel(T.autoWhen, top = 0.dp)
        Card {
            draft.triggers.forEachIndexed { i, trigger ->
                if (i > 0) Hairline()
                TriggerRow(
                    d, trigger, wrong = strict && trigger.id in problems,
                    onChange = { new -> change(draft.copy(triggers = draft.triggers.toMutableList().also { it[i] = new })) },
                    onRemove = { change(draft.copy(triggers = draft.triggers - trigger)) },
                )
            }
            if (draft.triggers.isNotEmpty()) Hairline()
            AddRow(T.addEvent, triggerGroups()) { pick ->
                change(
                    draft.copy(
                        triggers = draft.triggers + when (pick.key) {
                            Auto.BATTERY -> Trigger(pick.key, 20)
                            Auto.BATTERY_ABOVE -> Trigger(pick.key, 80)
                            Auto.DAILY -> Trigger(pick.key, text = "22:00")
                            Auto.EVERY -> Trigger(pick.key, 15)
                            else -> Trigger(pick.key)
                        },
                    ),
                )
            }
            if (draft.triggers.isNotEmpty()) {
                Hairline()
                RowFrame(T.testData) {
                    Choice(
                        events.map { it.at to "${AutoWords.trigger(it.kind)} · ${AutoWords.moment(it.at)}" } + (0L to T.sample),
                        chosen?.at ?: 0L, true,
                    ) { data = it }
                }
            }
        }
        SectionLabel(T.onlyIf)
        Card { Conditions(d, draft.all, draft.conditions, null) { all, conditions -> change(draft.copy(all = all, conditions = conditions)) } }
        SectionLabel(T.autoDo)
        Card { Steps(d, draft.steps, 0) { change(draft.copy(steps = it)) } }
        SectionLabel(T.autoRunSection)
        Rows(
            {
                RowFrame(T.ifRunning) {
                    Choice(listOf(Auto.QUEUE to T.overlapQueue, Auto.SKIP to T.overlapSkip, Auto.RESTART to T.overlapRestart), draft.overlap, true) { change(draft.copy(overlap = it)) }
                }
            },
            {
                RowFrame(T.atMostEvery) {
                    Choice(COOLDOWNS.map { it to if (it == 0) T.noLimit else AutoWords.span(it / 60) }, draft.cooldown, true) { change(draft.copy(cooldown = it)) }
                }
            },
            { RowFrame(T.tellFailure) { Toggle(draft.tell, { change(draft.copy(tell = it)) }) } },
        )
        val ran = runs[draft.id].orEmpty()
        if (ran.isNotEmpty()) {
            SectionLabel(T.autoRuns)
            RunRows(d, ran, busy = trying) { run -> attempt(run.facts, true) }
        }
    }

    asking?.let { then ->
        LeaveAsk(
            onCancel = { asking = null },
            onDrop = {
                asking = null
                draft = kept ?: start
                then()
            },
            onSave = {
                asking = null
                if (save()) then()
            },
        )
    }
}

/** Changes not kept, and the person is leaving: keep them, drop them, or stay. */
@Composable
private fun LeaveAsk(onCancel: () -> Unit, onDrop: () -> Unit, onSave: () -> Unit) {
    Dialog(onDismissRequest = onCancel, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        val shape = RoundedCornerShape(16.dp)
        Box(Modifier.fillMaxSize().clickable(remember { MutableInteractionSource() }, null, onClick = onCancel), contentAlignment = Alignment.Center) {
            Column(
                Modifier.offset(x = LocalRail.current / 2).width(420.dp).clip(shape).background(Visor.colors.surface).border(1.dp, Visor.colors.hairline, shape)
                    .clickable(remember { MutableInteractionSource() }, null) {}.padding(24.dp),
            ) {
                Text(T.saveAsk, style = Visor.type.heading, color = Visor.colors.textPrimary)
                Row(Modifier.fillMaxWidth().padding(top = 24.dp), horizontalArrangement = Arrangement.End) {
                    Pill(T.dontSave, onDrop, quiet = true)
                    Pill(T.cancel, onCancel, Modifier.padding(start = 8.dp), quiet = true)
                    Pill(T.save, onSave, Modifier.padding(start = 8.dp))
                }
            }
        }
    }
}

/** A row that adds something: a plus, a few grey words, and what there is to add behind it. */
@Composable
private fun AddRow(text: String, groups: List<Pair<String?, List<Pick>>>, onPick: (Pick) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val touch = remember { MutableInteractionSource() }
    val hovered by touch.collectIsHoveredAsState()
    Box {
        Row(
            Modifier.fillMaxWidth().height(48.dp).background(if (hovered) HOVER else Color.Transparent).hoverable(touch).pointerHoverIcon(PointerIcon.Hand)
                .clickable(touch, null) { open = true }.padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Plus, null, Modifier.size(16.dp), tint = Visor.colors.textSecondary)
            Text(text, style = Visor.type.body, color = Visor.colors.textSecondary, modifier = Modifier.padding(start = 12.dp))
        }
        if (open) Picker(groups, { open = false }) {
            open = false
            onPick(it)
        }
    }
}

private fun triggerGroups(): List<Pair<String?, List<Pick>>> = listOf(
    T.glasses to Auto.GLASSES.map { Pick(it, AutoWords.trigger(it)) },
    T.groupLink to Auto.COMPUTER.map { Pick(it, AutoWords.trigger(it)) },
    T.groupTimes to Auto.TIMES.map { Pick(it, AutoWords.trigger(it)) },
)

@Composable
private fun TriggerRow(d: Draft, trigger: Trigger, wrong: Boolean, onChange: (Trigger) -> Unit, onRemove: () -> Unit) {
    RowFrame(AutoWords.trigger(trigger.kind)) {
        when (trigger.kind) {
            Auto.BATTERY, Auto.BATTERY_ABOVE -> Choice(LEVELS.map { it to "$it%" }, trigger.number, true) { onChange(trigger.copy(number = it)) }
            Auto.DAILY -> {
                Weekdays(trigger.days) { onChange(trigger.copy(days = it)) }
                Entry(trigger.text, { onChange(trigger.copy(text = it.trim())) }, "22:00", Modifier.padding(start = 12.dp).width(68.dp), wrong = wrong)
            }
            Auto.EVERY -> Choice(SPANS.map { it to AutoWords.span(it) }, trigger.number, true) { onChange(trigger.copy(number = it)) }
            Auto.ASSISTANT -> Entry(trigger.text, { onChange(trigger.copy(text = it)) }, T.whatItDoes, Modifier.width(380.dp), wrong = wrong)
            Auto.SETTING -> PickPill(
                trigger.text.takeIf { it.isNotEmpty() }?.let { d.settings[it]?.label ?: it } ?: T.anySetting,
                listOf(null to (listOf(Pick("", T.anySetting)) + d.settingPicks(false))),
            ) { onChange(trigger.copy(text = it.key)) }
        }
        RoundIcon(Icons.Close, T.remove, onRemove, Modifier.padding(start = 8.dp), size = 28.dp, tint = Visor.colors.textTertiary)
    }
}

// ----- Conditions -----

private fun subjectGroups(): List<Pair<String?, List<Pick>>> = listOf(
    T.glasses to listOf(Auto.CONNECTED, Auto.WORN, Auto.CHARGING, Auto.FOLDED, Auto.RECORDING, Auto.BATTERY, Auto.PAIR, Auto.SETTING).map { Pick(it, AutoWords.subject(it)) },
    T.groupTimes to listOf(Auto.CLOCK, Auto.WEEKDAY).map { Pick(it, AutoWords.subject(it)) },
    T.thisComputer to listOf(Auto.PHONE_ON, Auto.LIVE_ON).map { Pick(it, AutoWords.subject(it)) },
    T.groupEvent to listOf(Pick(Auto.VALUE, AutoWords.subject(Auto.VALUE))),
)

@Composable
private fun Conditions(d: Draft, all: Boolean, conditions: List<Condition>, before: String?, onChange: (Boolean, List<Condition>) -> Unit) {
    if (conditions.size >= 2) {
        RowFrame(T.mustBeTrue) { Choice(listOf(true to T.allOf, false to T.anyOf), all, true) { onChange(it, conditions) } }
        Hairline()
    }
    conditions.forEachIndexed { i, condition ->
        ConditionRow(d, condition, before, { new -> onChange(all, conditions.toMutableList().also { it[i] = new }) }) { onChange(all, conditions - condition) }
        Hairline()
    }
    AddRow(T.addCondition, subjectGroups()) { pick ->
        val made = when (pick.key) {
            Auto.BATTERY -> Condition(pick.key, Auto.BELOW, "20")
            Auto.PAIR -> Condition(pick.key, Auto.IS, d.pairs.firstOrNull { it.active }?.serial.orEmpty())
            Auto.SETTING -> Condition(pick.key, Auto.IS, "")
            Auto.CLOCK -> Condition(pick.key, Auto.BETWEEN, "08:00-20:00")
            Auto.WEEKDAY -> Condition(pick.key, Auto.IS, "1,2,3,4,5")
            Auto.VALUE -> Condition(pick.key, Auto.IS, "", d.offered(before).firstOrNull()?.second?.firstOrNull()?.key.orEmpty())
            else -> Condition(pick.key)
        }
        onChange(all, conditions + made)
    }
}

@Composable
private fun ConditionRow(d: Draft, c: Condition, before: String?, onChange: (Condition) -> Unit, onRemove: () -> Unit) {
    // Asked again whenever what it reads moves: the glasses, the phone, the live, the data to try with.
    val status by d.app.phone.status.collectAsState()
    val link by d.app.phone.state.collectAsState()
    val live by d.app.live.state.collectAsState()
    val holds = remember(c, d.values, d.settings, status, link, live) { d.app.automations.holds(c, d.values) }
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(start = 16.dp, end = 10.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(AutoWords.subject(c.subject), style = Visor.type.body, color = Visor.colors.textPrimary, maxLines = 1)
        val gap = Modifier.padding(start = 8.dp)
        @Composable
        fun Ops() {
            Box(gap) { Choice(Auto.ops(c.subject).map { it to AutoWords.op(it) }, c.op, true) { onChange(c.copy(op = it)) } }
        }
        when (c.subject) {
            Auto.BATTERY -> {
                Spacer(Modifier.weight(1f))
                Ops()
                Entry(c.value, { onChange(c.copy(value = it.filter(Char::isDigit).take(3))) }, "20", gap.width(56.dp))
                Text("%", style = Visor.type.body, color = Visor.colors.textSecondary, modifier = Modifier.padding(start = 6.dp))
            }
            Auto.PAIR -> {
                Spacer(Modifier.weight(1f))
                Ops()
                Box(gap) { Choice(d.pairs.map { it.serial to (it.name ?: T.glassesDefault) }, c.value, true) { onChange(c.copy(value = it)) } }
            }
            Auto.SETTING -> {
                val setting = d.settings[c.key]
                PickPill(setting?.let { it.label ?: it.key } ?: c.key.ifEmpty { T.choose }, listOf(null to d.settingPicks(false)), gap, missing = c.key.isEmpty()) {
                    onChange(c.copy(key = it.key, value = d.settings[it.key]?.value.orEmpty()))
                }
                Spacer(Modifier.weight(1f))
                Ops()
                Box(gap) { SettingValue(setting, c.value) { onChange(c.copy(value = it)) } }
            }
            Auto.CLOCK -> {
                Spacer(Modifier.weight(1f))
                Entry(c.value.substringBefore('-'), { onChange(c.copy(value = it.trim() + "-" + c.value.substringAfter('-', ""))) }, "08:00", Modifier.width(68.dp))
                Text(T.and, style = Visor.type.body, color = Visor.colors.textSecondary, modifier = Modifier.padding(horizontal = 8.dp))
                Entry(c.value.substringAfter('-', ""), { onChange(c.copy(value = c.value.substringBefore('-') + "-" + it.trim())) }, "20:00", Modifier.width(68.dp))
            }
            Auto.WEEKDAY -> {
                Spacer(Modifier.weight(1f))
                Weekdays(c.value.split(',').mapNotNull { it.toIntOrNull() }) { onChange(c.copy(value = it.joinToString(","))) }
            }
            Auto.VALUE -> {
                PickPill(
                    d.label(c.key, null, before) ?: T.choose, d.offered(before), gap, missing = c.key.isEmpty(),
                ) { onChange(c.copy(key = it.key)) }
                Ops()
                if (c.op != Auto.EMPTY) Entry(c.value, { onChange(c.copy(value = it)) }, "", gap.weight(1f)) else Spacer(Modifier.weight(1f))
            }
            else -> {
                Spacer(Modifier.weight(1f))
                Choice(listOf(Auto.YES to T.yes, Auto.NO to T.no), c.value, true) { onChange(c.copy(value = it)) }
            }
        }
        // Whether it is true now, with the data chosen to try with: a tick, a dash, or nothing to tell by.
        Box(Modifier.padding(start = 12.dp).size(16.dp), contentAlignment = Alignment.Center) {
            when (holds) {
                true -> Icon(Icons.Check, null, Modifier.size(16.dp), tint = Visor.colors.textPrimary)
                false -> Icon(Icons.Dash, null, Modifier.size(16.dp), tint = Visor.colors.textTertiary)
                null -> Unit
            }
        }
        RoundIcon(Icons.Close, T.remove, onRemove, Modifier.padding(start = 6.dp), size = 28.dp, tint = Visor.colors.textTertiary)
    }
}

/** A value for [setting], asked the way the setting takes it: its own choices, on or off, or typed. */
@Composable
private fun SettingValue(setting: GlassesSetting?, value: String, onValue: (String) -> Unit) {
    when {
        setting == null -> Entry(value, onValue, "", Modifier.width(120.dp))
        setting.options.isNotEmpty() -> Choice(setting.options.map { it.value to it.label }, value, true, onPick = onValue)
        setting.kind == SettingKind.BOOL -> Choice(listOf("true" to T.valueOn, "false" to T.valueOff), value, true, onPick = onValue)
        else -> Entry(value, onValue, setting.value.orEmpty(), Modifier.width(120.dp))
    }
}

// ----- Steps -----

private fun icon(kind: String): ImageVector = when (kind) {
    Auto.IMPORT -> Icons.Download
    Auto.LIVE_START, Auto.LIVE_STOP, Auto.LIVE_PHOTO -> Icons.Live
    in Auto.ON_GLASSES -> Icons.Glasses
    in Auto.ON_FILES -> Icons.Folder
    Auto.NOTIFY -> Icons.Info
    Auto.SOUND -> Icons.Sound
    Auto.WEB -> Icons.Globe
    Auto.IF -> Icons.Branch
    Auto.WAIT -> Icons.Clock
    Auto.REPLY -> Icons.Glasses
    Auto.END -> Icons.Halt
    else -> Icons.Computer
}

private fun stepGroups(d: Draft, depth: Int): List<Pair<String?, List<Pick>>> {
    // What the phone does not serve is not offered.
    val served = (d.app.phone.state.value as? LinkState.Connected)?.kit?.methods
    fun picks(kinds: List<String>) = kinds.map { Pick(it, AutoWords.step(it), icon = icon(it)) }
    return listOf(
        T.glasses to picks(Auto.ON_GLASSES.filter { it != Auto.LIVE_PHOTO || served == null || "camera.live.photo" in served }),
        T.groupFiles to picks(Auto.ON_FILES),
        T.thisComputer to picks(Auto.ON_COMPUTER),
        T.groupWeb to picks(Auto.ON_WEB),
        T.groupFlow to picks(Auto.FLOW.filter { it != Auto.IF || depth < 2 }),
    )
}

// A step as it is when it is added: with the file the event brings, when it brings one.
private fun made(kind: String, d: Draft, before: String?): Step {
    val file = d.offered(before).flatMap { it.second }.lastOrNull { it.key.endsWith(".file") }?.let { "{${it.key}}" }.orEmpty()
    return Step(
        kind,
        when (kind) {
            Auto.MOVE, Auto.COPY, Auto.RENAME -> mapOf("file" to file)
            Auto.OPEN -> mapOf("target" to file)
            Auto.RUN -> mapOf("args" to file)
            Auto.WEB -> mapOf("method" to "POST", "address" to "https://", "body" to Auto.JSON, "file" to file)
            Auto.WAIT -> mapOf("seconds" to "5")
            else -> emptyMap()
        },
    )
}

@Composable
private fun Steps(d: Draft, steps: List<Step>, depth: Int, onSteps: (List<Step>) -> Unit) {
    var dragged by remember { mutableStateOf<Int?>(null) }
    var dy by remember { mutableStateOf(0f) }
    val row = with(LocalDensity.current) { 53.dp.toPx() }
    val from = dragged
    val target = from?.let { (it + (dy / row).roundToInt()).coerceIn(0, steps.lastIndex) }
    steps.forEachIndexed { i, step ->
        if (i > 0) Hairline()
        val shift = when {
            from == null || target == null || i == from -> 0f
            from < i && i <= target -> -row
            target <= i && i < from -> row
            else -> 0f
        }
        val slid by animateFloatAsState(shift, tween(120))
        val handle = Modifier.pointerInput(steps, i) {
            detectDragGestures(
                onDragStart = {
                    d.onOpen(null)
                    dragged = i
                    dy = 0f
                },
                onDragEnd = {
                    val to = (i + (dy / row).roundToInt()).coerceIn(0, steps.lastIndex)
                    dragged = null
                    dy = 0f
                    if (to != i) onSteps(steps.toMutableList().apply { add(to, removeAt(i)) })
                },
                onDragCancel = {
                    dragged = null
                    dy = 0f
                },
            ) { change, amount ->
                change.consume()
                dy += amount.y
            }
        }
        Box(
            Modifier.zIndex(if (i == from) 1f else 0f).graphicsLayer { translationY = if (i == from) dy else slid }
                .then(if (i == from) Modifier.background(Color(0xFF29292C)) else Modifier),
        ) {
            StepRow(
                d, step, depth, handle,
                onStep = { new -> onSteps(steps.toMutableList().also { it[i] = new }) },
                onRemove = { onSteps(steps - step) },
                onDuplicate = { onSteps(steps.toMutableList().apply { add(i + 1, again(step)) }) },
                onAdd = { after, new ->
                    onSteps(steps.toMutableList().apply { add(i + after, new) })
                    d.onOpen(new.id)
                },
                onMove = { by -> (i + by).takeIf { it in steps.indices }?.let { to -> onSteps(steps.toMutableList().apply { add(to, removeAt(i)) }) } },
            )
        }
    }
    if (steps.isNotEmpty()) Hairline()
    AddRow(T.addStep, stepGroups(d, depth)) { pick ->
        val new = made(pick.key, d, END)
        onSteps(steps + new)
        d.onOpen(new.id)
    }
}

// A copy with names of its own, all the way down.
private fun again(step: Step): Step = step.copy(id = UUID.randomUUID().toString().take(6).replace("-", "x"), then = step.then.map(::again), otherwise = step.otherwise?.map(::again))

// Stands for "after every step": a new last step may read what all the others left.
private const val END = "\u0000end"

@Composable
private fun StepRow(
    d: Draft, step: Step, depth: Int, handle: Modifier,
    onStep: (Step) -> Unit, onRemove: () -> Unit, onDuplicate: () -> Unit, onAdd: (Int, Step) -> Unit, onMove: (Int) -> Unit,
) {
    val expanded = step.id in d.opened
    val mark = d.marks[step.id]
    val error = d.errors[step.id]
    var menu by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf<Int?>(null) }
    val touch = remember { MutableInteractionSource() }
    val hovered by touch.collectIsHoveredAsState()
    Column(Modifier.fillMaxWidth().graphicsLayer { alpha = if (step.off) 0.45f else 1f }) {
        Box {
            Row(
                Modifier.fillMaxWidth().height(52.dp).background(if (hovered) HOVER else Color.Transparent).hoverable(touch).pointerHoverIcon(PointerIcon.Hand)
                    .clickable(touch, null) { d.onOpen(if (expanded) d.parents[step.id] else step.id) }.padding(start = 4.dp, end = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // The number is also the grip: held and moved, it takes the step with it.
                Box(Modifier.width(36.dp).fillMaxHeight().then(handle), contentAlignment = Alignment.Center) {
                    Text("${d.numbers[step.id] ?: ""}", style = Visor.type.label, color = Visor.colors.textTertiary)
                }
                Icon(icon(step.kind), null, Modifier.padding(start = 4.dp).size(18.dp), tint = Visor.colors.textSecondary)
                Text(AutoWords.step(step.kind), style = Visor.type.body, color = Visor.colors.textPrimary, maxLines = 1, modifier = Modifier.padding(start = 12.dp))
                Spacer(Modifier.weight(1f).widthIn(min = 12.dp))
                val failed = mark?.state == Mark.FAILED
                val said = when {
                    failed -> mark?.note
                    mark?.state == Mark.PHONE -> T.waitingForPhone
                    error != null -> error
                    else -> summary(d, step)
                }
                if (!said.isNullOrEmpty()) Text(
                    said, style = Visor.type.label, color = if (failed || (error != null && mark?.state != Mark.PHONE)) Visor.colors.signal else Visor.colors.textSecondary,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 300.dp),
                )
                Box(Modifier.padding(start = 10.dp).size(16.dp), contentAlignment = Alignment.Center) {
                    when {
                        mark?.state == Mark.RUNNING || mark?.state == Mark.PHONE -> Spinner(14.dp, Visor.colors.textSecondary)
                        failed || error != null -> Icon(Icons.Close, null, Modifier.size(16.dp), tint = Visor.colors.signal)
                        mark?.state == Mark.OK -> Icon(Icons.Check, null, Modifier.size(16.dp), tint = Visor.colors.textPrimary)
                        mark?.state == Mark.SKIPPED -> Icon(Icons.Dash, null, Modifier.size(16.dp), tint = Visor.colors.textTertiary)
                    }
                }
                Box(Modifier.padding(start = 4.dp)) {
                    RoundIcon(Icons.More, T.more, { menu = true }, size = 28.dp, tint = Visor.colors.textTertiary)
                    Menu(
                        menu, { menu = false },
                        (T.tryStep to { d.tryStep(step) }).takeIf { step.kind != Auto.IF && step.kind != Auto.END },
                        T.duplicate to onDuplicate,
                        T.addAbove to { adding = 0 },
                        T.addBelow to { adding = 1 },
                        T.moveUp to { onMove(-1) },
                        T.moveDown to { onMove(1) },
                        (if (step.off) T.turnOn else T.turnOff) to { onStep(step.copy(off = !step.off)) },
                        T.remove to onRemove,
                    )
                }
            }
            adding?.let { after ->
                Picker(stepGroups(d, depth), { adding = null }) { pick ->
                    adding = null
                    onAdd(after, made(pick.key, d, step.id))
                }
            }
        }
        if (expanded) Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Fields(d, step, depth, onStep)
            if (!mark?.output.isNullOrEmpty()) Labeled(T.output) {
                SelectionContainer {
                    Text(
                        mark?.output.orEmpty(), style = MONO.copy(fontSize = 12.sp, lineHeight = 17.sp), color = Visor.colors.textSecondary,
                        modifier = Modifier.fillMaxWidth().heightIn(max = 160.dp).clip(RoundedCornerShape(8.dp)).background(Visor.colors.surface)
                            .verticalScroll(rememberScrollState()).padding(12.dp),
                    )
                }
            }
        }
    }
}

// A condition in a few words: "Battery below 20", "Kind is video".
private fun said(d: Draft, c: Condition, before: String?): String = when (c.subject) {
    Auto.VALUE -> listOf(d.label(c.key, null, before) ?: "?", AutoWords.op(c.op), c.value.takeIf { c.op != Auto.EMPTY }.orEmpty()).filter { it.isNotEmpty() }.joinToString(" ")
    Auto.BATTERY -> "${AutoWords.subject(c.subject)} ${AutoWords.op(c.op)} ${c.value}%"
    Auto.SETTING -> listOf(d.settings[c.key]?.label ?: c.key, AutoWords.op(c.op), c.value).joinToString(" ")
    Auto.CLOCK -> "${c.value.substringBefore('-')}–${c.value.substringAfter('-', "")}"
    Auto.PAIR -> d.pairs.firstOrNull { it.serial == c.value }?.name ?: AutoWords.subject(c.subject)
    Auto.WEEKDAY -> AutoWords.subject(c.subject)
    else -> AutoWords.subject(c.subject) + if (c.value == Auto.NO) ": ${T.no.lowercase()}" else ""
}

// What a step is set to, in the few words its closed row has room for. Never a whole address: it is often a key.
private fun summary(d: Draft, step: Step): String {
    fun field(name: String) = step.fields[name].orEmpty()
    // With the data chosen to try with where there is some, else by the value's name.
    fun shown(text: String) = Auto.TOKEN.replace(text) {
        val name = it.groupValues[1] + "." + it.groupValues[2]
        val form = it.groupValues[3].ifEmpty { null }
        d.values[name]?.takeIf { value -> value.isNotEmpty() }?.let { value -> Automations.shown(name, value, form) } ?: d.label(name, form, step.id) ?: "?"
    }
    return when (step.kind) {
        Auto.IMPORT -> if (field("what") == Auto.EVENT) T.importEvent else T.importNew
        Auto.SET -> field("key").let { key -> listOfNotNull(d.settings[key]?.label ?: key.ifEmpty { null }, field("value").ifEmpty { null }?.let { v -> d.settings[key]?.options?.firstOrNull { it.value == v }?.label ?: v }).joinToString(" · ") }
        Auto.USE -> d.pairs.firstOrNull { it.serial == field("serial") }?.let { it.name ?: T.glassesDefault }.orEmpty()
        Auto.MOVE, Auto.COPY -> middle(shown(field("folder")), 40)
        Auto.RENAME -> shown(field("name"))
        Auto.LINE -> File(shown(field("file"))).name
        Auto.RUN -> File(field("program")).name
        Auto.OPEN -> middle(shown(field("target")), 40)
        Auto.NOTIFY, Auto.CLIPBOARD, Auto.REPLY -> shown(field("text"))
        Auto.WEB -> field("method").ifEmpty { "POST" } + " " + (runCatching { java.net.URI(field("address").trim()).host }.getOrNull() ?: "")
        Auto.WAIT -> field("seconds").ifEmpty { "5" } + " " + T.seconds
        Auto.END -> if (field("as") == Auto.FAILED) T.autoFailedShort else ""
        Auto.IF -> step.conditions.firstOrNull()?.let { said(d, it, step.id) }.orEmpty() + if (step.conditions.size > 1) " +${step.conditions.size - 1}" else ""
        else -> ""
    }
}

@Composable
private fun ColumnScope.Fields(d: Draft, step: Step, depth: Int, onStep: (Step) -> Unit) {
    fun set(name: String, value: String) = onStep(step.copy(fields = step.fields + (name to value)))
    fun field(name: String, otherwise: String = "") = step.fields[name] ?: otherwise
    val offered = d.offered(step.id)
    val label = remember(d.one, step.id) { { name: String, form: String? -> d.label(name, form, step.id) } }
    val wrong = d.errors[step.id] != null

    @Composable
    fun Value(name: String, title: String, hint: String = "", mono: Boolean = false, lines: Int = 1, secret: Boolean = false, must: Boolean = false, trailing: (@Composable () -> Unit)? = null) {
        Labeled(title) {
            ValueField(
                field(name), { set(name, it) }, hint, offered, label, Modifier.fillMaxWidth(), mono = mono, lines = lines, secret = secret,
                wrong = wrong && must && field(name).isBlank(), trailing = trailing,
            )
        }
    }

    @Composable
    fun Browse(name: String, folder: Boolean) {
        Pill(T.choose, { (if (folder) pickFolder(File(System.getProperty("user.home"))) else pickFile())?.let { set(name, it.path) } }, Modifier.padding(start = 4.dp), quiet = true, small = true)
    }

    when (step.kind) {
        Auto.PHOTO -> Setting(T.fBring) { Toggle(field("bring", Auto.YES) != Auto.NO, { set("bring", if (it) Auto.YES else Auto.NO) }) }
        Auto.VIDEO_START -> Setting(T.fKind) { Choice(listOf("video" to T.video, "hyperlapse" to "Hyperlapse"), field("kind", "video"), true) { set("kind", it) } }
        Auto.IMPORT -> Setting(T.fWhat) { Choice(listOf(Auto.NEW to T.importNew, Auto.EVENT to T.importEvent), field("what", Auto.NEW), true) { set("what", it) } }
        Auto.SET -> {
            val setting = d.settings[field("key")]
            Setting(T.ifSetting) {
                PickPill(setting?.let { it.label ?: it.key } ?: field("key").ifEmpty { T.choose }, listOf(null to d.settingPicks(true)), missing = field("key").isEmpty()) {
                    onStep(step.copy(fields = step.fields + ("key" to it.key) + ("value" to d.settings[it.key]?.value.orEmpty())))
                }
            }
            if (field("key").isNotEmpty()) Setting(T.ifValue) { SettingValue(setting, field("value")) { set("value", it) } }
        }
        Auto.USE -> Setting(T.glasses) {
            Choice(d.pairs.map { it.serial to (it.name ?: T.glassesDefault) }, field("serial").ifEmpty { null }, true) { set("serial", it) }
        }
        Auto.MOVE, Auto.COPY -> {
            Value("file", T.file, mono = true, must = true)
            Value("folder", T.folder, mono = true, must = true) { Browse("folder", true) }
            Value("name", T.fName, hint = T.sameName)
            Setting(T.fExists) {
                Choice(listOf(Auto.NUMBER to T.existsNumber, Auto.REPLACE to T.replace, Auto.SKIP to T.existsSkip), field("exists", Auto.NUMBER), true) { set("exists", it) }
            }
            Setting(T.fMake) { Toggle(field("make", Auto.YES) != Auto.NO, { set("make", if (it) Auto.YES else Auto.NO) }) }
        }
        Auto.RENAME -> {
            Value("file", T.file, mono = true, must = true)
            Value("name", T.fNewName, must = true)
        }
        Auto.LINE -> {
            Value("file", T.file, mono = true, must = true) { Browse("file", false) }
            Value("text", T.fLine, must = true)
        }
        Auto.RUN -> {
            Value("program", T.fProgram, mono = true, must = true) { Browse("program", false) }
            Value("args", T.fArgs, hint = T.onePerLine, mono = true, lines = 3)
            Setting(T.fTimeout) { Choice(LIMITS.map { it.toString() to limit(it) }, field("timeout", "60"), true) { set("timeout", it) } }
        }
        Auto.OPEN -> Value("target", T.fTarget, mono = true, must = true) { Browse("target", false) }
        Auto.NOTIFY, Auto.CLIPBOARD, Auto.REPLY -> Value("text", T.fText, must = true)
        Auto.SOUND -> Value("file", T.file, hint = T.systemSound, mono = true) { Browse("file", false) }
        Auto.WEB -> {
            var more by remember(step.id) { mutableStateOf(false) }
            Labeled(T.apiAddress) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Choice(METHODS.map { it to it }, field("method", "POST"), true) { set("method", it) }
                    ValueField(field("address"), { set("address", it) }, "https://", offered, label, Modifier.padding(start = 8.dp).weight(1f), mono = true, wrong = wrong)
                }
            }
            Setting(T.fBody) {
                Choice(
                    listOf(Auto.NONE to T.bodyNone, Auto.JSON to "JSON", Auto.FORM to T.bodyForm, Auto.TEXT to T.fText, Auto.FILE to T.bodyFile, Auto.MULTIPART to T.bodyMultipart),
                    field("body", Auto.NONE), true,
                ) { set("body", it) }
            }
            when (field("body", Auto.NONE)) {
                Auto.JSON -> Value("content", "JSON", hint = "{\"name\": \"value\"}", mono = true, lines = 4)
                Auto.TEXT -> Value("content", T.fText, lines = 3)
                Auto.FORM -> Value("content", T.fFields, hint = "name=value", mono = true, lines = 3)
                Auto.FILE -> Value("file", T.file, mono = true, must = true)
                Auto.MULTIPART -> {
                    Value("file", T.file, mono = true, must = true)
                    Value("content", T.fFields, hint = "name=value", mono = true, lines = 2)
                }
            }
            Setting(T.more) { RoundIcon(if (more) Icons.ChevronDown else Icons.Chevron, T.more, { more = !more }, size = 28.dp, tint = Visor.colors.textSecondary) }
            if (more) {
                Value("headers", T.fHeaders, hint = "Name: value", mono = true, lines = 2)
                Value("secrets", T.fSecrets, hint = "Authorization: Bearer …", mono = true, lines = 2, secret = true)
                Value("path", T.fPath, hint = "data.url", mono = true)
                Setting(T.fTimeout) { Choice(WEB_LIMITS.map { it.toString() to limit(it) }, field("timeout", "20"), true) { set("timeout", it) } }
                Setting(T.fAny) { Toggle(field("any", Auto.NO) == Auto.YES, { set("any", if (it) Auto.YES else Auto.NO) }) }
            }
        }
        Auto.WAIT -> Setting(T.doWait) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Entry(field("seconds", "5"), { set("seconds", it.filter { c -> c.isDigit() || c == '.' || c == ',' }.take(6)) }, "5", Modifier.width(72.dp))
                Text(T.seconds, style = Visor.type.body, color = Visor.colors.textSecondary, modifier = Modifier.padding(start = 8.dp))
            }
        }
        Auto.END -> Setting(T.fEndAs) { Choice(listOf(Auto.OK to T.endOk, Auto.FAILED to T.autoFailedShort), field("as", Auto.OK), true) { set("as", it) } }
        Auto.IF -> {
            val inset = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Visor.colors.surface)
            Column(inset) { Conditions(d, step.all, step.conditions, step.id) { all, conditions -> onStep(step.copy(all = all, conditions = conditions)) } }
            Text(T.autoThen, style = Visor.type.label, color = Visor.colors.textTertiary, modifier = Modifier.padding(start = 4.dp, top = 4.dp))
            Column(inset) { Steps(d, step.then, depth + 1) { onStep(step.copy(then = it)) } }
            Text(T.autoElse, style = Visor.type.label, color = Visor.colors.textTertiary, modifier = Modifier.padding(start = 4.dp, top = 4.dp))
            Column(inset) { Steps(d, step.otherwise.orEmpty(), depth + 1) { onStep(step.copy(otherwise = it.takeIf { list -> list.isNotEmpty() })) } }
        }
    }
    if (step.kind !in Auto.FLOW) Setting(T.ifFails) {
        Choice(listOf(Auto.STOP to T.failStop, Auto.CONTINUE to T.failContinue, Auto.RETRY to T.failRetry), step.fail, true) { onStep(step.copy(fail = it)) }
    }
}

private fun limit(seconds: Int): String = if (seconds < 60) "$seconds ${T.seconds}" else AutoWords.span(seconds / 60)

// The system's own dialog, for a file. Blocks until the person answers.
private fun pickFile(): File? {
    val dialog = FileDialog(null as java.awt.Frame?).apply { isVisible = true }
    return dialog.file?.let { File(dialog.directory, it) }
}

// ----- Runs -----

@Composable
private fun RunRows(d: Draft, runs: List<Run>, busy: Boolean, onAgain: (Run) -> Unit) {
    var all by remember { mutableStateOf(false) }
    var open by remember { mutableStateOf<Long?>(null) }
    val names = remember(d.one) { Auto.flat(d.one.steps).associate { it.id to AutoWords.step(it.kind) } }
    Card {
        (if (all) runs else runs.take(10)).forEachIndexed { i, run ->
            if (i > 0) Hairline()
            val skipped = run.state == Mark.SKIPPED
            RowFrame(
                "${AutoWords.moment(run.at)} · ${AutoWords.trigger(run.by)}",
                problem = run.error?.takeIf { !skipped }?.let { why -> run.step?.let { T.runStep.fill(it, why) } ?: why },
                onClick = { open = if (open == run.at) null else run.at }.takeIf { run.steps.isNotEmpty() },
            ) {
                Text(if (skipped) run.error.orEmpty() else took(run.ms), style = Visor.type.label, color = Visor.colors.textTertiary)
                Box(Modifier.padding(start = 10.dp).size(16.dp), contentAlignment = Alignment.Center) { Glyph(run.state) }
            }
            if (open == run.at) Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                run.steps.forEachIndexed { n, step ->
                    Row(Modifier.fillMaxWidth().heightIn(min = 26.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("${d.numbers[step.id] ?: n + 1}", style = Visor.type.label, color = Visor.colors.textTertiary, modifier = Modifier.width(24.dp))
                        Text(names[step.id] ?: "—", style = Visor.type.label, color = Visor.colors.textPrimary, maxLines = 1, modifier = Modifier.weight(1f))
                        Text(
                            step.error ?: took(step.ms).takeIf { step.state == Mark.OK }.orEmpty(), style = Visor.type.label,
                            color = if (step.error != null) Visor.colors.signal else Visor.colors.textTertiary, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                        Box(Modifier.padding(start = 10.dp).size(16.dp), contentAlignment = Alignment.Center) { Glyph(step.state) }
                    }
                    if (step.output.isNotEmpty()) SelectionContainer {
                        Text(
                            step.output, style = MONO.copy(fontSize = 12.sp, lineHeight = 17.sp), color = Visor.colors.textSecondary,
                            modifier = Modifier.padding(start = 24.dp).fillMaxWidth().heightIn(max = 120.dp).clip(RoundedCornerShape(8.dp)).background(Visor.colors.surface)
                                .verticalScroll(rememberScrollState()).padding(10.dp),
                        )
                    }
                }
                Pill(T.runAgain, { onAgain(run) }, Modifier.padding(top = 6.dp), quiet = true, small = true, busy = busy)
            }
        }
        if (!all && runs.size > 10) {
            Hairline()
            RowFrame(T.showAll, onClick = { all = true }, ink = Visor.colors.textSecondary)
        }
    }
}

@Composable
private fun Glyph(state: String) {
    when (state) {
        Mark.OK -> Icon(Icons.Check, null, Modifier.size(16.dp), tint = Visor.colors.textPrimary)
        Mark.FAILED -> Icon(Icons.Close, null, Modifier.size(16.dp), tint = Visor.colors.signal)
        else -> Icon(Icons.Dash, null, Modifier.size(16.dp), tint = Visor.colors.textTertiary)
    }
}

private fun took(ms: Long): String = if (ms < 1_000) T.milliseconds.fill(ms) else "%.1f %s".format(ms / 1000.0, T.seconds)

private val LEVELS = listOf(80, 50, 30, 20, 15, 10, 5)
private val SPANS = listOf(1, 5, 10, 15, 30, 60, 120, 360, 720, 1440)
private val COOLDOWNS = listOf(0, 60, 300, 900, 3_600, 86_400)
private val LIMITS = listOf(10, 60, 300, 3_600)
private val WEB_LIMITS = listOf(5, 20, 60, 300)
private val METHODS = listOf("GET", "POST", "PUT", "PATCH", "DELETE")
