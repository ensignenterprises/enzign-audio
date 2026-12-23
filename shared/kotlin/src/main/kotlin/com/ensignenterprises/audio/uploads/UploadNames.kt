package com.ensignenterprises.audio.uploads

import com.ensignenterprises.audio.api.models.LibraryKind
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

private val batchName = DateTimeFormatter.ofPattern("yyyy-MM-dd HH.mm.ss", Locale.ROOT)
private const val MAX_FILE_NAME = 200
private const val MAX_FOLDER_NAME = 100
private val UNSAFE = Regex("""[/\\:*?"<>|\p{Cc}]""")
private val WINDOWS_RESERVED =
    setOf("con", "prn", "aux", "nul") + ('1'..'9').flatMap { listOf("com$it", "lpt$it") }

/** Where new files go inside the chosen library folder on a server. */
internal const val UPLOAD_FOLDER = "Uploads"

/** Where they go on the device. Songs without an album tag show it as their album. */
internal const val ON_DEVICE_FOLDER = "My music"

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
 * The folder for a batch. Music goes to [base], where tags group albums.
 * Spoken audio picked together is one book, so it gets its own folder named
 * after the first file. The folder sits in one for this [batch], because books
 * often start with the same name, such as 01.mp3, and must not merge.
 */
internal fun uploadFolder(
    kind: LibraryKind,
    names: List<String>,
    base: String = UPLOAD_FOLDER,
    batch: String = LocalDateTime.now().format(batchName),
): String {
    val audio = names.firstOrNull()
    val title = audio?.takeIf { kind == LibraryKind.spoken }?.substringBeforeLast('.')
    val book = title?.let { safeName(it, MAX_FOLDER_NAME) }
    return if (book == null) base else "$base/$batch/$book"
}
