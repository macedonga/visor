package com.macedonga.visor.settings

import androidx.compose.foundation.text.KeyboardOptions

/** A MobileConfig param's kind, by the type its schema gives it. */
enum class FlagKind(val type: Int) {
    SWITCH(1), WHOLE(2), TEXT(3), DECIMAL(4);

    companion object {
        fun of(type: Int?): FlagKind? = entries.firstOrNull { it.type == type }
    }
}

/** [value] as a person reads it and types it back: a whole decimal keeps its point. */
fun flagText(value: Any): String = when (value) {
    is Double -> if (value == value.toLong().toDouble() && kotlin.math.abs(value) < 1e15) value.toLong().toString() + ".0" else value.toString()
    is Float -> flagText(value.toDouble())
    else -> value.toString()
}

/** What [text] is as a value of [kind], or null when it is not one: a whole number fits 64 bits, a decimal takes "," too. */
fun flagValue(kind: FlagKind, text: String): Any? = when (kind) {
    FlagKind.SWITCH -> text.trim().lowercase().toBooleanStrictOrNull()
    FlagKind.WHOLE -> text.trim().takeIf { WHOLE_TEXT.matches(it) }?.toLongOrNull()
    // The same rule on both phones: each platform's own parser takes more (hex, "1.5f", NaN).
    FlagKind.DECIMAL -> text.trim().replace(',', '.').takeIf { DECIMAL_TEXT.matches(it) }?.toDoubleOrNull()?.takeIf { it.isFinite() }
    FlagKind.TEXT -> text
}

/** Whether two values are the same setting: a whole decimal can come back from a report as a whole number. */
fun sameFlag(a: Any?, b: Any?): Boolean = when {
    a is Number && b is Number && (a is Double || b is Double) -> a.toDouble() == b.toDouble()
    a is Number && b is Number -> a.toLong() == b.toLong()
    else -> a == b
}

/** The keyboard for a value of [kind]: numbers with a minus key, and text that autocorrect leaves as typed. */
expect fun flagKeyboard(kind: FlagKind): KeyboardOptions

private val WHOLE_TEXT = Regex("[+-]?\\d+")
private val DECIMAL_TEXT = Regex("[+-]?(\\d+\\.?\\d*|\\.\\d+)([eE][+-]?\\d+)?")
