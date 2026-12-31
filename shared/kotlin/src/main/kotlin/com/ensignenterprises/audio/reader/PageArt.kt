@file:Suppress("MagicNumber")

package com.ensignenterprises.audio.reader

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextMeasurer

/** Draws what is between the covers, and the slips and ribbons that mark a place. */
internal class PageArt(
    private val pictures: ShelfPictures,
    private val measurer: TextMeasurer,
) {
    /** Printed text: ink on paper has no shadow. */
    private fun DrawScope.print(
        text: String,
        center: Offset,
        textSize: Float,
        maxWidth: Float,
        lines: Int = 1,
    ) {
        lettering(measurer, text, center, textSize, maxWidth, ReaderColors.Ink, lines, shadow = Color.Transparent)
    }

    /** The closed pages from above or below. */
    fun DrawScope.pageEdges() {
        drawRect(Color(0xFFD9C8A4))
        val gap = size.height / 14
        repeat(14) { drawRect(Color(0xFFA8946D), Offset(0f, it * gap), Size(size.width, gap * 0.4f)) }
    }

    /** The title page, or the photograph of the original one. */
    fun DrawScope.page(
        entry: ReaderSpine,
        document: ReaderDocument?,
    ) {
        val photo = bookLook(entry.name).title?.let(pictures::get)
        if (photo != null) {
            stretch(photo)
        } else {
            drawRect(ReaderColors.Paper)
            pictures[ShelfPicture.PAPER]?.let { stretch(it, 0.55f, BlendMode.Multiply) }
            titlePage(entry, document)
        }
        drawRect(
            Brush.horizontalGradient(
                0f to shade(0.55f),
                0.07f to shade(0.2f),
                0.26f to shade(0f),
                0.9f to shade(0f),
                1f to shade(0.14f),
            ),
        )
        val leaf = size.width / 100
        repeat(3) {
            drawRect(shade(0.3f), Offset(size.width - leaf * (1 + it * 1.5f), 0f), Size(leaf * 0.4f, size.height))
        }
    }

    private fun DrawScope.titlePage(
        entry: ReaderSpine,
        document: ReaderDocument?,
    ) {
        val unit = size.width / 166
        val middle = size.width * 0.52f
        val width = size.width * 0.8f
        val ink = ReaderColors.Ink
        print(entry.name, Offset(middle, 62 * unit), 20 * unit, width, lines = 4)
        document?.author?.let { print(it, Offset(middle, 122 * unit), 13 * unit, width, lines = 2) }
        drawRect(ink.copy(alpha = 0.7f), Offset(middle - 21 * unit, 143 * unit), Size(42 * unit, unit))
        entry.volume?.let { print("Volume ${romanNumeral(it)}", Offset(middle, 164 * unit), 16 * unit, width) }
        entry.part?.let { print("Part ${romanNumeral(it)}", Offset(middle, 186 * unit), 13 * unit, width) }
        foot(entry, document)
    }

    /** How long the book is and how far it has been read, at the foot of the title page. */
    private fun DrawScope.foot(
        entry: ReaderSpine,
        document: ReaderDocument?,
    ) {
        val unit = size.width / 166
        val notes =
            listOfNotNull(
                document?.let { "${it.chapters.size}" to FootMark.CHAPTERS },
                if (entry.book.lastOpened > 0) "${entry.book.position.percent}%" to FootMark.PLACE else null,
            )
        val y = 232 * unit
        notes.forEachIndexed { index, (text, mark) ->
            val x = size.width * 0.52f + (index - (notes.size - 1) / 2f) * 58 * unit
            val left = x - 21 * unit
            val stroke = Stroke(1.1f * unit)
            val ink = ReaderColors.Ink
            when (mark) {
                FootMark.CHAPTERS ->
                    listOf(-4f, 0f, 4f).forEach {
                        drawRect(ink, Offset(left, y + it * unit - unit / 2), Size(11 * unit, 1.1f * unit))
                    }
                FootMark.PLACE -> {
                    val ribbon =
                        Path().apply {
                            moveTo(left + 2 * unit, y - 6 * unit)
                            lineTo(left + 9 * unit, y - 6 * unit)
                            lineTo(left + 9 * unit, y + 6 * unit)
                            lineTo(left + 5.5f * unit, y + 3 * unit)
                            lineTo(left + 2 * unit, y + 6 * unit)
                            close()
                        }
                    drawPath(ribbon, ink, style = stroke)
                }
            }
            print(text, Offset(x + 8 * unit, y), 13 * unit, 40 * unit)
        }
    }

    private enum class FootMark { CHAPTERS, PLACE }

    /** The slip of paper that marks how far a book has been read. */
    fun DrawScope.slip(entry: ReaderSpine) {
        drawRect(ReaderColors.Paper)
        tile(pictures[ShelfPicture.PAPER], size.width * 4, multiply = true)
        drawRect(Brush.horizontalGradient(0f to shade(0.18f), 0.3f to shade(0f), 1f to shade(0.14f)))
        val percent = Offset(size.width / 2, size.height * 0.19f)
        print("${entry.book.position.percent}%", percent, size.width * 0.36f, size.width)
        if (entry.volume != null) {
            // Volumes in the same binding look alike from the front.
            val volume = listOfNotNull("${entry.volume}", entry.part?.let(::romanNumeral)).joinToString(" ")
            print(volume, Offset(size.width / 2, size.height * 0.44f), size.width * 0.34f, size.width)
        }
    }

    fun DrawScope.ribbon() {
        val path =
            Path().apply {
                lineTo(size.width, 0f)
                lineTo(size.width, size.height)
                lineTo(size.width / 2, size.height * 0.86f)
                lineTo(0f, size.height)
                close()
            }
        drawPath(path, Brush.horizontalGradient(listOf(Color(0xFF5E1712), Color(0xFFB04034), Color(0xFF6D1D17))))
    }
}
