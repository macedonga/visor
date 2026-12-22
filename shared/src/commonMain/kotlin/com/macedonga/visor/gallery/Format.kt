package com.macedonga.visor.gallery

import androidx.compose.runtime.Composable

/** The day [millis] falls in where the phone is, in days since 1970. */
expect fun dayOf(millis: Long): Long

/** The year the day [date] is in. */
expect fun yearOf(date: Long): Int

/** A day in the phone's language with a capital first letter: by a skeleton such as "dMMMMyyyy", or its [WEEKDAY]. */
@Composable
expect fun dayWords(date: Long, skeleton: String): String

/** The hour and minute as the phone writes the time, with the seconds when [seconds]. */
@Composable
expect fun clockTime(at: Long, seconds: Boolean = false): String

/** The whole date in words, weekday first, with a capital first letter. */
@Composable
expect fun fullDate(at: Long): String

/** [value] with [digits] decimals as the phone's language writes numbers; [plain] with a point, whatever the language. */
expect fun decimal(value: Double, digits: Int, plain: Boolean = false): String
