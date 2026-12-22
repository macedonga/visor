package com.macedonga.visor.ui

import androidx.compose.ui.Modifier

// TalkBack reads the hint beside the field and then what is typed; a description would take the typed text's place.
actual fun Modifier.fieldLabel(label: String): Modifier = this

actual fun Modifier.fieldHint(): Modifier = this
