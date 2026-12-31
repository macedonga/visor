package com.macedonga.visor.settings

import com.macedonga.visor.core.assistant.AssistantPhase
import kotlinx.coroutines.flow.StateFlow
import org.jetbrains.compose.resources.StringResource

/** Where a custom wake word enrolment is. */
sealed interface WakeStep {
    data object Phrase : WakeStep
    data class Take(val index: Int, val recording: Boolean = false, val missed: Boolean = false) : WakeStep
    data object Enrolling : WakeStep
    data class Enrolled(val phrase: String) : WakeStep

    /** [why] is the glasses' own words when they gave any, else [fallback]. */
    data class Failed(val why: String?, val fallback: StringResource) : WakeStep

    data object Deleting : WakeStep
    data object Deleted : WakeStep

    /** [why] as in [Failed]. */
    data class NotDeleted(val why: String?, val fallback: StringResource) : WakeStep
}

/** A custom wake word enrolled on the glasses: the phrase, three takes on their microphone, their answer. Each visit starts over. */
interface WakeWordModel {
    /** The phrase last enrolled from here. */
    val enrolled: StateFlow<String?>
    val step: StateFlow<WakeStep>
    val phrase: StateFlow<String>

    /** How loud the voice is in the take under way, 0 to 1. */
    val level: StateFlow<Float>
    val phase: StateFlow<AssistantPhase>

    /** Deletes the phrase from the glasses, page or no page: its switch alone comes back on at their next start. */
    fun delete()
    fun enter()

    /** Leaving mid-enrolment closes the session, so the glasses wake on the phrase again. */
    fun leave()
    fun setPhrase(text: String)
    fun begin()
    fun record()
    fun retry()

    companion object {
        const val TAKES = 3
        const val MIN_LETTERS = 4

        /** Any phrase the wearer records, one word or several, of at least [MIN_LETTERS] letters. */
        fun validPhrase(text: String): Boolean = text.trim().length >= MIN_LETTERS
    }
}
