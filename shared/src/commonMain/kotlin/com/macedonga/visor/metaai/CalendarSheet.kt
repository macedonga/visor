package com.macedonga.visor.metaai

import androidx.compose.animation.Crossfade
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import com.macedonga.visor.ui.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.macedonga.visor.res.*
import com.macedonga.visor.res.Res
import com.macedonga.visor.core.assistant.TurnRecord
import com.macedonga.visor.core.assistant.date
import com.macedonga.visor.core.design.Visor
import com.macedonga.visor.settings.RoundIcon
import com.macedonga.visor.settings.SIDE
import com.macedonga.visor.settings.SearchField
import com.macedonga.visor.settings.VisorSheet
import com.macedonga.visor.ui.VisorIcons
import com.macedonga.visor.core.assistant.LocalDate

/** A search over every question and answer, above the month with its asked-on days lit. */
@Composable
internal fun CalendarSheet(
    turns: List<TurnRecord>,
    shownDay: LocalDate?,
    search: Boolean,
    onDay: (LocalDate) -> Unit,
    onTurn: (TurnRecord) -> Unit,
    onDismiss: () -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    VisorSheet(onDismiss) {
        SearchField(query, { query = it }, stringResource(Res.string.meta_ai_search), Modifier.padding(horizontal = 16.dp).focusRequester(focus))
        if (search) LaunchedEffect(Unit) { focus.requestFocus() }
        Crossfade(query.isBlank(), label = "calendar") { browsing ->
            if (browsing) Month(turns, shownDay, onDay) else Results(turns, query.trim(), onTurn)
        }
    }
}

@Composable
private fun Month(turns: List<TurnRecord>, shownDay: LocalDate?, onDay: (LocalDate) -> Unit) {
    val colors = Visor.colors
    // Not remembered: the day can change while the sheet is open.
    val today = today()
    val withEntries = remember(turns) { turns.map { it.date }.toSet() }
    val thisMonth = YearMonth.of(today)
    val firstMonth = remember(turns) { turns.firstOrNull()?.date?.let(YearMonth::of) ?: thisMonth }
    var shown by rememberSaveable { mutableStateOf(epochDays(shownDay ?: today)) }
    val month = YearMonth.of(dayAt(shown))
    Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(top = 20.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                monthTitle(month),
                style = Visor.type.heading,
                color = colors.textPrimary,
                modifier = Modifier.padding(start = 8.dp).weight(1f),
            )
            val earlier = month > firstMonth
            val later = month < thisMonth
            if (earlier) RoundIcon(VisorIcons.ChevronLeft, stringResource(Res.string.meta_ai_previous_month), { shown = epochDays(month.plus(-1).atDay(1)) }) else Spacer(Modifier.size(48.dp))
            if (later) RoundIcon(VisorIcons.Chevron, stringResource(Res.string.meta_ai_next_month), { shown = epochDays(month.plus(1).atDay(1)) }) else Spacer(Modifier.size(48.dp))
        }
        val firstDay = firstWeekday()
        Row(Modifier.padding(top = 12.dp)) {
            for (i in 0 until 7) {
                Text(
                    weekdayLetter((firstDay - 1 + i) % 7 + 1),
                    style = Visor.type.label,
                    color = colors.textTertiary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.weight(1f),
                )
            }
        }
        val start = month.atDay(1)
        val lead = (weekdayOf(start) - firstDay + 7) % 7
        val cells = lead + month.length
        for (week in 0 until (cells + 6) / 7) {
            Row(Modifier.padding(top = 4.dp)) {
                for (d in 0 until 7) {
                    val n = week * 7 + d - lead + 1
                    Box(Modifier.weight(1f).height(46.dp), contentAlignment = Alignment.Center) {
                        if (n in 1..month.length) {
                            val date = month.atDay(n)
                            val has = date in withEntries
                            val chosen = date == shownDay
                            Column(
                                Modifier
                                    .size(40.dp)
                                    .clip(CircleShape)
                                    .background(if (chosen) colors.textPrimary else Color.Transparent)
                                    .then(if (date == today && !chosen) Modifier.border(1.dp, colors.textTertiary, CircleShape) else Modifier)
                                    .clickable(enabled = has) { onDay(date) },
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center,
                            ) {
                                Text(
                                    n.toString(),
                                    style = Visor.type.body,
                                    color = when {
                                        chosen -> Color.Black
                                        has -> colors.textPrimary
                                        else -> colors.textTertiary
                                    },
                                )
                                Box(Modifier.padding(top = 2.dp).size(4.dp).clip(CircleShape).background(if (has && !chosen) colors.textSecondary else Color.Transparent))
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun Results(turns: List<TurnRecord>, query: String, onTurn: (TurnRecord) -> Unit) {
    val colors = Visor.colors
    val found = remember(turns, query) {
        turns.asReversed().asSequence().filter { it.question.contains(query, true) || it.answer.contains(query, true) || it.note?.words.orEmpty().contains(query, true) }.take(MAX_RESULTS).toList()
    }
    if (found.isEmpty()) {
        Text(
            stringResource(Res.string.nothing_found),
            style = Visor.type.body,
            color = colors.textSecondary,
            modifier = Modifier.padding(horizontal = SIDE, vertical = 28.dp),
        )
        return
    }
    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 520.dp).padding(top = 12.dp)) {
        items(found, key = { it.interactionId }) { turn ->
            Column(Modifier.fillMaxWidth().clickable { onTurn(turn) }.padding(horizontal = SIDE, vertical = 12.dp)) {
                Text(dayTitle(turn.date) + " · " + clockTime(turn.at), style = Visor.type.label, color = colors.textTertiary)
                Text(marked(turn.questionWords(), query), style = Visor.type.body, color = colors.textPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
                val under = turn.note?.words?.takeIf { !turn.answer.contains(query, true) } ?: turn.answer
                if (under.isNotEmpty()) {
                    Text(marked(under, query), style = Visor.type.body, color = colors.textSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

/** [text] with every [query] in it picked out. */
@Composable
private fun marked(text: String, query: String): AnnotatedString {
    val mark = SpanStyle(color = Visor.colors.textPrimary, background = Visor.colors.control)
    return buildAnnotatedString {
        var from = 0
        while (true) {
            val at = text.indexOf(query, from, ignoreCase = true)
            if (at < 0) break
            append(text.substring(from, at))
            withStyle(mark) { append(text.substring(at, at + query.length)) }
            from = at + query.length
        }
        append(text.substring(from))
    }
}

private const val MAX_RESULTS = 60
