package com.macedonga.visor.ui

import androidx.compose.runtime.Composable
import org.jetbrains.compose.resources.PluralStringResource
import org.jetbrains.compose.resources.StringResource

@Composable
internal actual fun phoneWord(resource: StringResource): String? = null

@Composable
internal actual fun phonePlural(resource: PluralStringResource, quantity: Int): String? = null

@Composable
internal actual fun capitalFirst(text: String): String = text.replaceFirstChar { it.titlecase() }
