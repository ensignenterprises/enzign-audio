@file:Suppress("MagicNumber")

package com.ensignenterprises.audio.reader

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/** Line icons that Material's core set doesn't have. */
internal object ReaderIcons {
    private const val RIBBON = "M7 4H17V20L12 16L7 20Z"

    val Bookmark = icon("Bookmark", RIBBON)
    val Book =
        icon("Book", "M12 6C10 4.5 7 4 3 4V18C7 18 10 18.5 12 20C14 18.5 17 18 21 18V4C17 4 14 4.5 12 6Z " + "M12 6V20")
    val People =
        icon(
            "People",
            "M9 11a3.5 3.5 0 1 0 0 -7a3.5 3.5 0 0 0 0 7Z M2.5 20a6.5 6.5 0 0 1 13 0 " +
                "M16 4.5a3.5 3.5 0 0 1 0 6.5 M18 14.5a6.5 6.5 0 0 1 3.5 5.5",
        )
    val Upload = icon("Upload", "M12 16V4 M7 9L12 4L17 9 M4 16V20H20V16")
    val Download = icon("Download", "M12 4V16 M7 11L12 16L17 11 M4 16V20H20V16")
    val Refresh = icon("Refresh", "M20 12a8 8 0 1 1 -2.5 -5.800 M20 3V8H15")
    val BookmarkOn = icon("BookmarkOn", RIBBON, filled = true)
    val Highlight = icon("Highlight", "M4 20H11 M13 5L19 11L12 18H8L6 16V12Z")
    val Chapters = icon("Chapters", "M4 6H20 M4 12H20 M4 18H14")
    val Clock = icon("Clock", "M12 3a9 9 0 1 0 0 18a9 9 0 0 0 0 -18Z M12 7V12L15 14")
    val Guide = icon("Guide", "M4 5H20 M4 19H20 M3 9H21V15H3Z")
    val Pause = icon("Pause", "M9 5V19 M15 5V19")
    val Return = icon("Return", "M9 6L4 11L9 16 M4 11H14a5 5 0 0 1 0 9H11")
    val Bright =
        icon(
            "Bright",
            "M12 7.5a4.5 4.5 0 1 0 0 9a4.5 4.5 0 0 0 0 -9Z M12 2V4 M12 20V22 M2 12H4 M20 12H22 " +
                "M4.9 4.9L6.3 6.3 M17.7 17.7L19.1 19.1 M4.9 19.1L6.3 17.7 M17.7 6.3L19.1 4.9",
        )
    val Dim =
        icon(
            "Dim",
            "M12 8.5a3.5 3.5 0 1 0 0 7a3.5 3.5 0 0 0 0 -7Z M12 4.5V4.6 M12 19.4V19.5 M4.5 12H4.6 M19.4 12H19.5 " +
                "M6.7 6.7L6.8 6.8 M17.2 17.2L17.3 17.3 M6.7 17.3L6.8 17.2 M17.2 6.8L17.3 6.7",
        )
    val Search = icon("Search", "M10.5 4a6.5 6.5 0 1 0 0 13a6.5 6.5 0 0 0 0 -13Z M15.5 15.5L20 20")
    val Sleep = icon("Sleep", "M20 14A8 8 0 1 1 10 4A6.5 6.5 0 0 0 20 14Z")
    val Speak = icon("Speak", "M4 9H8L13 5V19L8 15H4Z M17 9a4 4 0 0 1 0 6")
    val PreviousChapter = icon("PreviousChapter", "M6 5V19 M18 6L10 12L18 18")
    val NextChapter = icon("NextChapter", "M18 5V19 M6 6L14 12L6 18")

    private fun icon(
        name: String,
        path: String,
        filled: Boolean = false,
    ): ImageVector =
        ImageVector
            .Builder(name, 24.dp, 24.dp, 24f, 24f)
            .addPath(
                addPathNodes(path),
                fill = if (filled) SolidColor(Color.Black) else null,
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.5f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ).build()
}
