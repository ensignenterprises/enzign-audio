package com.ensignenterprises.audio.playback

import com.ensignenterprises.audio.playback.saved.AnotherVersion
import com.ensignenterprises.audio.playback.saved.TrackRemote
import com.ensignenterprises.audio.playback.saved.TrackVersion
import com.ensignenterprises.audio.playback.saved.stillHas
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException

/** Requests a track for libmpv. Only cancel() can race the demuxer's reads. */
internal class DesktopRemote(private val client: OkHttpClient, private val url: HttpUrl) : TrackRemote {
    private var response: Response? = null
    @Volatile private var call: Call? = null
    @Volatile private var cancelled = false

    override fun open(position: Long, end: Long?, tag: String?): TrackVersion? {
        val request = Request.Builder().url(url).header("Accept-Encoding", "identity")
        if (position > 0 || end != null) request.header("Range", "bytes=$position-${end?.minus(1) ?: ""}")
        tag?.let { request.header("If-Range", it) }
        val result = started(client.newCall(request.build())).execute()
        response = result
        if (transientMediaStatus(result.code)) throw StreamInterrupted()
        check(result.isSuccessful)
        val ranged = request.build().header("Range") != null
        if (ranged && result.code != 206) throw AnotherVersion()
        val sent = requireNotNull(result.body).contentLength()
        val total = if (ranged) result.header("Content-Range")?.substringAfterLast('/')?.toLongOrNull() else sent
        check(sent > 0 && total != null && total > 0)
        if (ranged && result.header("Content-Range") != "bytes $position-${(end ?: total) - 1}/$total") throw AnotherVersion()
        return TrackVersion(result.header("ETag").orEmpty(), total, result.header("Content-Type").orEmpty())
    }

    override fun read(buffer: ByteArray, offset: Int, count: Int): Int =
        requireNotNull(response?.body).byteStream().read(buffer, offset, count)

    override fun current(tag: String): Boolean = client.stillHas(url, tag, ::started)

    private fun started(next: Call): Call {
        call = next
        check(!cancelled)
        return next
    }

    fun cancel() {
        cancelled = true
        call?.cancel()
    }

    override fun drop(error: IOException): Boolean {
        close()
        client.connectionPool.evictAll()
        return error !is StreamInterrupted
    }

    override fun close() {
        response?.close()
        response = null
    }
}
