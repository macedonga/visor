package com.macedonga.visor.display

import android.text.format.DateUtils
import java.text.DateFormat
import java.text.NumberFormat
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

internal actual fun numberWords(value: Double, decimals: Int): String =
    NumberFormat.getNumberInstance().apply { maximumFractionDigits = decimals }.format(value)

internal actual fun sameDayTimeWords(then: Long, now: Long): String =
    DateUtils.formatSameDayTime(then, now, DateFormat.MEDIUM, DateFormat.SHORT).toString()

private val CLOCK = DateTimeFormatter.ofPattern("HH:mm")

internal actual fun clockWords(millis: Long): String = CLOCK.format(Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()))

internal actual fun languageName(code: String): String =
    Locale.forLanguageTag(code).let { it.getDisplayLanguage(Locale.getDefault()).replaceFirstChar { c -> c.titlecase(Locale.getDefault()) } }
