package com.macedonga.visor.update

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.macedonga.visor.core.design.Visor
import com.macedonga.visor.res.*
import com.macedonga.visor.res.Res
import com.macedonga.visor.settings.SIDE
import com.macedonga.visor.settings.SectionLabel
import com.macedonga.visor.settings.SheetBody
import com.macedonga.visor.settings.SheetTitle
import com.macedonga.visor.settings.ValueRow
import com.macedonga.visor.settings.VisorSheet
import com.macedonga.visor.ui.stringResource

private val LINK = Regex("\\[([^]]+)]\\([^)]+\\)")

/**
 * The points of a release's [notes] under their headings. What stands outside a heading's list, such as the opening line
 * and the link to every change, is left out, and so are the points for [otherPhone] alone.
 */
internal fun newsOf(notes: String, otherPhone: String): List<Pair<String, List<AnnotatedString>>> {
    val news = ArrayList<Pair<String, ArrayList<AnnotatedString>>>()
    for (line in notes.lineSequence().map(String::trim)) when {
        line.startsWith("## ") -> news += line.drop(3).trim() to ArrayList()
        line.startsWith("- ") && !line.startsWith("- **$otherPhone:") -> news.lastOrNull()?.second?.add(point(line.drop(2).trim()))
    }
    return news.filter { it.second.isNotEmpty() }
}

// The notes are always in English: a screen reader reads them as that in any language of the phone.
private fun point(markdown: String): AnnotatedString = buildAnnotatedString {
    withStyle(SpanStyle(localeList = LocaleList("en"))) {
        markdown.replace(LINK, "$1").replace("`", "").split("**").forEachIndexed { i, part ->
            if (i % 2 == 1) withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(part) } else append(part)
        }
    }
}

/** What is new in Visor [version], and the way to its page. */
@Composable
internal fun NewsSheet(version: String, news: List<Pair<String, List<AnnotatedString>>>, onPage: () -> Unit, onDismiss: () -> Unit) {
    VisorSheet(onDismiss) {
        SheetBody {
            SheetTitle(stringResource(Res.string.about_sum, version))
            news.forEach { (heading, points) ->
                SectionLabel(heading)
                points.forEach { Text(it, style = Visor.type.body, color = Visor.colors.textPrimary, modifier = Modifier.padding(horizontal = SIDE, vertical = 6.dp)) }
            }
            Spacer(Modifier.height(12.dp))
            ValueRow("GitHub", null, onClick = onPage)
        }
    }
}
