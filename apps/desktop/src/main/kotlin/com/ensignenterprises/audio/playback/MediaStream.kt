package com.ensignenterprises.audio.playback

import com.ensignenterprises.audio.connection.DeviceConnection
import com.ensignenterprises.audio.playback.saved.TrackReader
import okhttp3.HttpUrl
import java.io.Closeable
import java.io.IOException
import javax.net.ssl.SSLException

/** One read cursor for libmpv. Only cancel() can race the demuxer's reads. */
internal class MediaStream(connection: DeviceConnection, url: HttpUrl) : Closeable {
    constructor(connection: DeviceConnection, path: String) : this(connection, connection.server.mediaUrl(path))
    private val remote = DesktopRemote(connection.client, url)
    private val reader = TrackReader(remote, connection.savedPieces(url))
    private var length = -1L
    private var position = 0L

    /** The reader is where [position] says. */
    private var placed = false
    @Volatile private var cancelled = false
    @Volatile private var failure: Exception? = null

    fun checkFailure() {
        failure?.let { throw it }
    }

    fun size(): Long {
        if (length < 0) place()
        return length
    }

    private fun place() {
        // libmpv needs a length, and the server converts nothing for desktop.
        length = checkNotNull(reader.open(position))
        placed = true
    }

    fun read(bytes: ByteArray, count: Int): Int {
        check(!cancelled && failure == null)
        if (position == size()) return 0
        if (!placed) place()
        val read = reader.read(bytes, 0, count)
        position += read
        return read
    }

    fun seek(offset: Long): Long {
        if (offset < 0 || (offset > 0 && offset > size())) return -1
        if (position != offset) {
            placed = false
            position = offset
        }
        return position
    }

    fun cancel() {
        cancelled = true
        remote.cancel()
    }

    // Never propagate a Java exception through a native callback.
    fun transfer(action: () -> Long): Long = try {
        check(failure == null && !cancelled)
        action()
    } catch (error: Exception) {
        if (!cancelled && failure == null) {
            failure = if (error is IOException && error !is SSLException) StreamInterrupted(error) else error
        }
        -1L
    }

    override fun close() {
        cancel()
        reader.close()
    }
}

internal class StreamInterrupted(cause: IOException? = null) : IOException("Media stream interrupted", cause)
