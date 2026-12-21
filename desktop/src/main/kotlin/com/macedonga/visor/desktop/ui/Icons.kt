package com.macedonga.visor.desktop.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/** The phone app's icons, the ones this app shows: thin strokes on a 24 grid, tinted by whoever shows them. */
object Icons {
    val Home = icon("M4.5 10.8L12 4.5l7.5 6.3V18a1.5 1.5 0 0 1-1.5 1.5H6A1.5 1.5 0 0 1 4.5 18z", "M9.8 19.5v-5.2h4.4v5.2")
    val Gallery = icon(
        "M6 4.5h12a2.5 2.5 0 0 1 2.5 2.5v10a2.5 2.5 0 0 1-2.5 2.5H6A2.5 2.5 0 0 1 3.5 17V7A2.5 2.5 0 0 1 6 4.5z",
        "M3.8 16.2l5.2-4.7 3.8 3.4 2.6-2.2 4.8 4.1",
        "M15.5 8.2m-1.4 0a1.4 1.4 0 1 0 2.8 0a1.4 1.4 0 1 0-2.8 0",
    )
    val Settings = icon(
        "M4 8h9", "M17 8h3", "M15 8m-2 0a2 2 0 1 0 4 0a2 2 0 1 0-4 0",
        "M4 16h3", "M11 16h9", "M9 16m-2 0a2 2 0 1 0 4 0a2 2 0 1 0-4 0",
    )
    val Glasses = icon(
        "M7 13m-3.3 0a3.3 3.3 0 1 0 6.6 0a3.3 3.3 0 1 0-6.6 0",
        "M17 13m-3.3 0a3.3 3.3 0 1 0 6.6 0a3.3 3.3 0 1 0-6.6 0",
        "M10.3 12.4q1.7-1.1 3.4 0",
        "M3.7 12.2L2.4 9.6",
        "M20.3 12.2l1.3-2.6",
    )
    val Phone = icon("M8.5 3.5h7A1.5 1.5 0 0 1 17 5v14a1.5 1.5 0 0 1-1.5 1.5h-7A1.5 1.5 0 0 1 7 19V5a1.5 1.5 0 0 1 1.5-1.5z", "M10.8 17.6h2.4")
    val Computer = icon("M5 5.5h14A1.5 1.5 0 0 1 20.5 7v8.5A1.5 1.5 0 0 1 19 17H5a1.5 1.5 0 0 1-1.5-1.5V7A1.5 1.5 0 0 1 5 5.5z", "M9 20h6", "M12 17v3")
    val Bolt = icon("M13 3.5L6.5 13.2h4.6l-.9 7.3 6.5-9.7h-4.6z")
    val UpDown = icon("M8.5 9.5L12 6l3.5 3.5", "M8.5 14.5L12 18l3.5-3.5")
    val Chevron = icon("M10 6.5l5.5 5.5-5.5 5.5")
    val ChevronDown = icon("M6.5 10l5.5 5.5 5.5-5.5")
    val Check = icon("M5.5 12.5l4.2 4.2 8.8-9.4")
    val Close = icon("M6.5 6.5l11 11", "M17.5 6.5l-11 11")
    val Search = icon("M10.8 10.8m-5.8 0a5.8 5.8 0 1 0 11.6 0a5.8 5.8 0 1 0-11.6 0", "M15.2 15.2l4.3 4.3")
    val Play = icon("M8.5 6.2v11.6l9.5-5.8z")
    val Pause = icon("M9 6.5v11", "M15 6.5v11")
    val Back = icon("M14 6.5L8.5 12l5.5 5.5")
    val Lock = icon("M7 11h10a1.5 1.5 0 0 1 1.5 1.5v5A1.5 1.5 0 0 1 17 19H7a1.5 1.5 0 0 1-1.5-1.5v-5A1.5 1.5 0 0 1 7 11z", "M8.5 11V8.5a3.5 3.5 0 0 1 7 0V11")
    val Info = icon("M12 12m-8 0a8 8 0 1 0 16 0a8 8 0 1 0-16 0", "M12 11v5.2", "M12 7.8v.2")
    val Sound = icon("M5 10h2.8L12 6.5v11L7.8 14H5z", "M15.2 9.3a3.8 3.8 0 0 1 0 5.4", "M17.6 7a7 7 0 0 1 0 10")
    val Muted = icon("M5 10h2.8L12 6.5v11L7.8 14H5z", "M15.5 9.8l4 4.4", "M19.5 9.8l-4 4.4")
    val Live = icon(
        "M12 12m-2.2 0a2.2 2.2 0 1 0 4.4 0a2.2 2.2 0 1 0-4.4 0",
        "M12 12m-5.2 0a5.2 5.2 0 1 0 10.4 0a5.2 5.2 0 1 0-10.4 0",
        "M12 12m-8.3 0a8.3 8.3 0 1 0 16.6 0a8.3 8.3 0 1 0-16.6 0",
    )
    val Expand = icon("M5 9.5V5h4.5", "M19 9.5V5h-4.5", "M5 14.5V19h4.5", "M19 14.5V19h-4.5")
    val Shrink = icon("M9.5 5v4.5H5", "M14.5 5v4.5H19", "M9.5 19v-4.5H5", "M14.5 19v-4.5H19")
    val Download = icon("M12 4.5v10.5", "M7.5 11l4.5 4.5 4.5-4.5", "M5 19.5h14")
    val Folder = icon("M4.5 7A1.5 1.5 0 0 1 6 5.5h3.6l2 2.2H18A1.5 1.5 0 0 1 19.5 9.2V17a1.5 1.5 0 0 1-1.5 1.5H6A1.5 1.5 0 0 1 4.5 17z")
    val Pin = icon("M9 4.5h6l-.8 5 2.8 3.2H7l2.8-3.2z", "M12 12.7V20")
    val Code = icon("M9 7.5L4.5 12 9 16.5", "M15 7.5l4.5 4.5-4.5 4.5")
    val Plus = icon("M12 5.5v13", "M5.5 12h13")
    val Dash = icon("M7 12h10")
    val Globe = icon("M12 12m-8 0a8 8 0 1 0 16 0a8 8 0 1 0-16 0", "M4 12h16", "M12 4c2.7 2.8 2.7 13.2 0 16", "M12 4c-2.7 2.8-2.7 13.2 0 16")
    val Branch = icon("M6.5 5v6.5a3 3 0 0 0 3 3H18", "M14.8 11.3l3.2 3.2-3.2 3.2")
    val Clock = icon("M12 12m-8 0a8 8 0 1 0 16 0a8 8 0 1 0-16 0", "M12 7.5V12l3 2")
    val Halt = icon("M8.5 7h7A1.5 1.5 0 0 1 17 8.5v7a1.5 1.5 0 0 1-1.5 1.5h-7A1.5 1.5 0 0 1 7 15.5v-7A1.5 1.5 0 0 1 8.5 7z")
    val Out = icon("M10.5 6.5H7A1.5 1.5 0 0 0 5.5 8v9A1.5 1.5 0 0 0 7 18.5h9a1.5 1.5 0 0 0 1.5-1.5v-3.5", "M13.5 5.5h5V10.5", "M18.5 5.5l-7 7")
    val More = icon(
        "M6 12m-.7 0a.7 .7 0 1 0 1.4 0a.7 .7 0 1 0-1.4 0", "M12 12m-.7 0a.7 .7 0 1 0 1.4 0a.7 .7 0 1 0-1.4 0",
        "M18 12m-.7 0a.7 .7 0 1 0 1.4 0a.7 .7 0 1 0-1.4 0",
    )

    private fun icon(vararg paths: String): ImageVector = ImageVector.Builder(defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
        .apply {
            for (path in paths) {
                addPath(
                    addPathNodes(path), stroke = SolidColor(Color.White), strokeLineWidth = 1.5f,
                    strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round,
                )
            }
        }
        .build()
}
