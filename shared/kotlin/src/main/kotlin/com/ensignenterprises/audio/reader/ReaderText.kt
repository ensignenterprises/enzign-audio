package com.ensignenterprises.audio.reader

import com.ensignenterprises.audio.api.models.EbookMark
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import kotlin.math.abs

internal const val MAX_BOOK_BYTES = 8 * 1024 * 1024
internal const val MAX_READER_BOOKS = 100
private const val MAX_TITLE_LENGTH = 120
private const val BYLINE_SEARCH_LINES = 12
private const val MAX_BLOCK_LENGTH = 960

internal data class ReaderChapter(
    val title: String,
    val blocks: List<String>,
)

internal data class ReaderPosition(
    val chapter: Int = 0,
    val item: Int = 0,
    val offset: Int = 0,
    val percent: Int = 0,
)

internal data class ReaderBook(
    val id: Long,
    val title: String,
    val position: ReaderPosition,
    val lastOpened: Long,
    val marks: List<EbookMark> = emptyList(),
    val sizeBytes: Long = 0,
)

internal data class ReaderDocument(
    val book: ReaderBook,
    val chapters: List<ReaderChapter>,
    val key: String = book.id.toString(),
) {
    val words = ReaderWordIndex(chapters)
    val author = readerAuthor(chapters.firstOrNull()?.blocks.orEmpty())
}

internal enum class ReaderFont { SERIF, SANS_SERIF }

internal const val DEFAULT_TEXT_SIZE = 20

@Suppress("MagicNumber")
internal val readerTextSizes = 14..48

/** The four sizes older versions know. Stores still write the nearest one, so going back to such a version works. */
@Suppress("MagicNumber")
internal enum class ReaderTextSize(
    val points: Int,
) {
    SMALL(16),
    MEDIUM(20),
    LARGE(24),
    EXTRA_LARGE(30),
    ;

    companion object {
        fun nearest(points: Int): ReaderTextSize = entries.minBy { abs(it.points - points) }
    }
}

internal data class ReaderSettings(
    val font: ReaderFont = ReaderFont.SERIF,
    val size: Int = DEFAULT_TEXT_SIZE,
    val dimRead: Boolean = true,
    val lineGuide: Boolean = false,
    /** In percent. Null leaves it to the device. */
    val brightness: Int? = null,
    val layout: ReaderLayout = ReaderLayout.STANDARD,
)

internal sealed class ReaderImportException : IOException() {
    class TooLarge : ReaderImportException()

    class InvalidText : ReaderImportException()

    class LibraryFull : ReaderImportException()
}

internal fun readBookText(input: InputStream): String {
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    val bytes = ByteArrayOutputStream()
    while (bytes.size() <= MAX_BOOK_BYTES) {
        val count = input.read(buffer, 0, minOf(buffer.size, MAX_BOOK_BYTES + 1 - bytes.size()))
        if (count == -1) break
        bytes.write(buffer, 0, count)
    }
    if (bytes.size() > MAX_BOOK_BYTES) throw ReaderImportException.TooLarge()
    val text = decodeUtf8(bytes.toByteArray())
    if (text.isBlank() || text.any { it.isISOControl() && it !in "\t\r\n\u000C" }) {
        throw ReaderImportException.InvalidText()
    }
    return text
}

private fun decodeUtf8(bytes: ByteArray): String =
    try {
        Charsets.UTF_8
            .newDecoder()
            .decode(ByteBuffer.wrap(bytes))
            .toString()
            .removePrefix("\uFEFF")
    } catch (_: CharacterCodingException) {
        throw ReaderImportException.InvalidText()
    }

internal fun readerTitle(name: String): String =
    name
        .filterNot(Char::isISOControl)
        .trim()
        .replace(Regex("\\.(txt|pdf|epub)$", RegexOption.IGNORE_CASE), "")
        .take(MAX_TITLE_LENGTH)
        .trim()
        .ifBlank { "Untitled" }

private val chapterHeading =
    Regex(
        """(?:#{1,6}\s+)?(?:chapter|part|book)\s+""" +
            """(?:\d+|[ivxlcdm]+|one|two|three|four|five|six|seven|eight|nine|ten)(?:[\s.:–—-].*)?""",
        RegexOption.IGNORE_CASE,
    )

internal fun readerChapters(text: String): List<ReaderChapter> {
    val chapters = mutableListOf<ReaderChapter>()
    var title = "Beginning"
    var body = mutableListOf<String>()
    var hasHeading = false
    text.lineSequence().forEach { line ->
        val trimmed = line.trim()
        if (trimmed.length <= MAX_TITLE_LENGTH && chapterHeading.matches(trimmed)) {
            if (hasHeading || body.any(String::isNotBlank)) {
                chapters += ReaderChapter(title, body.withoutTrailingSpace())
            }
            title = trimmed.trimStart('#').trimStart()
            hasHeading = true
            body = mutableListOf()
        } else if (trimmed.isNotEmpty() || body.lastOrNull()?.isNotEmpty() == true) {
            body.appendLineBlocks(line)
        }
    }
    if (hasHeading || body.any(String::isNotBlank)) chapters += ReaderChapter(title, body.withoutTrailingSpace())
    return chapters
}

private fun List<String>.withoutTrailingSpace(): List<String> = dropLastWhile(String::isBlank)

private fun MutableList<String>.appendLineBlocks(line: String) {
    var start = 0
    while (line.length - start > MAX_BLOCK_LENGTH) {
        val limit = start + MAX_BLOCK_LENGTH
        val space = (limit downTo start + MAX_BLOCK_LENGTH / 2).firstOrNull { line[it] == ' ' }
        val end =
            when {
                space != null -> space + 1
                line[limit].isLowSurrogate() -> limit - 1
                else -> limit
            }
        add(line.substring(start, end))
        start = end
    }
    add(line.substring(start))
}

private val byline = Regex("""(?:author:\s*|by\s+)(.{1,120})""", RegexOption.IGNORE_CASE)

internal fun readerAuthor(opening: List<String>): String? =
    opening
        .asSequence()
        .take(BYLINE_SEARCH_LINES)
        .mapNotNull { byline.matchEntire(it.trim())?.groupValues?.get(1) }
        .firstOrNull()

/** Where a page turn lands past the edge of a chapter: the start of the next or the end of the one before. */
internal fun ReaderDocument.pastChapter(
    chapter: Int,
    forward: Boolean,
): ReaderPosition? =
    when {
        forward -> if (chapter < chapters.lastIndex) words.position(chapter + 1, 0) else null
        chapter > 0 -> words.position(chapter - 1, chapters[chapter - 1].blocks.size, Int.MAX_VALUE)
        else -> null
    }

internal fun ReaderDocument.selectChapter(
    current: ReaderPosition,
    index: Int,
): ReaderPosition {
    if (current.chapter == index) return current
    return words.position(index, 0)
}
