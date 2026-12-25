package com.macedonga.visor.metaai

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import com.macedonga.visor.ui.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.macedonga.visor.res.*
import com.macedonga.visor.res.Res
import com.macedonga.visor.core.assistant.Reminder
import com.macedonga.visor.core.assistant.Repeat
import com.macedonga.visor.core.assistant.dayOf
import com.macedonga.visor.core.design.Visor
import com.macedonga.visor.settings.ActionPill
import com.macedonga.visor.settings.BAR
import com.macedonga.visor.settings.BarShade
import com.macedonga.visor.settings.RoundIcon
import com.macedonga.visor.settings.RowFrame
import com.macedonga.visor.settings.Rows
import com.macedonga.visor.settings.SIDE
import com.macedonga.visor.settings.TopBar
import com.macedonga.visor.settings.UndoPill
import com.macedonga.visor.ui.VisorIcons
import com.macedonga.visor.ui.asHeading
import com.macedonga.visor.ui.rememberHaptics
import com.macedonga.visor.ui.weekdayNames

/** What the assistant keeps for the wearer: the reminders they set by voice, and the memories, which may be added by hand too. */
@Composable
fun MemoriesPage(model: MetaAi) {
    val colors = Visor.colors
    val haptics = rememberHaptics()
    val memories by model.memories.collectAsStateWithLifecycle()
    val forgotten by model.forgotten.collectAsStateWithLifecycle()
    val reminders by model.reminders.collectAsStateWithLifecycle()
    val dropped by model.droppedReminder.collectAsStateWithLifecycle()
    val alarms = LocalAssistantPhone.current.exactAlarms()
    var adding by rememberSaveable { mutableStateOf("") }

    fun add() {
        if (adding.isBlank()) return
        haptics.toggle()
        model.remember(adding.trim())
        adding = ""
    }

    val list = rememberLazyListState()
    Box(Modifier.fillMaxSize().background(colors.canvas)) {
        val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
        LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(top = top + BAR + 12.dp, bottom = 140.dp)) {
            if (reminders.isNotEmpty()) {
                item(key = "reminders") { Heading(stringResource(Res.string.reminders_title)) }
                if (!alarms.allowed) {
                    item(key = "alarms") {
                        Rows({
                            RowFrame(
                                stringResource(Res.string.reminders_on_time), null, sub = stringResource(Res.string.reminders_on_time_why),
                                trailing = { ActionPill(stringResource(Res.string.allow), alarms.ask, modifier = Modifier.padding(start = 12.dp)) },
                            )
                        })
                    }
                }
                items(reminders.sortedBy { it.next ?: 0 }, key = { "reminder " + it.id }) { reminder ->
                    KeptRow(reminder.text, whenWords(reminder), stringResource(Res.string.meta_ai_delete), Modifier.animateItem()) {
                        haptics.toggle()
                        model.dropReminder(reminder)
                    }
                }
                if (memories.isNotEmpty()) item(key = "memories") { Heading(stringResource(Res.string.meta_ai_memories)) }
            }
            if (memories.isEmpty() && reminders.isEmpty()) {
                item(key = "empty") {
                    Text(stringResource(Res.string.memories_empty), style = Visor.type.body, color = colors.textTertiary, modifier = Modifier.padding(horizontal = SIDE, vertical = 12.dp))
                }
            }
            items(memories.asReversed(), key = { it.id }) { memory ->
                KeptRow(memory.text, dayTitle(dayOf(memory.at)), stringResource(Res.string.memories_forget), Modifier.animateItem()) {
                    haptics.toggle()
                    model.forget(memory)
                }
            }
        }
        BarShade { if (list.canScrollBackward) 1f else 0f }
        TopBar(stringResource(Res.string.meta_ai_memories))

        UndoPill(
            dropped?.let { stringResource(Res.string.reminders_deleted) } ?: forgotten?.let { stringResource(Res.string.memories_deleted) },
            { haptics.toggle(); if (dropped != null) model.restoreReminder() else model.unforget() },
            Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 96.dp),
        )

        Row(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(Brush.verticalGradient(0f to Color.Transparent, 0.4f to colors.canvas.copy(alpha = 0.92f), 1f to colors.canvas))
                .navigationBarsPadding()
                .imePadding()
                .padding(start = 16.dp, end = 16.dp, top = 28.dp, bottom = 12.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            InputField(
                adding, { adding = it }, stringResource(Res.string.memories_add), 4,
                KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                Modifier.weight(1f),
                KeyboardActions(onDone = { add() }),
            )
            Spacer(Modifier.width(10.dp))
            val can = adding.isNotBlank()
            RoundIcon(
                VisorIcons.Plus, stringResource(Res.string.memories_add), { add() },
                size = 52.dp, background = if (can) colors.textPrimary else colors.control, tint = if (can) Color.Black else colors.textSecondary,
            )
        }
    }
}

@Composable
private fun Heading(text: String) {
    Text(text, style = Visor.type.label, color = Visor.colors.textSecondary, modifier = Modifier.asHeading().padding(start = SIDE, end = SIDE, top = 16.dp, bottom = 4.dp))
}

/** Something kept, [text] with [below] under it, and the way to let it go. */
@Composable
private fun KeptRow(text: String, below: String, drop: String, modifier: Modifier, onDrop: () -> Unit) {
    Row(modifier.fillMaxWidth().padding(start = SIDE, end = 12.dp, top = 12.dp, bottom = 12.dp), verticalAlignment = Alignment.Top) {
        Column(Modifier.weight(1f).padding(top = 2.dp)) {
            Text(text, style = ledeStyle(), color = Visor.colors.textPrimary)
            Text(below, style = Visor.type.label, color = Visor.colors.textTertiary, modifier = Modifier.padding(top = 4.dp))
        }
        RoundIcon(VisorIcons.Close, drop, onDrop, tint = Visor.colors.textSecondary)
    }
}

/** When [reminder] rings, or when it rang. */
@Composable
private fun whenWords(reminder: Reminder): String {
    val next = reminder.next ?: return stringResource(Res.string.reminders_rang, moment(reminder.rang))
    val clock = reminder.clock ?: next
    return when (reminder.repeat) {
        Repeat.ONCE -> moment(next)
        Repeat.DAILY -> stringResource(Res.string.reminders_daily, clockTime(clock))
        Repeat.WEEKDAYS -> stringResource(Res.string.reminders_weekdays, clockTime(clock))
        Repeat.WEEKLY -> stringResource(Res.string.reminders_weekly, weekdayNames()[weekdayOf(dayOf(clock)) - 1], clockTime(clock))
    }
}

/** "Tomorrow, 18:00". */
@Composable
private fun moment(at: Long): String {
    val day = dayOf(at)
    val name = when (val ahead = epochDays(day) - epochDays(today())) {
        0L -> stringResource(Res.string.gallery_today)
        1L -> stringResource(Res.string.card_tomorrow)
        // Without its year, a day this far off would read as a nearer one.
        else -> if (ahead < NEAR_DAYS) fullDay(day) else "${fullDay(day)} ${day.ymd().year}"
    }
    return "$name, ${clockTime(at)}"
}

private const val NEAR_DAYS = 300
