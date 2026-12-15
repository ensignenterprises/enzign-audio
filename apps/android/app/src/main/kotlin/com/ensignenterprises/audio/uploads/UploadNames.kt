package com.ensignenterprises.audio.uploads

import com.ensignenterprises.audio.api.models.LibraryKind

private const val MAX_FILE_NAME = 200
private const val MAX_FOLDER_NAME = 100
private val UNSAFE = Regex("""[/\\:*?"<>|\p{Cc}]""")
private val BOOK_EXTENSIONS = setOf(".epub", ".pdf", ".txt")
private val WINDOWS_RESERVED =
    setOf("con", "prn", "aux", "nul") + ('1'..'9').flatMap { listOf("com$it", "lpt$it") }

/** Where new files go inside the chosen library folder. */
internal const val UPLOAD_FOLDER = "Uploads"

/**
 * Makes a name the server accepts: no slashes, control or reserved
 * characters, no leading or trailing dots or spaces, no Windows device names,
 * and at most [limit] UTF-8 bytes. Returns null when nothing usable is left.
 */
internal fun safeName(
    name: String,
    limit: Int = MAX_FILE_NAME,
): String? {
    var cleaned =
        name
            .replace(UNSAFE, "_")
            .trim()
            .trim('.')
            .trim()
    if (cleaned.substringBefore('.').lowercase() in WINDOWS_RESERVED) cleaned = "_$cleaned"
    val ext = extensionOf(cleaned)
    return when {
        cleaned.isEmpty() -> null
        utf8Length(cleaned) <= limit -> cleaned
        else -> truncateUtf8(cleaned.dropLast(ext.length), limit - utf8Length(ext)).trimEnd().trimEnd('.') + ext
    }
}

private fun utf8Length(s: String) = s.toByteArray(Charsets.UTF_8).size

/** Drops whole code points from the end until [s] fits in [bytes]. */
private fun truncateUtf8(
    s: String,
    bytes: Int,
): String {
    var end = s.length
    while (end > 0 && utf8Length(s.substring(0, end)) > bytes) end = s.offsetByCodePoints(end, -1)
    return s.substring(0, end)
}

/** A file name's lowercase extension, such as ".mp3", or "". */
internal fun extensionOf(name: String): String {
    val dot = name.lastIndexOf('.')
    return if (dot <= 0) "" else name.substring(dot).lowercase()
}

/**
 * The folder for a batch. Music goes to Uploads, where tags group albums.
 * Spoken audio picked together is one book, so it gets its own folder named
 * after the first file.
 */
internal fun uploadFolder(
    kind: LibraryKind,
    names: List<String>,
): String {
    val audio = names.firstOrNull { extensionOf(it) !in BOOK_EXTENSIONS }
    val title = audio?.takeIf { kind == LibraryKind.spoken }?.substringBeforeLast('.')
    val book = title?.let { safeName(it, MAX_FOLDER_NAME) }
    return if (book == null) UPLOAD_FOLDER else "$UPLOAD_FOLDER/$book"
}

/** Document picker types for a folder kind. */
internal fun pickerTypes(kind: LibraryKind): Array<String> =
    if (kind == LibraryKind.music) {
        arrayOf("audio/*")
    } else {
        arrayOf("audio/*", "application/epub+zip", "application/pdf", "text/plain")
    }
