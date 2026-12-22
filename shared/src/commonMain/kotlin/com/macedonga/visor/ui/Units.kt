package com.macedonga.visor.ui

import androidx.compose.runtime.Composable
import kotlin.time.Clock

/** [bytes] in the phone's language: "14 MB", "1.2 GB". */
@Composable
expect fun byteWords(bytes: Long): String

/** [celsius] in the phone's temperature unit: its regional preference, else what its region uses. */
expect fun temperatureWords(celsius: Double, decimals: Int = 0): String

/** The hour of the day [millis] falls in, where the phone is. */
expect fun hourOf(millis: Long): Int

/** The time of day [millis] falls at, where the phone is: `HH:mm:ss.SSS`. */
expect fun timeOfDay(millis: Long): String

/** Whether the phone tells the time on 24 hours. */
@Composable
expect fun uses24Hours(): Boolean

/** The days of the week in short, Monday first, in the app's language. */
@Composable
expect fun weekdayNames(): List<String>

fun nowMillis(): Long = Clock.System.now().toEpochMilliseconds()
