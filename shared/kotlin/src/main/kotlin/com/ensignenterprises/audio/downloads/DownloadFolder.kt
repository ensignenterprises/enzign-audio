package com.ensignenterprises.audio.downloads

import com.ensignenterprises.audio.api.infrastructure.Serializer
import com.squareup.moshi.JsonDataException
import kotlinx.coroutines.sync.Mutex
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * One pairing's downloads on disk: an index, the audio files, and the server's
 * answers (details and covers) that show them without a connection. File names
 * are hashes, so nothing in the folder names a song.
 */
internal class DownloadFolder(
    private val root: File,
    private val freeSpace: (File) -> Long = File::getUsableSpace,
) {
    private val index = File(root, "index.json")
    private val adapter = Serializer.moshi.adapter(SavedLibrary::class.java)

    /** False while the index can't be read. Then nothing may be saved or swept, or the audio it names is lost. */
    private var readable = true

    @Volatile var library: SavedLibrary = read()
        private set

    /** Held while a track's file is written, also by another connection to the same server. */
    val writing: Mutex = writers.computeIfAbsent(root.absolutePath) { Mutex() }

    val usableSpace: Long get() = freeSpace(generateSequence(root) { it.parentFile }.first { it.exists() })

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
    ) = replace(answer(path), body)

    /**
     * Saves the index first and then deletes files it no longer names, so a
     * crash only leaves files behind. On a full disk the files go first, to
     * make room for the index.
     */
    @Throws(IOException::class)
    fun save(changed: SavedLibrary) {
        if (!readable) throw IOException("The downloads can't be read")
        val body = adapter.toJson(changed).toByteArray()
        try {
            replace(index, body)
        } catch (error: IOException) {
            if (!deleteForgotten(changed)) throw error
            replace(index, body)
        }
        deleteForgotten(changed)
        library = changed
    }

    /** Deletes files that no download names, such as after an app was closed midway. */
    fun sweep() {
        if (!readable) return
        val audio = library.tracks.keys.flatMap { listOf(audio(it), unfinished(it), version(it)) }
        val wanted = (audio + library.answers.map(::answer)).mapTo(HashSet()) { it.path }
        listOf("audio", "answers")
            .flatMap { File(root, it).listFiles().orEmpty().toList() }
            .filter { it.path !in wanted }
            .forEach(File::delete)
    }

    /** Returns whether it deleted anything. */
    private fun deleteForgotten(changed: SavedLibrary): Boolean {
        val tracks = library.tracks.keys - changed.tracks.keys
        val answers = library.answers - changed.answers
        val files = tracks.flatMap { listOf(audio(it), unfinished(it), version(it)) } + answers.map(::answer)
        return files.count(File::delete) > 0
    }

    private fun read(): SavedLibrary {
        val text =
            try {
                if (index.exists()) index.readText() else null
            } catch (_: IOException) {
                readable = false
                null
            }
        return text?.let(::parse) ?: SavedLibrary()
    }

    /** Null for a damaged index, which can't come back. The server still has everything it named. */
    private fun parse(text: String): SavedLibrary? =
        try {
            adapter.fromJson(text)
        } catch (_: JsonDataException) {
            null
        } catch (_: IOException) {
            null
        }

    private companion object {
        const val UNFINISHED = ".part"
        val writers = ConcurrentHashMap<String, Mutex>()
    }
}

private fun replace(
    target: File,
    body: ByteArray,
) {
    target.parentFile?.mkdirs()
    val temporary = File(target.path + ".new")
    try {
        FileOutputStream(temporary).use {
            it.write(body)
            // A rename that outlives a power cut must not name an empty file.
            it.fd.sync()
        }
        move(temporary, target)
    } finally {
        temporary.delete()
    }
}

@Throws(IOException::class)
internal fun move(
    from: File,
    to: File,
) {
    Files.move(from.toPath(), to.toPath(), REPLACE_EXISTING, ATOMIC_MOVE)
}

private fun name(key: String): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(key.toByteArray())
    return digest.joinToString("") { "%02x".format(it) }
}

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
