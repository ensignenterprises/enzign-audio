package com.ensignenterprises.audio.uploads

import com.ensignenterprises.audio.api.models.LibraryKind
import java.security.MessageDigest

private const val MAX_FILE_NAME = 200
private const val MAX_FOLDER_NAME = 100
private const val MAX_FOLDER_PATH = 400
private const val MAX_FOLDERS = 8
private const val MAX_BATCH_NAME = 60
private const val HASH_BYTES = 4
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
    val cleaned = cleanName(name)
    val ext = extensionOf(cleaned)
    return when {
        cleaned.isEmpty() -> null
        utf8Length(cleaned) <= limit -> cleaned
        else -> truncateUtf8(cleaned.dropLast(ext.length), limit - utf8Length(ext)).trimEnd().trimEnd('.') + ext
    }
}

/** A folder's name by the same rules. All of it is the name, so a dot in it starts no extension. */
private fun safeFolder(
    name: String,
    limit: Int = MAX_FOLDER_NAME,
) = truncateUtf8(cleanName(name), limit).trimEnd { it == '.' || it.isWhitespace() }.ifEmpty { "_" }

private fun cleanName(name: String): String {
    val cleaned =
        name
            .replace(UNSAFE, "_")
            .trim()
            .trim('.')
            .trim()
    return if (cleaned.substringBefore('.').lowercase() in WINDOWS_RESERVED) "_$cleaned" else cleaned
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
 * Says where each file of [pick] goes inside the library folder. Files keep
 * the folders they came in, because those hold books and untagged albums
 * together. Spoken audio chosen together is one book, so it gets a folder named
 * after the first file. All of a spoken pick sits in one more folder, because
 * books often start with the same name, such as 01.mp3, and must not merge. That
 * name is the same each time the same files or folder are chosen, so the
 * library finds what it already has.
 */
internal fun uploadFolders(
    kind: LibraryKind,
    pick: AudioPick,
    base: String = UPLOAD_FOLDER,
): (UploadSource) -> String {
    val names = pick.files.map { it.name }.sorted()
    val title = names.firstOrNull()?.let { it.dropLast(extensionOf(it).length) }
    val first = if (pick.folder == null) title else pick.files.firstNotNullOfOrNull { it.folders.firstOrNull() }
    if (kind != LibraryKind.spoken || first == null) return { folderPath(listOf(base), it.folders) }
    val identity =
        pick.folder ?: pick.files
            .map { "${it.name}\n${it.size}" }
            .sorted()
            .joinToString("\n")
    val batch = "${safeFolder(first, MAX_BATCH_NAME)} ${shortHash(identity)}"
    return { folderPath(listOf(base, batch), it.folders.ifEmpty { listOf(first) }) }
}

/** Joins safe names within the server's limits. The outermost of [folders] go first when there are too many. */
private fun folderPath(
    fixed: List<String>,
    folders: List<String>,
): String {
    var kept = folders.map { safeFolder(it) }
    while (fixed.size + kept.size > MAX_FOLDERS || utf8Length((fixed + kept).joinToString("/")) > MAX_FOLDER_PATH) {
        kept = kept.drop(1)
    }
    return (fixed + kept).joinToString("/")
}

private fun shortHash(text: String) =
    MessageDigest
        .getInstance("SHA-256")
        .digest(text.toByteArray())
        .take(HASH_BYTES)
        .joinToString("") { "%02x".format(it) }
