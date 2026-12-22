package com.macedonga.visor.home

import com.macedonga.visor.R
import com.macedonga.visor.core.design.Mood

/** One word for how the glasses are, for what Android draws outside the app. */
fun moodWords(mood: Mood): Int = when (mood) {
    Mood.ABSENT -> R.string.mood_absent
    Mood.FAR -> R.string.mood_far
    Mood.SEARCHING -> R.string.mood_searching
    Mood.CONNECTED -> R.string.mood_connected
    Mood.CHARGING -> R.string.mood_charging
    Mood.RECORDING, Mood.GOING_LIVE -> R.string.mood_recording
    Mood.LOW_BATTERY -> R.string.mood_low_battery
    Mood.IMPORTING -> R.string.mood_importing
    Mood.ASLEEP -> R.string.mood_asleep
    Mood.IN_CASE -> R.string.mood_in_case
}
