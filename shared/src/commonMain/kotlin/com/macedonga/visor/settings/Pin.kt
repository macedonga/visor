package com.macedonga.visor.settings

/** The quick tiles a person keeps: what a row asks of them. */
interface PinBook {
    fun has(id: String): Boolean
    fun toggle(id: String)
}

/** The pin of a glasses setting. */
fun glassesPin(key: String) = "g:$key"

/** A pin id taken apart. */
sealed interface Pin

data class GlassesPin(val key: String) : Pin

data class TogglePin(val id: String) : Pin

data class FeaturePin(val id: String) : Pin

fun pinOf(id: String): Pin? = when {
    id.startsWith("g:") -> GlassesPin(id.drop(2))
    id.startsWith("v:") -> TogglePin(id.drop(2))
    id.startsWith("f:") -> FeaturePin(id.drop(2))
    else -> null
}
