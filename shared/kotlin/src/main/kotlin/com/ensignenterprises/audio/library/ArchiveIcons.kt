package com.ensignenterprises.audio.library

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp

@Suppress("MagicNumber")
internal object ArchiveIcons {
    val library =
        icon(
            "library",
            "M4 4V20 M9 4V20 M14 5L20 20",
        )
    val albums =
        icon(
            "albums",
            "M12 21a9 9 0 1 0 0 -18a9 9 0 1 0 0 18 M12 15a3 3 0 1 0 0 -6a3 3 0 1 0 0 6",
        )
    val stories =
        icon(
            "stories",
            "M3 17V12a9 9 0 0 1 18 0v5 M3 13h4v7H5q-2 0 -2 -3Z M21 13h-4v7h2q2 0 2 -3Z",
        )
    val recent =
        icon(
            "recent",
            "M3 12a9 9 0 1 0 2 -6L3 8 M3 3v5h5 M12 7v5l4 2",
        )
    val more =
        icon(
            "more",
            "M4 6H20 M4 12H20 M4 18H20",
        )
    val reader =
        icon(
            "reader",
            "M12 6Q7 3 2 5V20Q7 18 12 21Q17 18 22 20V5Q17 3 12 6V21",
        )
    val download =
        icon(
            "download",
            "M12 4V15 M7 10L12 15L17 10 M5 20H19",
        )
    val pause =
        icon(
            "pause",
            "M6,19h4V5H6v14zM14,5v14h4V5h-4z",
            filled = true,
        )
    val music =
        icon(
            "music",
            "M9 18V5l12-2v13M9 18a3 3 0 1 1-6 0a3 3 0 0 1 6 0zM21 16a3 3 0 1 1-6 0a3 3 0 0 1 6 0z",
        )

    val mark =
        icon(
            "mark",
            "M2 10v3M6 6v11M10 3v18M14 8v7M18 5v13M22 10v3",
            strokeWidth = 2f,
        )

    val qr =
        icon(
            "qr",
            "M4 3h6v6H4zM14 3h6v6h-6zM4 15h6v6H4zM14 15h3v3h-3zM20 15v.01M14 21h.01M20 21h.01M17.5 18.5v2.5",
            strokeWidth = 1.5f,
        )

    val server =
        icon(
            "server",
            "M4 3h16a1 1 0 0 1 1 1v5a1 1 0 0 1-1 1H4a1 1 0 0 1-1-1V4a1 1 0 0 1 1-1z" +
                "M4 14h16a1 1 0 0 1 1 1v5a1 1 0 0 1-1 1H4a1 1 0 0 1-1-1v-5a1 1 0 0 1 1-1zM7 6.5h.01M7 17.5h.01",
            strokeWidth = 1.5f,
        )

    private fun icon(
        name: String,
        data: String,
        filled: Boolean = false,
        strokeWidth: Float = 1.5f,
    ): ImageVector =
        ImageVector
            .Builder(name, 24.dp, 24.dp, 24f, 24f)
            .apply {
                addPath(
                    PathParser().parsePathString(data).toNodes(),
                    fill = if (filled) SolidColor(Color.White) else null,
                    stroke = if (filled) null else SolidColor(Color.White),
                    strokeLineWidth = strokeWidth,
                    strokeLineCap = StrokeCap.Round,
                    strokeLineJoin = StrokeJoin.Round,
                )
            }.build()
}
