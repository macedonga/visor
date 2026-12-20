package com.macedonga.visor.core.design

import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.platform.Font

@OptIn(ExperimentalTextApi::class)
internal actual fun inter(weight: Int, opticalSize: Float): Font = Font(
    resource = "font/inter.ttf",
    weight = FontWeight(weight),
    variationSettings = FontVariation.Settings(FontVariation.weight(weight), FontVariation.Setting("opsz", opticalSize)),
)
