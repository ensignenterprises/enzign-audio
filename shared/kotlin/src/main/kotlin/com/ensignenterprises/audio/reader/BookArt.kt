@file:Suppress("MagicNumber", "TooManyFunctions")

package com.ensignenterprises.audio.reader

import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntSize
import kotlin.math.roundToInt

internal val Gilt = Color(0xFFECCA82)
private val warm = Color(0xFFFFE8C4)
private val gilding =
    Brush.horizontalGradient(
        0f to Color(0xFF6D4D1C),
        0.28f to Color(0xFFD9B566),
        0.4f to Color(0xFFFBE7AE),
        0.62f to Color(0xFFC79A48),
        1f to Color(0xFF6D4D1C),
    )

internal fun shade(alpha: Float) = Color.Black.copy(alpha = alpha)

internal fun glow(alpha: Float) = warm.copy(alpha = alpha)

/** Repeats [image] over the whole area, each copy [width] wide. */
internal fun DrawScope.tile(
    image: ImageBitmap?,
    width: Float,
    offset: Offset = Offset.Zero,
    multiply: Boolean = false,
) {
    if (image == null) return
    val scale = width / image.width
    val brush = ShaderBrush(ImageShader(image, TileMode.Repeated, TileMode.Repeated))
    clipRect {
        withTransform({
            translate(offset.x, offset.y)
            scale(scale, scale, Offset.Zero)
        }) {
            drawRect(
                brush,
                -offset / scale,
                size / scale,
                blendMode = if (multiply) BlendMode.Multiply else BlendMode.SrcOver,
            )
        }
    }
}

internal fun DrawScope.stretch(
    image: ImageBitmap,
    alpha: Float = 1f,
    blendMode: BlendMode = BlendMode.SrcOver,
) {
    val area = IntSize(size.width.roundToInt(), size.height.roundToInt())
    drawImage(image, dstSize = area, alpha = alpha, blendMode = blendMode)
}

/** Text of a fixed size in a drawing: it's part of the picture, so it doesn't follow the system's text size. */
@Suppress("LongParameterList")
internal fun DrawScope.lettering(
    measurer: TextMeasurer,
    text: String,
    center: Offset,
    size: Float,
    maxWidth: Float,
    color: Color = Gilt,
    lines: Int = 1,
    shadow: Color = shade(0.75f),
): Float {
    fun measure(at: Float) =
        measurer.measure(
            text,
            TextStyle(
                color = color,
                fontSize = at.toSp(),
                lineHeight = (at * 1.16f).toSp(),
                fontFamily = FontFamily.Serif,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
                shadow = Shadow(shadow, Offset(0f, 1f), 0f),
            ),
            overflow = TextOverflow.Ellipsis,
            maxLines = lines,
            constraints = Constraints(maxWidth = maxWidth.roundToInt().coerceAtLeast(1)),
        )
    var layout = measure(size)
    if (layout.hasVisualOverflow) layout = measure(size * 0.8f)
    drawText(layout, topLeft = center - Offset(layout.size.width / 2f, layout.size.height / 2f))
    return layout.size.height.toFloat()
}

/** Draws once and keeps the result, so a moving or blurred shelf doesn't draw every book again. */
internal fun Modifier.picture(draw: DrawScope.() -> Unit) =
    graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen).drawBehind(draw)

/** Draws bindings. [measurer] is shared, so a title is measured once. */
internal class BookArt(
    private val pictures: ShelfPictures,
    private val measurer: TextMeasurer,
) {
    private fun DrawScope.binding(
        look: BookLook,
        tileWidth: Float,
        offset: Offset = Offset.Zero,
    ) {
        drawRect(look.color)
        tile(pictures[look.material], tileWidth, offset, multiply = look.dyed)
    }

    private fun DrawScope.giltLine(y: Float) {
        drawRect(gilding, Offset(0f, y), Size(size.width, size.height / 180), alpha = 0.85f)
    }

    private fun DrawScope.band(at: Float) {
        val top = size.height * at
        val height = size.height * 0.032f
        drawRect(
            Brush.verticalGradient(listOf(shade(0f), shade(0.5f), shade(0f)), top, top + height * 2),
            Offset(0f, top),
            Size(size.width, height * 2),
        )
        drawRect(
            Brush.verticalGradient(
                0f to glow(0.42f),
                0.45f to glow(0.06f),
                1f to shade(0.55f),
                startY = top,
                endY = top + height,
            ),
            Offset(0f, top),
            Size(size.width, height),
        )
        giltLine(top - size.height * 0.022f)
        giltLine(top + height + size.height * 0.018f)
    }

    private fun DrawScope.label(
        color: Color,
        top: Float,
        height: Float,
    ): Offset {
        val area = Rect(0f, size.height * top, size.width, size.height * (top + height))
        drawRect(color, area.topLeft, area.size)
        drawRect(
            Brush.horizontalGradient(
                0f to shade(0.7f),
                0.25f to shade(0f),
                0.36f to glow(0.16f),
                0.6f to shade(0f),
                1f to shade(0.7f),
            ),
            area.topLeft,
            area.size,
        )
        giltLine(area.top)
        giltLine(area.bottom)
        return area.center
    }

    fun DrawScope.spine(entry: ReaderSpine) {
        val look = bookLook(entry.name)
        val seed = coverHash(entry.book.title)
        val unit = size.height / 178
        val slide = Offset(-(seed % 97u).toFloat(), -(seed % 389u).toFloat()) * unit
        binding(look, if (look.dyed) 150 * unit else size.width, if (look.dyed) slide else Offset(0f, slide.y))
        drawRect(
            Brush.horizontalGradient(
                0f to shade(0.78f),
                0.15f to shade(0.22f),
                0.33f to glow(0.26f),
                0.5f to glow(0.05f),
                0.78f to shade(0.28f),
                1f to shade(0.82f),
            ),
        )
        if (look.leather) {
            listOf(0.15f, 0.37f, 0.59f, 0.81f).forEach { band(it) }
        } else {
            listOf(0.07f, 0.09f, 0.11f, 0.88f, 0.9f, 0.92f).forEach { giltLine(size.height * it) }
        }
        when {
            !look.dyed -> photographedLabels(entry, look, unit)
            entry.volume != null -> {
                upright(entry.name, 0.2f, 0.58f, unit)
                number(entry, 0.655f, look.label, unit)
            }
            else -> upright(entry.name, 0.2f, 0.79f, unit)
        }
        drawRect(
            Brush.verticalGradient(
                0f to glow(0.32f),
                0.012f to shade(0.25f),
                0.04f to shade(0f),
                0.74f to shade(0f),
                1f to shade(0.5f),
            ),
        )
    }

    private fun DrawScope.photographedLabels(
        entry: ReaderSpine,
        look: BookLook,
        unit: Float,
    ) {
        val words = if (look.journal) "Journal\nof\nDiscourses" else "Book\nof\nMormon"
        val textSize = minOf(7.2f * unit, size.width * 0.18f)
        lettering(measurer, words, label(look.label, 0.205f, 0.145f), textSize, size.width, lines = 3)
        if (entry.volume != null) number(entry, 0.425f, Color(0xFF17100D), unit)
    }

    private fun DrawScope.number(
        entry: ReaderSpine,
        top: Float,
        color: Color,
        unit: Float,
    ) {
        val textSize = minOf(19 * unit, size.width * 0.5f)
        lettering(measurer, "${entry.volume}", label(color, top, 0.145f), textSize, size.width)
        entry.part?.let {
            val under = Offset(size.width / 2, size.height * (top + 0.265f))
            lettering(measurer, romanNumeral(it), under, 11 * unit, size.width)
        }
    }

    private fun DrawScope.upright(
        text: String,
        top: Float,
        bottom: Float,
        unit: Float,
    ) {
        val center = Offset(size.width / 2, size.height * (top + bottom) / 2)
        val length = size.height * (bottom - top)
        rotate(-90f, center) { lettering(measurer, text, center, minOf(14 * unit, size.width * 0.5f), length) }
    }

    fun DrawScope.cover(entry: ReaderSpine) {
        val look = bookLook(entry.name)
        val photo = look.cover?.let(pictures::get)
        if (photo != null) {
            stretch(photo)
        } else {
            binding(look, size.width * 1.3f)
            tooling()
            lettering(
                measurer,
                entry.name,
                Offset(size.width * 0.53f, size.height * 0.3f),
                size.width * 0.115f,
                size.width * 0.68f,
                lines = 4,
            )
            entry.volume?.let {
                val under = Offset(size.width * 0.53f, size.height * 0.52f)
                val volume = listOfNotNull("$it", entry.part?.let(::romanNumeral)).joinToString(" · ")
                lettering(measurer, volume, under, size.width * 0.13f, size.width * 0.6f)
            }
        }
        coverLight()
    }

    private fun DrawScope.tooling() {
        val gold = Color(0xFFC79D50)
        val line = Stroke(size.width / 170)
        listOf(0f, 0.018f).forEach { gap ->
            val inset = size.width * gap
            drawRect(
                gold.copy(alpha = if (gap == 0f) 1f else 0.7f),
                Offset(size.width * 0.13f + inset, size.height * 0.06f + inset),
                Size(size.width * 0.8f - 2 * inset, size.height * 0.88f - 2 * inset),
                style = line,
            )
        }
        val center = Offset(size.width * 0.53f, size.height * 0.7f)
        listOf(0.13f, 0.1f).forEach { half ->
            val side = size.width * half
            rotate(45f, center) { drawRect(gold, center - Offset(side, side), Size(side * 2, side * 2), style = line) }
        }
    }

    /** The groove beside the spine and the light from above. */
    private fun DrawScope.coverLight() {
        drawRect(
            Brush.horizontalGradient(
                0f to shade(0.5f),
                0.03f to glow(0.2f),
                0.055f to shade(0.05f),
                0.075f to shade(0.42f),
                0.095f to glow(0.12f),
                0.14f to shade(0f),
            ),
        )
        drawRect(
            Brush.radialGradient(
                0f to glow(0.26f),
                0.55f to shade(0f),
                1f to shade(0.32f),
                center = Offset(size.width * 0.38f, size.height * 0.18f),
                radius = size.height * 0.95f,
            ),
        )
        drawRect(glow(0.28f), style = Stroke(size.width / 280))
    }

    /** What the reader sees of the cover once it has turned over: never its front. */
    fun DrawScope.inside(entry: ReaderSpine) {
        val look = bookLook(entry.name)
        binding(look, size.width)
        val edge = size.width * 0.035f
        withTransform({ inset(edge, edge * 0.8f, 0f, edge * 0.8f) }) {
            val lining = pictures[if (look.title != null) ShelfPicture.PAPER else ShelfPicture.MARBLED]
            if (lining == null) drawRect(ReaderColors.Paper) else stretch(lining)
            drawRect(
                Brush.horizontalGradient(
                    0f to shade(0.05f),
                    0.6f to shade(0f),
                    0.88f to shade(0.18f),
                    1f to shade(0.75f),
                ),
            )
        }
    }

    fun DrawScope.back(entry: ReaderSpine) = binding(bookLook(entry.name), size.width * 1.3f)
}
