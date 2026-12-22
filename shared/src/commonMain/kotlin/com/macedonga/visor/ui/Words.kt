package com.macedonga.visor.ui

import androidx.compose.runtime.Composable
import org.jetbrains.compose.resources.PluralStringResource
import org.jetbrains.compose.resources.StringResource

/** The words for [resource] in the phone's language, with [args] put in as the Android string files write them. */
@Composable
fun stringResource(resource: StringResource, vararg args: Any?): String =
    words(phoneWord(resource) ?: org.jetbrains.compose.resources.stringResource(resource), args)

@Composable
fun pluralStringResource(resource: PluralStringResource, quantity: Int, vararg args: Any?): String =
    words(phonePlural(resource, quantity) ?: org.jetbrains.compose.resources.pluralStringResource(resource, quantity), args)

/**
 * The word from the phone's own string files, where it has them: on Android, in the language Android chose for the
 * app from the phone's list, and anew when it changes while a screen is open. Null on an iPhone.
 */
@Composable
internal expect fun phoneWord(resource: StringResource): String?

@Composable
internal expect fun phonePlural(resource: PluralStringResource, quantity: Int): String?

/** [text] with a capital first letter, in the phone's language where it has its own rules. */
@Composable
internal expect fun capitalFirst(text: String): String

/** The same outside a composition. */
suspend fun getString(resource: StringResource, vararg args: Any?): String =
    words(org.jetbrains.compose.resources.getString(resource), args)

suspend fun getPluralString(resource: PluralStringResource, quantity: Int, vararg args: Any?): String =
    words(org.jetbrains.compose.resources.getPluralString(resource, quantity), args)

/**
 * A string as Android would give it: the files escape quotes with a backslash, and with [args] they take %s, %d,
 * %1$s, %2$d and %%.
 */
internal fun words(raw: String, args: Array<out Any?>): String {
    val text = if ('\\' in raw) raw.replace("\\'", "'").replace("\\\"", "\"") else raw
    if (args.isEmpty()) return text
    var next = 0
    return PLACE.replace(text) { match ->
        if (match.groupValues[2] == "%") return@replace "%"
        val index = match.groupValues[1].toIntOrNull()?.minus(1) ?: next++
        if (index in args.indices) args[index].toString() else match.value
    }
}

private val PLACE = Regex("""%(?:(\d+)\$)?([sd%])""")
