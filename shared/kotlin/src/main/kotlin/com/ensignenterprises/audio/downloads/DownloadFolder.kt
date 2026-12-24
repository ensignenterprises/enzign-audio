package com.ensignenterprises.audio.downloads

import com.ensignenterprises.audio.api.infrastructure.Serializer
import com.squareup.moshi.JsonDataException
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.MessageDigest

/**
 * One pairing's downloads on disk: an index, the audio files, and the server's
 * answers (details and covers) that show them without a connection. File names
 * are hashes, so nothing in the folder names a song.
 */
internal class DownloadFolder(
    private val root: File,
) {
    private val index = File(root, "index.json")
    private val adapter = Serializer.moshi.adapter(SavedLibrary::class.java)

    @Volatile var library: SavedLibrary = read()
        private set

    val usableSpace: Long get() = generateSequence(root) { it.parentFile }.first { it.exists() }.usableSpace

    fun audio(track: String): File = File(root, "audio/" + name(track))

    fun unfinished(track: String): File = File(root, "audio/" + name(track) + UNFINISHED)

    /** Which version of the audio an unfinished file is the start of. */
    fun version(track: String): File = File(unfinished(track).path + ".tag")

    /** Where the server's answer for [path], without its query, is kept. */
    fun answer(path: String): File = File(root, "answers/" + name(path))

    @Throws(IOException::class)
    fun saveAnswer(
        path: String,
        body: ByteArray,
    ) = replace(answer(path)) { it.writeBytes(body) }

    /** Moves a finished download into place. */
    @Throws(IOException::class)
    fun finish(track: String) {
        move(unfinished(track), audio(track))
    }

    /** Saves the index first and then deletes files it no longer names, so a crash only leaves files behind. */
    @Throws(IOException::class)
    fun save(changed: SavedLibrary) {
        val dropped = library.tracks.keys - changed.tracks.keys
        val forgotten = library.collections.map { it.key } - changed.collections.map { it.key }.toSet()
        replace(index) { it.writeText(adapter.toJson(changed)) }
        library = changed
        dropped.forEach { id ->
            audio(id).delete()
            unfinished(id).delete()
            version(id).delete()
        }
        forgotten.forEach { key -> detailPath(key)?.let { answer(it).delete() } }
    }

    /** Deletes audio left by an app that was closed midway. Call it before any download starts. */
    fun sweep() {
        val wanted =
            library.tracks.keys.flatMapTo(HashSet()) { id ->
                listOf(audio(id), unfinished(id), version(id)).map(File::getName)
            }
        File(root, "audio")
            .listFiles()
            .orEmpty()
            .filter { it.name !in wanted }
            .forEach(File::delete)
    }

    private fun read(): SavedLibrary =
        try {
            if (index.exists()) adapter.fromJson(index.readText()) ?: SavedLibrary() else SavedLibrary()
        } catch (_: IOException) {
            SavedLibrary()
        } catch (_: JsonDataException) {
            SavedLibrary()
        }

    private fun replace(
        target: File,
        write: (File) -> Unit,
    ) {
        target.parentFile?.mkdirs()
        val temporary = File(target.path + UNFINISHED)
        write(temporary)
        move(temporary, target)
    }

    private companion object {
        const val UNFINISHED = ".part"
    }
}

private fun move(
    from: File,
    to: File,
) {
    Files.move(from.toPath(), to.toPath(), REPLACE_EXISTING, ATOMIC_MOVE)
}

private fun name(key: String): String =
    MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).joinToString("") { "%02x".format(it) }

private const val API = "/api/v1"

/** The path of the server's detail for a collection's [key], such as album/ID. */
internal fun detailPath(key: String): String? {
    val id = key.substringAfter('/')
    return when (key.substringBefore('/')) {
        "album" -> "$API/library/albums/$id"
        "book" -> "$API/library/books/$id"
        "playlist" -> "$API/me/playlists/$id"
        else -> null
    }
}

/** The path of the cover for [item], such as album/ID. */
internal fun coverPath(item: String): String = "$API/library/covers/$item"
