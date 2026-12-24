package com.ensignenterprises.audio.library

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.sin
import kotlin.random.Random

@Composable
internal fun Cover(
    entry: ShelfEntry,
    width: Dp,
) {
    val ratio = if (entry.book) BOOK_RATIO else 1f
    val modifier = Modifier.width(width).aspectRatio(ratio)
    val art = entry.album ?: entry
    Cover(art.title, modifier, entry.book, art.key.takeUnless { entry.folderCard }, edge = width / ratio)
}

// Keep the title-based tile while loading and when artwork is unavailable.
@Suppress("MagicNumber")
@Composable
internal fun Cover(
    title: String,
    modifier: Modifier = Modifier,
    book: Boolean = false,
    itemKey: String? = null,
    edge: Dp = Dp.Infinity,
) {
    val artwork = libraryImage(itemKey, edge)
    val shape = RoundedCornerShape(if (book) 4.dp else 10.dp)
    if (artwork != null) {
        Image(artwork, null, modifier.clip(shape), contentScale = ContentScale.Crop)
        return
    }
    val seed = title.hashCode()
    val colors = listOf(0xFFE66540, 0xFF194559, 0xFF34442F, 0xFF633749, 0xFF28405D, 0xFFAC5534)
    val pattern = (seed ushr 4) and 7
    val sky = Color(colors[pattern % colors.size])
    Box(modifier.clip(shape).background(sky)) {
        Canvas(Modifier.matchParentSize()) {
            val rng = Random(seed)
            val sun = Color(0xFFFFDF9D)
            val x = size.width
            val y = size.height
            val center = Offset(x * (.38f + rng.nextFloat() * .28f), y * if (book).55f else .36f)
            when (pattern) {
                3, 7 -> orbits(center, sun)
                4, 5 -> blossoms(rng)
                0, 1 -> {
                    drawCircle(sun, x * .22f, center)
                    hills(rng, sky)
                }
                else -> {
                    repeat(16) {
                        val radius = x * (.2f + it * .035f)
                        drawOval(
                            sun.copy(alpha = .72f),
                            center - Offset(radius, radius * .72f),
                            Size(radius * 2, radius * 1.44f),
                            style = Stroke(x * .003f),
                        )
                    }
                    drawCircle(sun, x * .19f, center)
                    drawCircle(sky, x * .17f, center + Offset(x * .055f, -x * .04f))
                }
            }
            if (book) drawRect(Color.Black.copy(alpha = .22f), Offset(x * .04f, 0f), Size(x * .02f, y))
        }
    }
}

@Suppress("MagicNumber")
private fun DrawScope.hills(
    random: Random,
    sky: Color,
) {
    val x = size.width
    val y = size.height
    val ink = Color(0xFF10232B)
    repeat(5) { layer ->
        val path = Path()
        path.moveTo(0f, y)
        val phase = random.nextFloat() * 5
        repeat(121) { i ->
            val level =
                .50f + layer * .087f + sin(i * .046f + phase) * .095f +
                    sin(i * .16f + layer) * .024f + random.nextFloat() * .016f
            path.lineTo(x * i / 120, y * level)
        }
        path.lineTo(x, y)
        path.close()
        drawPath(
            path,
            androidx.compose.ui.graphics
                .lerp(sky, ink, (layer + 1) / 5f),
        )
    }
    val water =
        Path().apply {
            moveTo(x * .55f, y * .73f)
            cubicTo(x * .22f, y * .84f, x * .92f, y * .78f, x * .14f, y)
            lineTo(x * .48f, y)
            cubicTo(x * .88f, y * .79f, x * .29f, y * .85f, x * .55f, y * .73f)
        }
    drawPath(water, Color(0xFFF6D498))
}

@Suppress("MagicNumber")
private fun DrawScope.orbits(
    center: Offset,
    ink: Color,
) {
    repeat(23) { ring ->
        val width = size.width * (.18f + ring * .045f)
        val height = size.height * (.12f + ring * .014f)
        rotate(-50f + ring * 3f, center) {
            drawOval(ink, center - Offset(width, height) / 2f, Size(width, height), style = Stroke(size.width * .009f))
        }
    }
}

@Suppress("MagicNumber")
private fun DrawScope.blossoms(random: Random) {
    drawRect(Color(0xFFEAD9B6))
    val petals = listOf(Color(0xFFBD392C), Color(0xFF235341), Color(0xFFE97752))
    repeat(12) { flower ->
        val center = Offset(random.nextFloat() * size.width, random.nextFloat() * size.height)
        val radius = size.width * (.09f + random.nextFloat() * .16f)
        repeat(8) { petal ->
            rotate(petal * 45f + flower, center) {
                val corner = center - Offset(radius * .26f, radius)
                drawOval(petals[flower % petals.size], corner, Size(radius * .52f, radius))
            }
        }
        drawCircle(Color(0xFF382318), radius * .21f, center)
    }
}
