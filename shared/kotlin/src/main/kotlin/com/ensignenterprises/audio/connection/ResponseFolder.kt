package com.ensignenterprises.audio.connection

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/** One server's saved answers, up to a size limit. File names are hashes. */
internal class ResponseFolder(
    private val folder: File,
    private val limit: Long = LIMIT,
) : Closeable {
    private var used = -1L
    private var closed = false

    fun read(url: String): SavedResponse? {
        val file = file(url)
        return try {
            if (file.exists()) SavedResponse.read(file)?.takeIf { it.url == url }?.also { touch(file) } else null
        } catch (_: IOException) {
            null
        }
    }

    /** Failing, as on a full disk, only means downloading it again. */
    fun store(saved: SavedResponse) {
        synchronized(this) {
            if (closed) return
            try {
                replace(file(saved.url), saved)
                if (used > limit) evict()
            } catch (_: IOException) {
                used = -1
            }
        }
    }

    fun delete(url: String) {
        synchronized(this) {
            val file = file(url)
            val size = file.length()
            if (file.delete() && used >= 0) used -= size
        }
    }

    /** After this the folder can be deleted: a late answer won't bring it back. */
    override fun close() {
        synchronized(this) { closed = true }
    }

    private fun touch(file: File) {
        val now = System.currentTimeMillis()
        if (now - file.lastModified() > TOUCH_AFTER) file.setLastModified(now)
    }

    private fun replace(
        target: File,
        saved: SavedResponse,
    ) {
        folder.mkdirs()
        if (used < 0) used = measure()
        val temporary = File.createTempFile("answer", UNFINISHED, folder)
        try {
            saved.write(temporary)
            val change = temporary.length() - target.length()
            Files.move(temporary.toPath(), target.toPath(), REPLACE_EXISTING, ATOMIC_MOVE)
            used += change
        } finally {
            temporary.delete()
        }
    }

    private fun measure(): Long {
        // Writes hold the lock, so an unfinished file is left from an app that was closed.
        val (unfinished, finished) = files().partition { it.name.endsWith(UNFINISHED) }
        unfinished.forEach(File::delete)
        return finished.sumOf(File::length)
    }

    /** Makes some room at once, starting with what was shown longest ago. */
    private fun evict() {
        for (file in files().sortedBy(File::lastModified)) {
            if (used <= limit - limit / SPARE) return
            val size = file.length()
            if (file.delete()) used -= size
        }
    }

    // Saved audio has a folder of its own in here, and its own limit.
    private fun files() = folder.listFiles().orEmpty().filter(File::isFile)

    private fun file(url: String): File {
        val digest = MessageDigest.getInstance("SHA-256").digest(url.toByteArray())
        return File(folder, digest.joinToString("") { "%02x".format(it) })
    }

    private companion object {
        const val LIMIT = 64L * 1024 * 1024
        const val SPARE = 10
        const val UNFINISHED = ".tmp"
        val TOUCH_AFTER = TimeUnit.HOURS.toMillis(1)
    }
}
