package com.macedonga.visor.pairs

import androidx.compose.ui.graphics.ImageBitmap
import com.macedonga.visor.core.identity.look.GlassesLook
import com.macedonga.visor.res.*
import com.macedonga.visor.res.Res
import kotlinx.coroutines.flow.StateFlow
import org.jetbrains.compose.resources.StringResource

/** Why the look is not known. */
enum class LookProblem { LOGGED_OUT, NO_RECORD, FAILED }

/** How each pair looks in Meta's records: nothing on the glasses says. */
interface LookBook {
    /** The look of the glasses Visor is set up for, once known. */
    val look: StateFlow<GlassesLook?>
    val asking: StateFlow<Boolean>
    val problem: StateFlow<LookProblem?>

    /** Every pair's look known so far, by serial. */
    val all: StateFlow<Map<String, GlassesLook>>

    /** Ask again now, whatever was answered before. */
    fun retry()

    /** The lenses the person chose for [serial] over Meta's record, or null to go by Meta's. */
    fun lensChoice(serial: String): String?

    /** Sets [serial]'s lenses to [lens], one of [LENS_WORDS], or back to Meta's record with null. */
    fun setLens(serial: String, lens: String?)

    /** Each pair as Meta pictures it, by serial. */
    val pictures: StateFlow<Map<String, ImageBitmap>>

    /** Ask Meta for the pictures of [serials] it has not given yet. */
    fun wantPictures(serials: List<String>)

    /** Ask for another pair's look, if it is not known yet. */
    fun want(serial: String)
}

/** The lenses the person may choose, as codes the stage tints, with their names. */
val LENS_WORDS: Map<String, StringResource> = linkedMapOf(
    "BLUE" to Res.string.glasses_lens_blue,
    "G15GREEN" to Res.string.glasses_lens_green,
    "GRAPHITE" to Res.string.glasses_lens_graphite,
    "CLEAR" to Res.string.glasses_lens_clear,
)
