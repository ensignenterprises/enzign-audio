package com.ensignenterprises.audio.playback.saved

import java.io.Closeable
import java.io.EOFException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException

/** How a platform's player asks the server for a track. One request at a time. */
internal interface TrackRemote : Closeable {
    /**
     * Requests the bytes from [position], up to [end] if it is given. The server
     * must send another version than [tag] whole, and that has to fail with
     * [AnotherVersion]. Returns null for a live conversion, which has no length
     * and can't be opened further in.
     */
    fun open(
        position: Long,
        end: Long?,
        tag: String?,
    ): TrackVersion?

    /** Returns -1 at the end of the answer. */
    fun read(
        buffer: ByteArray,
        offset: Int,
        count: Int,
    ): Int

    /** Whether the server still has the version with [tag]. */
    fun current(tag: String): Boolean

    /**
     * Closes an answer that broke off, and the connections that nothing else
     * uses. The next request could otherwise go out on the broken one. Returns
     * false if the server refused, so that asking again at once can't help.
     */
    fun drop(error: IOException): Boolean
}

/** The file changed on the server, so the track has to be opened from its start. */
internal class AnotherVersion : IOException("The file changed")

/**
 * Whether asking for the rest is wrong: the file changed, or the player moved
 * on and is waiting for its thread. Players wrap an interruption, and a timeout
 * is one only by its type.
 */
private fun IOException.isFinal(): Boolean {
    val causes = generateSequence<Throwable>(this) { it.cause }
    return this is AnotherVersion || causes.any { it is InterruptedIOException && it !is SocketTimeoutException }
}

/**
 * Reads one track in order, from this device where it can and otherwise from
 * the server, saving what arrives. This is the only place that opens a track
 * at an offset. Used on one thread, except [close].
 */
internal class TrackReader(
    private val remote: TrackRemote,
    private val saved: TrackPieces?,
) : Closeable {
    private var version: TrackVersion? = null

    /** It began with a live conversion. A copy that was finished meanwhile is another file. */
    private var live = false
    private var position = 0L
    private var opened = false
    private var piece: Piece? = null

    /** Moves to [offset] and returns the length of the whole track, or null if the server doesn't know. */
    fun open(offset: Long): Long? {
        hangUp()
        position = offset
        if (version == null && !live) version = confirmed()
        if (version == null) request()
        val length = version?.length
        if (length != null && offset > length) throw EOFException()
        return length
    }

    /** Returns -1 at the end of the track. */
    fun read(
        buffer: ByteArray,
        offset: Int,
        count: Int,
    ): Int {
        val version = version
        return when (position) {
            version?.length -> -1
            else -> if (version == null) remote.read(buffer, offset, count) else next(version, buffer, offset, count)
        }
    }

    private fun next(
        version: TrackVersion,
        buffer: ByteArray,
        offset: Int,
        count: Int,
    ): Int {
        val room = minOf(count.toLong(), version.length - position).toInt()
        val local = if (opened) 0 else saved?.read(version, position, buffer, offset, room) ?: 0
        position += local
        return if (local > 0) local else download(version, buffer, offset, room)
    }

    /**
     * Players stop reading once they are far enough ahead, and the connection
     * can end meanwhile. This goes on from the same byte before they run out.
     */
    private fun download(
        version: TrackVersion,
        buffer: ByteArray,
        offset: Int,
        count: Int,
    ): Int {
        var tries = if (opened) RESUMES else 0
        while (true) {
            try {
                return receive(version, buffer, offset, count)
            } catch (error: IOException) {
                if (error.isFinal()) throw error
                opened = false
                if (!remote.drop(error) || tries-- == 0) throw error
            }
        }
    }

    private fun receive(
        version: TrackVersion,
        buffer: ByteArray,
        offset: Int,
        count: Int,
    ): Int {
        if (!opened) request()
        val read = remote.read(buffer, offset, count)
        if (read <= 0) throw EOFException()
        piece?.add(position, buffer, offset, read)
        position += read
        // The rest may be here already.
        if (position % TrackPieces.PIECE == 0L && saved?.has(version, position / TrackPieces.PIECE) == true) hangUp()
        return read
    }

    private fun request() {
        val known = version
        val end = known?.let { saved?.missingUntil(it, position) }?.takeIf { it < known.length }
        try {
            val answer = remote.open(position, end, known?.tag?.ifEmpty { null })
            opened = true
            if (answer != known && (known != null || live)) throw AnotherVersion()
            version = answer
            live = answer == null
        } catch (error: AnotherVersion) {
            saved?.forget()
            throw error
        }
        val current = version
        // Without a tag, nobody could tell later whether the pieces are still right.
        if (saved == null || current == null || current.tag.isEmpty()) return
        if (known == null) saved.begin(current)
        // One that a dropped answer left unfinished goes on.
        if (piece == null) piece = Piece(saved, current)
    }

    private fun confirmed(): TrackVersion? {
        val track = saved ?: return null
        return track.version?.takeIf { track.recentlyChecked || current(track, it) }
    }

    /** Whether the server still has [version]. Offline, reading what isn't here will fail by itself. */
    private fun current(
        track: TrackPieces,
        version: TrackVersion,
    ): Boolean =
        try {
            remote.current(version.tag).also { if (it) track.checked() }
        } catch (error: InterruptedIOException) {
            // The player moved on, and must not wait for this track.
            throw error
        } catch (_: IOException) {
            true
        }

    private fun hangUp() {
        if (opened) remote.close()
        opened = false
    }

    override fun close() {
        remote.close()
        opened = false
        piece = null
    }

    private companion object {
        const val RESUMES = 2
    }

    /** Collects one piece at a time, from its first byte. */
    private class Piece(
        private val track: TrackPieces,
        private val version: TrackVersion,
    ) {
        private val bytes = ByteArray(TrackPieces.PIECE)
        private var number = -1L
        private var filled = 0

        fun add(
            position: Long,
            buffer: ByteArray,
            offset: Int,
            count: Int,
        ) {
            var done = 0
            while (done < count) {
                val at = position + done
                val within = (at % TrackPieces.PIECE).toInt()
                val step = minOf(count - done, TrackPieces.PIECE - within)
                if (within == 0) {
                    number = at / TrackPieces.PIECE
                    filled = 0
                }
                if (number == at / TrackPieces.PIECE && filled == within) {
                    buffer.copyInto(bytes, within, offset + done, offset + done + step)
                    filled += step
                    if (filled.toLong() == version.pieceLength(number)) track.save(version, number, bytes, filled)
                }
                done += step
            }
        }
    }
}
