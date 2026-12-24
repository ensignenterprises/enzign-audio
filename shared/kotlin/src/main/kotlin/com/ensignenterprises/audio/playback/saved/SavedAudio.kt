package com.ensignenterprises.audio.playback.saved

import okhttp3.HttpUrl
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/**
 * One server's audio on this device, up to a size limit (ADR 0024). Whatever
 * plays is saved in pieces, and the tracks played longest ago go first. The
 * system may delete any file here at any time.
 */
internal class SavedAudio(
    private val folder: File,
    private val limit: Long = LIMIT,
    private val spare: Long = SPARE_SPACE,
    private val now: () -> Long = System::currentTimeMillis,
    /** Whether tracks come as smaller copies now. */
    val savesData: () -> Boolean = { false },
) : Closeable {
    private var used = -1L
    private var closed = false

    /** [url] names the track and the format or cleaned version asked for. */
    fun track(url: HttpUrl): TrackPieces {
        val name = url.encodedPath + (url.encodedQuery?.let { "?$it" } ?: "")
        return TrackPieces(File(folder, sha256(name)), this, now)
    }

    /**
     * Runs [write], which returns how many bytes it added. Failing only means
     * downloading them again. A full device still lets go of files.
     */
    fun change(
        adds: Boolean = true,
        write: () -> Long,
    ) {
        synchronized(this) {
            if (closed) return
            try {
                folder.mkdirs()
                if (adds && folder.usableSpace < spare) return
                if (used < 0) used = folder.contentLength()
                used += write()
                if (used > limit) trim()
            } catch (_: IOException) {
                used = -1
            }
        }
    }

    /** Whether a file this long leaves room for others. */
    fun fits(length: Long) = length <= limit / 2

    /** Makes some room at once, a whole track at a time. */
    private fun trim() {
        val tracks = folder.listFiles().orEmpty().sortedBy { TrackPieces.lastPlayed(it) }
        for (track in tracks.dropLast(1)) {
            if (used <= limit - limit / TRIM_SHARE) return
            val size = track.contentLength()
            if (track.deleteRecursively()) used -= size
        }
    }

    /** After this the folder can be deleted: a player that is still closing won't bring it back. */
    override fun close() {
        synchronized(this) { closed = true }
    }

    private companion object {
        const val LIMIT = 2L * 1024 * 1024 * 1024
        const val SPARE_SPACE = 1024L * 1024 * 1024
        const val TRIM_SHARE = 10
    }
}

internal fun File.contentLength(): Long = walk().filter(File::isFile).sumOf(File::length)

internal fun sha256(text: String): String =
    MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
