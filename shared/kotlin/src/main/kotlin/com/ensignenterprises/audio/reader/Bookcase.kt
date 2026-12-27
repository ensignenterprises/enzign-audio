@file:Suppress("MagicNumber")

package com.ensignenterprises.audio.reader

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal val PostWidth = 15.dp
internal val BayHeight = 218.dp

private fun DrawScope.wood(
    pictures: ShelfPictures,
    width: Float,
    offset: Offset = Offset.Zero,
) {
    drawRect(ReaderColors.Wood)
    tile(pictures[ShelfPicture.WOOD], width.dp.toPx(), Offset(offset.x.dp.toPx(), offset.y.dp.toPx()))
}

/** The back and sides of the whole case, behind everything that scrolls. */
internal fun Modifier.bookcase(pictures: ShelfPictures) =
    drawBehind {
        wood(pictures, 420f)
        drawRect(shade(0.72f))
    }

/** The upright boards on both sides, drawn by each shelf so they scroll along. */
private fun DrawScope.posts(pictures: ShelfPictures) {
    val width = PostWidth.toPx()
    listOf(0f, size.width - width).forEach { left ->
        drawContext.canvas.save()
        drawContext.canvas.clipRect(left, 0f, left + width, size.height)
        wood(pictures, 420f)
        val outer = if (left == 0f) 0f else size.width
        drawRect(
            Brush.horizontalGradient(
                0f to shade(0.55f),
                0.22f to glow(0.2f),
                0.45f to shade(0.05f),
                0.72f to shade(0.42f),
                0.8f to glow(0.13f),
                1f to shade(0.6f),
                startX = outer,
                endX = if (left == 0f) width else left,
            ),
        )
        drawContext.canvas.restore()
    }
}

/** The top of the case, with the name of the screen and its buttons. */
@Composable
internal fun BookcaseCrown(
    title: String,
    onBack: (() -> Unit)?,
    actions: @Composable RowScope.() -> Unit,
) {
    val pictures = LocalShelfPictures.current
    Row(
        Modifier
            .fillMaxWidth()
            .drawBehind {
                wood(pictures, 520f)
                drawRect(
                    Brush.verticalGradient(
                        0f to shade(0.72f),
                        0.72f to shade(0.18f),
                        0.9f to glow(0.24f),
                        0.94f to shade(0.35f),
                        1f to shade(0.65f),
                    ),
                )
            }.heightIn(min = 64.dp)
            .padding(start = if (onBack == null) 22.dp else 6.dp, end = 10.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        onBack?.let { IconButton(onClick = it) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } }
        Text(
            title,
            Modifier.weight(1f).semantics { heading() },
            fontFamily = FontFamily.Serif,
            fontSize = 30.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style =
                androidx.compose.ui.text
                    .TextStyle(shadow = Shadow(Color.Black, Offset(0f, 3f), 6f)),
        )
        actions()
    }
}

/** One opening of the case, lit from the front, with books standing on its floor. */
@Composable
internal fun BookcaseBay(
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    val pictures = LocalShelfPictures.current
    Box(
        modifier
            .fillMaxWidth()
            .height(BayHeight)
            .drawBehind {
                wood(pictures, 300f)
                drawRect(
                    Brush.verticalGradient(
                        0f to shade(0.92f),
                        0.16f to shade(0.62f),
                        0.55f to shade(0.42f),
                        1f to shade(0.72f),
                    ),
                )
                drawRect(
                    Brush.radialGradient(
                        listOf(Color(0xFFFFBE6E).copy(alpha = 0.2f), Color.Transparent),
                        Offset(size.width / 2, size.height * 0.62f),
                        size.width.coerceAtMost(size.height * 2.4f) * 0.7f,
                    ),
                )
                val floor = 13.dp.toPx()
                drawRect(
                    Brush.verticalGradient(
                        listOf(shade(0.75f), glow(0.16f)),
                        size.height - floor,
                        size.height,
                    ),
                    Offset(0f, size.height - floor),
                    Size(size.width, floor),
                )
                val side = PostWidth.toPx()
                val deep = 22.dp.toPx()
                drawRect(Brush.horizontalGradient(listOf(shade(0.85f), shade(0f)), side, side + deep))
                val right = size.width - side
                drawRect(Brush.horizontalGradient(listOf(shade(0f), shade(0.85f)), right - deep, right))
                posts(pictures)
            }.padding(horizontal = PostWidth),
        content = content,
    )
}

/** The front edge of a shelf. Its brass plate names the books above it. */
@Composable
internal fun BookcaseBoard(
    title: String? = null,
    repeated: Boolean = false,
) {
    val pictures = LocalShelfPictures.current
    Box(
        Modifier
            .fillMaxWidth()
            .drawBehind {
                posts(pictures)
                val left = PostWidth.toPx() - 2.dp.toPx()
                drawContext.canvas.save()
                drawContext.canvas.clipRect(left, 0f, size.width - left, size.height)
                wood(pictures, 460f, Offset(130f, 210f))
                drawRect(
                    Brush.verticalGradient(
                        0f to glow(0.62f),
                        0.07f to glow(0.2f),
                        0.45f to glow(0.06f),
                        0.7f to shade(0.28f),
                        0.76f to shade(0.6f),
                        0.8f to glow(0.14f),
                        1f to shade(0.45f),
                    ),
                )
                drawContext.canvas.restore()
            }.heightIn(min = 27.dp)
            .padding(horizontal = 24.dp, vertical = 3.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (title != null) {
            Text(
                title,
                Modifier
                    .drawBehind { plate() }
                    .padding(horizontal = 17.dp, vertical = 1.dp)
                    .widthIn(max = 320.dp)
                    .then(if (repeated) Modifier.clearAndSetSemantics { } else Modifier.semantics { heading() }),
                color = Color(0xFF2C1C08),
                fontFamily = FontFamily.Serif,
                fontWeight = FontWeight.SemiBold,
                fontSize = 12.sp,
                lineHeight = 16.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private fun DrawScope.plate() {
    val round = CornerRadius(2.dp.toPx())
    drawRoundRect(shade(0.8f), Offset(0f, 1.5.dp.toPx()), size, round)
    drawRoundRect(
        Brush.verticalGradient(
            0f to Color(0xFFF0D796),
            0.38f to Color(0xFFC39A4E),
            0.6f to Color(0xFFA77C34),
            1f to Color(0xFFD7B469),
        ),
        cornerRadius = round,
    )
    listOf(8.dp.toPx(), size.width - 8.dp.toPx()).forEach { x ->
        drawCircle(Color(0xFF6D4A14), 2.2.dp.toPx(), Offset(x, size.height / 2))
        drawCircle(Color(0xFFFFF0BD), 1.dp.toPx(), Offset(x - 0.6.dp.toPx(), size.height / 2 - 0.6.dp.toPx()))
    }
}

/** Stained leather, for the bar above the first shelf. */
internal fun Modifier.leatherBar(pictures: ShelfPictures) =
    graphicsLayer {
        clip = true
        shape =
            androidx.compose.foundation.shape
                .RoundedCornerShape(10.dp)
    }.drawBehind {
        drawRect(Color(0xFF40261A))
        tile(pictures[ShelfPicture.LEATHER], 190.dp.toPx(), multiply = true)
        drawRect(Brush.verticalGradient(listOf(glow(0.2f), shade(0f), shade(0.35f))))
    }

@Composable
internal fun BookRibbon(
    modifier: Modifier = Modifier,
    color: Color,
) {
    Canvas(modifier.size(12.dp, 27.dp)) {
        val path =
            Path().apply {
                lineTo(size.width, 0f)
                lineTo(size.width, size.height)
                lineTo(size.width / 2, size.height * 0.85f)
                lineTo(0f, size.height)
                close()
            }
        drawPath(path, color)
    }
}
