package com.macedonga.visor.settings

import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType

actual fun flagKeyboard(kind: FlagKind) = KeyboardOptions(
    capitalization = KeyboardCapitalization.None,
    autoCorrectEnabled = false,
    keyboardType = when (kind) {
        FlagKind.WHOLE -> KeyboardType.NumberSigned
        FlagKind.DECIMAL -> KeyboardType.DecimalSigned
        else -> KeyboardType.Text
    },
)
