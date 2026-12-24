package com.ensignenterprises.audio.playback.saved

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

/**
 * The saved pieces of one track. Each piece is a file of [PIECE] bytes, or
 * less at the end, whose name holds its number and version.
 */
internal class TrackPieces(
    private val folder: File,
    private val audio: SavedAudio,
    private val now: () -> Long,
) {
    private val description = File(folder, DESCRIPTION)

    val version: TrackVersion? get() = TrackVersion.read(description)

    /** The server confirmed this version so recently that asking again would only delay playback. */
    val recentlyChecked: Boolean
        get() {
            val recent = now() - description.lastModified() in 0 until CHECK_AGAIN_MS
            // At home, the server has the original for a track that was saved smaller.
            return recent && (audio.savesData() || version?.smaller != true)
        }

    fun checked() {
        description.setLastModified(now())
    }

    /** Starts saving [version], dropping pieces of any other. */
    fun begin(version: TrackVersion) {
        if (this.version == version) return checked()
        if (!audio.fits(version.length)) return
        audio.change {
            val before = folder.contentLength()
            folder.deleteRecursively()
            folder.mkdirs()
            replace(description, version::write)
            checked()
            folder.contentLength() - before
        }
    }

    fun forget() {
        audio.change(adds = false) {
            val before = folder.contentLength()
            folder.deleteRecursively()
            folder.contentLength() - before
        }
    }

    /** Copies saved bytes from [position], and returns how many. 0 means that they are not here. */
    fun read(
        version: TrackVersion,
        position: Long,
        buffer: ByteArray,
        offset: Int,
        count: Int,
    ): Int {
        val number = position / PIECE
        return try {
            RandomAccessFile(piece(version, number), "r").use { file ->
                if (file.length() != version.pieceLength(number)) return 0
                file.seek(position % PIECE)
                file.read(buffer, offset, count).coerceAtLeast(0)
            }
        } catch (_: IOException) {
            0
        }
    }

    fun has(
        version: TrackVersion,
        number: Long,
    ) = piece(version, number).length() == version.pieceLength(number)

    /** Where the bytes missing from [position] end: at the next saved piece, or at the end of the file. */
    fun missingUntil(
        version: TrackVersion,
        position: Long,
    ): Long {
        var number = position / PIECE + 1
        while (number * PIECE < version.length && !has(version, number)) number++
        return minOf(number * PIECE, version.length)
    }

    fun save(
        version: TrackVersion,
        number: Long,
        bytes: ByteArray,
        count: Int,
    ) = audio.change {
        // Another version may have taken over, or the system deleted the description.
        if (this.version != version || has(version, number)) return@change 0
        replace(piece(version, number)) { file -> file.outputStream().use { it.write(bytes, 0, count) } }
        count.toLong()
    }

    private fun piece(
        version: TrackVersion,
        number: Long,
    ) = File(folder, "$number-${sha256(version.tag).take(TAG_CHARACTERS)}")

    private fun replace(
        target: File,
        write: (File) -> Unit,
    ) {
        val temporary = File(folder, UNFINISHED)
        write(temporary)
        Files.move(temporary.toPath(), target.toPath(), REPLACE_EXISTING, ATOMIC_MOVE)
    }

    companion object {
        /** About half a minute of a phone-sized song, or five seconds of a lossless one. */
        const val PIECE = 512 * 1024
        private const val DESCRIPTION = "version"
        private const val UNFINISHED = "unfinished"
        private const val TAG_CHARACTERS = 16
        private const val CHECK_AGAIN_MS = 10 * 60 * 1000L

        fun lastPlayed(folder: File) = File(folder, DESCRIPTION).lastModified()
    }
}
