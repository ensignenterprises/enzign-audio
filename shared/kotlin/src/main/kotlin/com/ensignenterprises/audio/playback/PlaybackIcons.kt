@file:Suppress("MagicNumber")

package com.ensignenterprises.audio.playback

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

internal val SkipNextIcon =
    ImageVector
        .Builder("Skip next", 24.dp, 24.dp, 24f, 24f)
        .path(fill = SolidColor(Color.Black)) {
            moveTo(6f, 5f)
            lineTo(16f, 12f)
            lineTo(6f, 19f)
            close()
            moveTo(18f, 5f)
            horizontalLineTo(20f)
            verticalLineTo(19f)
            horizontalLineTo(18f)
            close()
        }.build()

internal val SkipPreviousIcon =
    ImageVector
        .Builder("Skip previous", 24.dp, 24.dp, 24f, 24f)
        .path(fill = SolidColor(Color.Black)) {
            moveTo(18f, 5f)
            lineTo(8f, 12f)
            lineTo(18f, 19f)
            close()
            moveTo(4f, 5f)
            horizontalLineTo(6f)
            verticalLineTo(19f)
            horizontalLineTo(4f)
            close()
        }.build()

internal val ShuffleIcon =
    ImageVector
        .Builder("Shuffle", 24.dp, 24.dp, 24f, 24f)
        .path(stroke = SolidColor(Color.Black), strokeLineWidth = 2f) {
            moveTo(3f, 6f)
            horizontalLineTo(7f)
            lineTo(17f, 18f)
            horizontalLineTo(21f)
            moveTo(3f, 18f)
            horizontalLineTo(7f)
            lineTo(9f, 15.6f)
            moveTo(13f, 10.8f)
            lineTo(17f, 6f)
            horizontalLineTo(21f)
            moveTo(18f, 3f)
            lineTo(21f, 6f)
            lineTo(18f, 9f)
            moveTo(18f, 15f)
            lineTo(21f, 18f)
            lineTo(18f, 21f)
        }.build()
