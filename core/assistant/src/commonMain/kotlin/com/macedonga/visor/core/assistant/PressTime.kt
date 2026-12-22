package com.macedonga.visor.core.assistant

/**
 * The time the phone gives Visor to answer a press while the app is in the background. An iPhone suspends an app there
 * unless it holds a background task; Android's foreground service keeps Visor running, so Android has [NONE].
 */
interface PressTime {
    /** The glasses opened their microphone for a press: hold on until [answered]. */
    fun pressed()

    /** The answer has gone to the glasses: hold on [ms] more, then let go. */
    fun answered(ms: Long)

    companion object {
        val NONE: PressTime = object : PressTime {
            override fun pressed() = Unit
            override fun answered(ms: Long) = Unit
        }
    }
}
