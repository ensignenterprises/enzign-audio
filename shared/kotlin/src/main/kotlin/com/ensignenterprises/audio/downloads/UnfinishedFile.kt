package com.ensignenterprises.audio.downloads

import kotlinx.coroutines.ensureActive
import okio.BufferedSource
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import kotlin.coroutines.coroutineContext

/** The start of a track's audio on disk, with the version of the file that it is the start of. */
internal class UnfinishedFile(
    private val folder: DownloadFolder,
    private val track: String,
) {
    private val file: File = folder.unfinished(track)
    private val versionFile: File = folder.version(track)
    val size: Long get() = file.length()

    /** What to ask the server to compare, or null to begin with the first byte. */
    val version: String? =
        try {
            if (file.length() > 0 && versionFile.exists()) versionFile.readText().ifEmpty { null } else null
        } catch (_: IOException) {
            null
        }

    @Throws(IOException::class)
    fun begin(
        offset: Long,
        tag: String,
    ) {
        file.parentFile?.mkdirs()
        // The version goes first: without it an unfinished file starts over.
        if (offset == 0L) versionFile.writeText(tag)
        RandomAccessFile(file, "rw").use { it.setLength(offset) }
    }

    /** Returns false when it stopped because [hasRoom] said so. */
    @Throws(IOException::class)
    suspend fun append(
        source: BufferedSource,
        received: (Long) -> Unit,
        hasRoom: () -> Boolean,
    ): Boolean =
        RandomAccessFile(file, "rw").use { output ->
            output.seek(output.length())
            var roomy = true
            // Checks for room every few megabytes, because a conversion doesn't say how long it is.
            while (roomy && copySome(source, output, received)) roomy = hasRoom()
            // On the disk before the index says that it is complete.
            output.fd.sync()
            roomy
        }

    /** Returns false at the end of the audio. */
    private suspend fun copySome(
        source: BufferedSource,
        output: RandomAccessFile,
        received: (Long) -> Unit,
    ): Boolean {
        val bytes = ByteArray(CHUNK)
        val until = output.filePointer + CHECK_EVERY
        var count = 0
        while (count >= 0 && output.filePointer < until) {
            coroutineContext.ensureActive()
            count = source.read(bytes)
            if (count > 0) output.write(bytes, 0, count)
            received(output.filePointer)
        }
        return count >= 0
    }

    @Throws(IOException::class)
    fun finish() {
        move(file, folder.audio(track))
        versionFile.delete()
    }

    fun delete() {
        file.delete()
        versionFile.delete()
    }

    companion object {
        private const val CHUNK = 64 * 1024
        const val CHECK_EVERY = 16L * 1024 * 1024
    }
}
