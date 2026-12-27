@file:Suppress("MagicNumber")

package com.ensignenterprises.audio.reader

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal object ReaderColors {
    val Background = Color(0xFF12100D)
    val Surface = Color(0xFF1C1915)
    val Ivory = Color(0xFFF1EBE1)
    val Muted = Color(0xFFB4A99A)
    val Accent = Color(0xFFD9A35B)
    val Line = Color(0xFF46392D)
    val Paper = Color(0xFFF0E3CC)
    val Ink = Color(0xFF37291F)
    val Ribbon = Color(0xFFAC4735)
}

internal data class ReaderBinding(
    val cloth: Color,
    val shadow: Color,
    val image: Color,
    val foil: Color,
    val style: ReaderCoverStyle = ReaderCoverStyle.CLOTH,
)

private val bindings =
    listOf(
        ReaderBinding(Color(0xFF274759), Color(0xFF132630), Color(0xFF597B80), Color(0xFFD9BE8D)),
        ReaderBinding(Color(0xFF693A32), Color(0xFF361E1C), Color(0xFFAA6954), Color(0xFFF2D5A3)),
        ReaderBinding(Color(0xFF3E503C), Color(0xFF212D21), Color(0xFF778365), Color(0xFFE0CA95)),
        ReaderBinding(Color(0xFF5B435A), Color(0xFF2F2336), Color(0xFF897282), Color(0xFFE8CAA0)),
        ReaderBinding(Color(0xFF755035), Color(0xFF3D2D1D), Color(0xFFAA804D), Color(0xFFF1D6A3)),
    )

internal fun binding(title: String): ReaderBinding {
    val seed = coverHash(title)
    val base = bindings[((seed shr 8) % bindings.size.toUInt()).toInt()]
    return when (val style = coverStyle(title)) {
        ReaderCoverStyle.PAPER ->
            ReaderBinding(base.foil, Color(0xFFA28569), ReaderColors.Paper, ReaderColors.Ink, style)
        else -> base.copy(style = style)
    }
}

@Composable
internal fun BookCover(
    title: String,
    binding: ReaderBinding,
    bookmarked: Boolean,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(topStart = 3.dp, topEnd = 8.dp, bottomEnd = 8.dp, bottomStart = 3.dp)
    Box(
        modifier
            .clip(shape)
            .background(binding.shadow)
            .border(1.dp, binding.foil.copy(alpha = 0.32f), shape),
    ) {
        Canvas(Modifier.fillMaxSize()) {
            drawBinding(binding, coverHash(title))
            drawRect(Color.Black.copy(alpha = 0.24f), size = Size(size.width * 0.065f, size.height))
            drawLine(
                binding.foil.copy(alpha = 0.40f),
                Offset(size.width * 0.075f, 0f),
                Offset(size.width * 0.075f, size.height),
            )
        }
        Text(
            title,
            modifier = Modifier.align(Alignment.TopCenter).padding(start = 15.dp, end = 10.dp, top = 16.dp),
            color = binding.foil,
            fontFamily = FontFamily.Serif,
            fontSize = 18.sp,
            lineHeight = 20.sp,
            textAlign = TextAlign.Center,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
        )
        if (bookmarked) {
            BookRibbon(Modifier.align(Alignment.TopEnd).padding(end = 12.dp))
        }
    }
}

@Composable
internal fun BookRibbon(
    modifier: Modifier = Modifier,
    color: Color = ReaderColors.Ribbon,
) {
    Canvas(modifier.size(12.dp, 27.dp)) {
        drawPath(
            Path().apply {
                moveTo(0f, 0f)
                lineTo(size.width, 0f)
                lineTo(size.width, size.height)
                lineTo(size.width / 2, size.height * 0.85f)
                lineTo(0f, size.height)
                close()
            },
            color,
        )
    }
}

@Composable
internal fun WoodenShelf(modifier: Modifier = Modifier) {
    Canvas(modifier) {
        drawRect(
            Brush.verticalGradient(
                0f to Color(0xFFAA754D),
                0.17f to Color(0xFF855536),
                0.80f to Color(0xFF57331F),
                1f to Color(0xFF25170F),
            ),
        )
        repeat(4) { line ->
            val y = size.height * (0.18f + line * 0.15f)
            val path =
                Path().apply {
                    moveTo(0f, y)
                    cubicTo(size.width * 0.28f, y - 2f, size.width * 0.7f, y + 3f, size.width, y - 1f)
                }
            drawPath(
                path,
                Color.Black.copy(alpha = 0.17f),
                style =
                    androidx.compose.ui.graphics.drawscope
                        .Stroke(1.dp.toPx()),
            )
        }
    }
}

private fun DrawScope.drawBinding(
    binding: ReaderBinding,
    seed: UInt,
) {
    drawRect(Brush.horizontalGradient(listOf(binding.shadow, binding.cloth, binding.cloth, binding.shadow)))
    val inset = size.width * 0.09f
    val stroke = Stroke(1.dp.toPx())
    when (binding.style) {
        ReaderCoverStyle.CLOTH, ReaderCoverStyle.LEATHER -> {
            val grooves = if (binding.style == ReaderCoverStyle.LEATHER) 55 else 95
            repeat(grooves) { index ->
                val x = size.width * ((seed + index.toUInt() * 83u) % 257u).toFloat() / 257f
                val y = size.height * ((seed + index.toUInt() * 37u) % 263u).toFloat() / 263f
                drawLine(Color.Black.copy(alpha = 0.15f), Offset(x, y), Offset(x + 3, y + 1))
            }
            drawRect(
                binding.foil.copy(alpha = 0.65f),
                Offset(inset, inset),
                Size(size.width - inset * 2, size.height - inset * 2),
                style = stroke,
            )
            if (binding.style == ReaderCoverStyle.LEATHER) {
                drawRect(
                    binding.foil.copy(alpha = 0.40f),
                    Offset(inset + 4, inset + 4),
                    Size(size.width - inset * 2 - 8, size.height - inset * 2 - 8),
                    style = stroke,
                )
            }
        }
        ReaderCoverStyle.PAPER ->
            drawRect(
                binding.image,
                Offset(inset, size.height * 0.13f),
                Size(size.width - 2 * inset, size.height * 0.47f),
            )
        ReaderCoverStyle.BANDS ->
            repeat(3) { band ->
                drawRect(
                    binding.image,
                    Offset(0f, size.height * (0.54f + band * 0.10f)),
                    Size(size.width, size.height * 0.035f),
                )
            }
    }
}
