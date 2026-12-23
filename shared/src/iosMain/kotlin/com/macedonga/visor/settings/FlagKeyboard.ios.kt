package com.macedonga.visor.settings

import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.PlatformImeOptions
import platform.UIKit.UIKeyboardTypeNumbersAndPunctuation
import platform.UIKit.UITextAutocorrectionType

// The iPhone's number and decimal pads have no minus key, and -1 is the commonest value there is.
@OptIn(ExperimentalComposeUiApi::class)
actual fun flagKeyboard(kind: FlagKind) = KeyboardOptions(
    capitalization = KeyboardCapitalization.None,
    autoCorrectEnabled = false,
    platformImeOptions = PlatformImeOptions {
        if (kind == FlagKind.WHOLE || kind == FlagKind.DECIMAL) keyboardType(UIKeyboardTypeNumbersAndPunctuation)
        autocorrectionType(UITextAutocorrectionType.UITextAutocorrectionTypeNo)
    },
)
