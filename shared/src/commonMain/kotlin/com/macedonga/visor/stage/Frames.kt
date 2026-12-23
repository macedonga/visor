package com.macedonga.visor.stage

import com.macedonga.visor.core.identity.look.GlassesLook

/** A frame Visor has a model for, and the Meta style codes it covers. */
enum class FrameModel(val asset: String, val styles: Set<String>) {
    WAYFARER("glasses.glb", setOf("wayfarer", "wayfarer_large"))
}

/** Whether Visor has a model of [look]'s frame. With no look, a Ray-Ban [product], or an unknown one, gets the one there is. */
fun modelled(look: GlassesLook?, product: Int?): Boolean =
    look?.style?.lowercase()?.let { style -> FrameModel.entries.any { style in it.styles } } ?: (product == null || product in RAY_BAN_PRODUCTS)

// Ray-Ban Stories, Ray-Ban Meta and its Gen 2.
private val RAY_BAN_PRODUCTS = setOf(257, 258, 266)

/** [look]'s material variants, best first: colour and lens, colour and tint, then the finish and tint every model has. */
fun variantsOf(look: GlassesLook?): List<String> {
    val color = look?.color?.lowercase()
    val tint = lensTint(look?.lens)
    val finish = if (color?.startsWith("matte") == true) "matte" else "shiny"
    // Havana and other tortoiseshells have their own frame; any other colour gets the black one, shiny or matte.
    val frame = if (color != null && TORTOISE.any { it in color }) "havana" else finish
    return listOfNotNull(
        color?.let { c -> look.lens?.let { "${c}_${it.lowercase()}" } },
        color?.let { "${it}_$tint" },
        "${frame}_$tint",
        "${finish}_$tint",
    ).distinct()
}

private val TORTOISE = listOf("havana", "habana", "tortoise")

/**
 * Lenses as a model can tint them: blues and sapphires blue, G15 and other greens green, clear ones clear, any other
 * dark, Transitions too.
 */
private fun lensTint(lens: String?): String = lens?.lowercase().let {
    when {
        it == null -> "clear"
        "blue" in it || "sapphire" in it -> "blue"
        "g15" in it || "green" in it || "emerald" in it -> "green"
        "transitions" in it -> "graphite"
        it.startsWith("clear") -> "clear"
        else -> "graphite"
    }
}
