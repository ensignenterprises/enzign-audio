@file:Suppress("MagicNumber")

package com.ensignenterprises.audio.reader

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import com.ensignenterprises.audio.platform.LocalAppFiles
import com.ensignenterprises.audio.platform.LocalDecodeImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

internal object ReaderColors {
    val Background = Color(0xFF12100D)
    val Surface = Color(0xFF1C1915)
    val Ivory = Color(0xFFF1EBE1)
    val Muted = Color(0xFFB4A99A)
    val Accent = Color(0xFFD9A35B)
    val Line = Color(0xFF46392D)
    val Paper = Color(0xFFE6D5B0)
    val Ink = Color(0xFF2B1D13)
    val Wood = Color(0xFF3A2113)
}

/** The photographs in shared/assets/bookshelf. */
internal enum class ShelfPicture(
    val file: String,
) {
    WOOD("wood"),
    LEATHER("leather"),
    LINEN("linen"),
    PAPER("paper"),
    MARBLED("marbled"),
    JOURNAL_COVER("journal-cover"),
    JOURNAL_SPINE("journal-spine"),
    MORMON_COVER("mormon-cover"),
    MORMON_SPINE("mormon-spine"),
    MORMON_TITLE("mormon-title"),
}

/** Books are drawn in plain colors until the pictures have loaded. */
internal typealias ShelfPictures = Map<ShelfPicture, ImageBitmap>

internal val LocalShelfPictures = staticCompositionLocalOf<ShelfPictures> { emptyMap() }

@Composable
internal fun rememberShelfPictures(): ShelfPictures {
    val open = LocalAppFiles.current
    val decode = LocalDecodeImage.current
    val pictures by produceState<ShelfPictures>(emptyMap(), open, decode) {
        value =
            withContext(Dispatchers.IO) {
                ShelfPicture.entries
                    .mapNotNull { picture ->
                        try {
                            val bytes = open("bookshelf/${picture.file}.webp").use { it.readBytes() }
                            decode(bytes)?.let { picture to it }
                        } catch (_: IOException) {
                            null
                        }
                    }.toMap()
            }
    }
    return pictures
}

/** What a book is bound in. */
internal data class BookLook(
    val color: Color,
    val label: Color,
    val material: ShelfPicture,
    val cover: ShelfPicture? = null,
    val title: ShelfPicture? = null,
) {
    /** A photographed binding keeps its own color; plain leather and linen are dyed. */
    val dyed get() = cover == null
    val leather get() = material != ShelfPicture.LINEN
    val journal get() = cover == ShelfPicture.JOURNAL_COVER
}

private val journal =
    BookLook(Color(0xFF20222F), Color(0xFF5A1512), ShelfPicture.JOURNAL_SPINE, ShelfPicture.JOURNAL_COVER)
private val mormon =
    BookLook(
        Color(0xFF5A3519),
        Color(0xFF120C0A),
        ShelfPicture.MORMON_SPINE,
        ShelfPicture.MORMON_COVER,
        ShelfPicture.MORMON_TITLE,
    )
private val dyes = listOf(0xFF7C1F1A, 0xFF2C5470, 0xFF4D6B4A, 0xFF8D6A34, 0xFF3C5A45, 0xFF6B3F5C, 0xFF5B2A1C)
private val journalName = Regex("""^(the )?journal of discourses\b.*""", RegexOption.IGNORE_CASE)
private val mormonName = Regex("""^(the )?book of mormon(\s*[:;,(—–-].*)?$""", RegexOption.IGNORE_CASE)

/** The two books with photographs of an original copy get those. The volumes of a set match. */
internal fun bookLook(name: String): BookLook =
    when {
        journalName.matches(name.trim()) -> journal
        mormonName.matches(name.trim()) -> mormon
        else -> {
            val seed = coverHash(name.lowercase())
            BookLook(
                Color(dyes[((seed shr 8) % dyes.size.toUInt()).toInt()]),
                Color(0xFF17100D),
                if (seed % 2u == 0u) ShelfPicture.LEATHER else ShelfPicture.LINEN,
            )
        }
    }

internal fun romanNumeral(number: Int): String {
    var rest = number
    return buildString {
        for ((value, letters) in ROMAN) {
            while (rest >= value) {
                append(letters)
                rest -= value
            }
        }
    }
}

private val ROMAN =
    listOf(
        100 to "C",
        90 to "XC",
        50 to "L",
        40 to "XL",
        10 to "X",
        9 to "IX",
        5 to "V",
        4 to "IV",
        1 to "I",
    )
