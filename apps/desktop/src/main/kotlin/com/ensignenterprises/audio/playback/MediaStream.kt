package com.ensignenterprises.audio.playback

import com.ensignenterprises.audio.connection.DeviceConnection
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.Request
import okhttp3.Response
import java.io.Closeable
import java.io.EOFException
import java.io.IOException
import javax.net.ssl.SSLException

/** One read cursor for libmpv. Only cancel() can race the demuxer's reads. */
internal class MediaStream(private val connection: DeviceConnection, private val url: HttpUrl) : Closeable {
    constructor(connection: DeviceConnection, path: String) : this(connection, connection.server.mediaUrl(path))
    private var response: Response? = null
    private var length = -1L
    private var position = 0L
    @Volatile private var call: Call? = null
    @Volatile private var cancelled = false
    @Volatile private var failure: Exception? = null

    fun checkFailure() {
        failure?.let { throw it }
    }

    fun size(): Long {
        if (length < 0) open()
        return length
    }

    private fun open() {
        val request = Request.Builder().url(url).header("Accept-Encoding", "identity")
        if (position > 0) request.header("Range", "bytes=$position-")
        val next = connection.client.newCall(request.build())
        call = next
        check(!cancelled)
        val result = next.execute()
        response = result
        if (transientMediaStatus(result.code)) throw StreamInterrupted()
        val remaining = requireNotNull(result.body).contentLength()
        if (position == 0L) {
            check(result.code == 200 && remaining > 0)
            length = remaining
        } else {
            check(result.code == 206 && remaining == length - position)
            check(result.header("Content-Range") == "bytes $position-${length - 1}/$length")
        }
    }

    fun read(bytes: ByteArray, count: Int): Int {
        check(!cancelled && failure == null)
        if (position == size()) return 0
        if (response == null) open()
        val read = requireNotNull(response?.body).byteStream().read(bytes, 0, count)
        if (read <= 0) throw EOFException()
        position += read
        return read
    }

    fun seek(offset: Long): Long {
        if (offset < 0 || (offset > 0 && offset > size())) return -1
        if (position != offset) {
            response?.close()
            response = null
            position = offset
        }
        return position
    }

    fun cancel() {
        cancelled = true
        call?.cancel()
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
        response?.close()
    }
}

internal class StreamInterrupted(cause: IOException? = null) : IOException("Media stream interrupted", cause)
