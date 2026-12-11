package com.example.tvhub

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp

/**
 * TV Hub's own menu icons: clear, rounded outline drawings that say what each section is
 * (a house, a TV, a guide grid, film, a play button, a music note, a ball, a gamepad, a record dot, a gear).
 */
object HubIcons {
    private fun icon(name: String, vararg paths: Pair<String, Boolean>): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
            for ((d, filled) in paths) {
                addPath(
                    pathData = PathParser().parsePathString(d).toNodes(),
                    pathFillType = PathFillType.NonZero,
                    fill = if (filled) SolidColor(Color.White) else null,
                    stroke = if (filled) null else SolidColor(Color.White),
                    strokeLineWidth = 2f,
                    strokeLineCap = StrokeCap.Round,
                    strokeLineJoin = StrokeJoin.Round,
                )
            }
        }.build()

    val Search = icon("search", "M10.5,17A6.5,6.5 0 1 0 10.5,4A6.5,6.5 0 1 0 10.5,17Z" to false, "M15.5,15.5L21,21" to false)
    val Home = icon("home", "M3,11L12,4L21,11V20A1,1 0 0 1 20,21H15V15H9V21H4A1,1 0 0 1 3,20Z" to false)
    val LiveTv = icon("livetv",
        "M4,8H20A1,1 0 0 1 21,9V19A1,1 0 0 1 20,20H4A1,1 0 0 1 3,19V9A1,1 0 0 1 4,8Z" to false,
        "M8,3L12,7L16,3" to false,
        "M10,11.5L14.5,14L10,16.5Z" to true)
    val Guide = icon("guide",
        "M4,4H20A1,1 0 0 1 21,5V19A1,1 0 0 1 20,20H4A1,1 0 0 1 3,19V5A1,1 0 0 1 4,4Z" to false,
        "M3,9.5H21M3,14.5H21M9,4V20" to false)
    val Library = icon("library",
        "M4,4H20A1,1 0 0 1 21,5V19A1,1 0 0 1 20,20H4A1,1 0 0 1 3,19V5A1,1 0 0 1 4,4Z" to false,
        "M7,4V20M17,4V20M3,8H7M3,12H7M3,16H7M17,8H21M17,12H21M17,16H21" to false)
    // Stacked episodes: TV Shows.
    val Shows = icon("shows",
        "M4,9H20A1,1 0 0 1 21,10V19A1,1 0 0 1 20,20H4A1,1 0 0 1 3,19V10A1,1 0 0 1 4,9Z" to false,
        "M6,6.5H18M8,4H16" to false,
        "M10,12L14.5,14.5L10,17Z" to true)
    // A strip of film: Movies.
    val Movies = icon("movies",
        "M5,3H19A1,1 0 0 1 20,4V20A1,1 0 0 1 19,21H5A1,1 0 0 1 4,20V4A1,1 0 0 1 5,3Z" to false,
        "M8,3V21M16,3V21M4,8H8M4,12H8M4,16H8M16,8H20M16,12H20M16,16H20" to false)
    val YouTube = icon("youtube",
        "M5,5.5H19A3,3 0 0 1 22,8.5V15.5A3,3 0 0 1 19,18.5H5A3,3 0 0 1 2,15.5V8.5A3,3 0 0 1 5,5.5Z" to false,
        "M10,9L15,12L10,15Z" to true)
    val Music = icon("music",
        "M9,18V5L20,3V16" to false,
        "M6,21A3,3 0 1 0 6,15A3,3 0 1 0 6,21Z" to false,
        "M17,19A3,3 0 1 0 17,13A3,3 0 1 0 17,19Z" to false)
    val Sports = icon("sports",
        "M12,21A9,9 0 1 0 12,3A9,9 0 1 0 12,21Z" to false,
        "M12,7L16,10L14.5,15H9.5L8,10Z" to false,
        "M12,3V7M16,10L20.5,8.5M14.5,15L17,19M9.5,15L7,19M8,10L3.5,8.5" to false)
    val Games = icon("games",
        "M7,7H17A5,5 0 0 1 22,12V13A4,4 0 0 1 15.5,16.2L14,15H10L8.5,16.2A4,4 0 0 1 2,13V12A5,5 0 0 1 7,7Z" to false,
        "M7,10V14M5,12H9" to false,
        "M15.5,11.5A1,1 0 1 0 15.5,9.5A1,1 0 1 0 15.5,11.5Z" to true,
        "M18,14A1,1 0 1 0 18,12A1,1 0 1 0 18,14Z" to true)
    val Recordings = icon("recordings",
        "M12,21A9,9 0 1 0 12,3A9,9 0 1 0 12,21Z" to false,
        "M12,16A4,4 0 1 0 12,8A4,4 0 1 0 12,16Z" to true)
    val Settings = icon("settings",
        "M12,15A3,3 0 1 0 12,9A3,3 0 1 0 12,15Z" to false,
        "M19.4,15A1.7,1.7 0 0 0 19.7,16.8L19.8,16.9A2,2 0 1 1 17,19.7L16.9,19.6A1.7,1.7 0 0 0 15,19.3A1.7,1.7 0 0 0 14,20.9V21A2,2 0 1 1 10,21V20.9A1.7,1.7 0 0 0 9,19.4A1.7,1.7 0 0 0 7.2,19.7L7.1,19.8A2,2 0 1 1 4.3,17L4.4,16.9A1.7,1.7 0 0 0 4.7,15A1.7,1.7 0 0 0 3.1,14H3A2,2 0 1 1 3,10H3.1A1.7,1.7 0 0 0 4.6,9A1.7,1.7 0 0 0 4.3,7.2L4.2,7.1A2,2 0 1 1 7,4.3L7.1,4.4A1.7,1.7 0 0 0 9,4.7A1.7,1.7 0 0 0 10,3.1V3A2,2 0 1 1 14,3V3.1A1.7,1.7 0 0 0 15,4.6A1.7,1.7 0 0 0 16.8,4.3L16.9,4.2A2,2 0 1 1 19.7,7L19.6,7.1A1.7,1.7 0 0 0 19.3,9A1.7,1.7 0 0 0 20.9,10H21A2,2 0 1 1 21,14H20.9A1.7,1.7 0 0 0 19.4,15Z" to false)
    val Files = icon("files",
        "M3,6A2,2 0 0 1 5,4H9L11,6H19A2,2 0 0 1 21,8V18A2,2 0 0 1 19,20H5A2,2 0 0 1 3,18Z" to false)
    val Web = icon("web",
        "M12,21A9,9 0 1 0 12,3A9,9 0 1 0 12,21Z" to false,
        "M3,12H21" to false,
        "M12,3C14.5,5.5 15.5,8.5 15.5,12C15.5,15.5 14.5,18.5 12,21C9.5,18.5 8.5,15.5 8.5,12C8.5,8.5 9.5,5.5 12,3Z" to false)
}
