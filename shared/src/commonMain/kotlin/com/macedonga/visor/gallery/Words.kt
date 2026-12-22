package com.macedonga.visor.gallery

import androidx.compose.runtime.Composable
import com.macedonga.visor.core.media.CaptureType
import com.macedonga.visor.res.*
import com.macedonga.visor.res.Res
import com.macedonga.visor.ui.nowMillis
import com.macedonga.visor.ui.stringResource

/** Width over height: the phone copy's own, or the glasses' 3:4 portrait. */
val GalleryItem.aspect: Float
    get() = phone?.takeIf { it.width > 0 && it.height > 0 }?.let { it.width.toFloat() / it.height } ?: 0.75f

/** "Today", "Yesterday", a weekday within the week, a date within the year, a full date before it. [date] in days since 1970. */
@Composable
fun dayTitle(date: Long): String {
    val today = dayOf(nowMillis())
    return when {
        date == today -> stringResource(Res.string.gallery_today)
        date == today - 1 -> stringResource(Res.string.gallery_yesterday)
        date > today - 7 -> dayWords(date, WEEKDAY)
        yearOf(date) == yearOf(today) -> dayWords(date, "EEEEdMMMM")
        else -> dayWords(date, "dMMMMyyyy")
    }
}

@Composable
fun kindWord(type: CaptureType): String = when (type) {
    CaptureType.LIVE -> stringResource(Res.string.gallery_live)
    CaptureType.VIDEO -> stringResource(Res.string.gallery_video)
    else -> stringResource(Res.string.gallery_photo)
}

/** "Today, 00:09 · Live photo". */
@Composable
fun caption(item: GalleryItem): String = dayTitle(item.date) + ", " + clockTime(item.takenAt) + " · " + kindWord(item.type)

/** What a screen reader says for an item: "Live photo, Today, 00:09, Favourite, On the glasses". */
@Composable
fun spoken(item: GalleryItem): String = listOfNotNull(
    kindWord(item.type),
    dayTitle(item.date) + ", " + clockTime(item.takenAt),
    stringResource(Res.string.gallery_favorite).takeIf { item.favorite },
    stringResource(Res.string.gallery_on_glasses).takeIf { item.onGlassesOnly },
).joinToString(", ")

/** 0:12, 4:05, 1:02:03. */
fun duration(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    // In the phone's own digits, as its other numbers are.
    fun whole(n: Long) = decimal(n.toDouble(), 0)
    fun two(n: Long) = if (n < 10) whole(0) + whole(n) else whole(n)
    return if (s >= 3600) "${whole(s / 3600)}:${two(s / 60 % 60)}:${two(s % 60)}" else "${whole(s / 60)}:${two(s % 60)}"
}

/** A weekday alone, for [dayWords]. */
const val WEEKDAY = "EEEE"
