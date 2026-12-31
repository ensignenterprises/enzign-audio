package com.ensignenterprises.audio.downloads

import com.ensignenterprises.audio.connection.PairedOrigin
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.ForwardingSource
import okio.buffer
import okio.source
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.net.HttpURLConnection.HTTP_BAD_GATEWAY
import java.net.HttpURLConnection.HTTP_GATEWAY_TIMEOUT
import java.net.HttpURLConnection.HTTP_NOT_FOUND
import java.net.HttpURLConnection.HTTP_OK
import java.net.HttpURLConnection.HTTP_PARTIAL

/**
 * Answers for the server from this device's downloads. Downloaded audio always
 * plays from its file. Details and covers come from the server while it can be
 * reached and still has them. The players and pages above don't know the difference.
 */
internal class DownloadedAnswers(
    private val folder: DownloadFolder,
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (request.method !in READS || !PairedOrigin.sameOrigin(request.url)) return chain.proceed(request)
        return audio(request) ?: online(chain, request)
    }

    /** Whether [url] plays from a download, so that nothing else has to keep it. */
    fun plays(url: HttpUrl) = download(url) != null

    private fun audio(request: Request): Response? {
        val track = download(request.url) ?: return null
        return fileAnswer(request, folder.audio(track.id), track)
    }

    private fun download(url: HttpUrl): SavedTrack? {
        val track = trackId(url)?.let { folder.library.tracks[it] }
        // A player asks for a conversion when it can't play the original, which may be what is saved.
        val converts = url.queryParameter("formats") != null && track?.path?.contains("formats=") == false
        // Someone may have cleared the files; the server still has them.
        return track?.takeIf { !converts && it.state == SavedState.DONE && folder.audio(it.id).length() == it.bytes }
    }

    private fun online(
        chain: Interceptor.Chain,
        request: Request,
    ): Response {
        val path = request.url.encodedPath
        val saved = folder.answer(path)
        val response =
            try {
                chain.proceed(request)
            } catch (error: IOException) {
                if (chain.call().isCanceled() || !saved.exists()) throw error
                null
            }
        if (response != null && (response.code !in USE_SAVED || !saved.exists())) return response
        response?.close()
        val type = if (path.startsWith(coverPath(""))) "image/jpeg" else "application/json"
        return answer(request, HTTP_OK, saved, 0, saved.length(), Headers.headersOf("Content-Type", type))
    }

    private companion object {
        val READS = setOf("GET", "HEAD")

        // The tunnel can't reach the server, or the server moved or lost what is still kept here.
        val USE_SAVED = setOf(HTTP_BAD_GATEWAY, HTTP_GATEWAY_TIMEOUT, HTTP_NOT_FOUND)
    }
}

private const val MEDIA = "/api/v1/media/tracks/"
private const val UNSATISFIABLE = 416

/** The track a playback URL asks for. A cleaned voice is another recording, which only the server has. */
private fun trackId(url: HttpUrl): String? {
    val id = url.encodedPath.removePrefix(MEDIA)
    val whole = id != url.encodedPath && '/' !in id && url.queryParameter("voice") == null
    return if (whole) url.pathSegments.last() else null
}

/** Like the server: one range, the tag it was downloaded with, and the whole file for anything else. */
private fun fileAnswer(
    request: Request,
    file: File,
    track: SavedTrack,
): Response {
    val size = track.bytes
    val headers =
        Headers
            .Builder()
            .add("Accept-Ranges", "bytes")
            .add("Content-Type", track.type.ifEmpty { "application/octet-stream" })
    if (track.tag.isNotEmpty()) headers.add("ETag", track.tag)
    val current = request.header("If-Range")?.let { it == track.tag } ?: true
    val asked = request.header("Range")?.takeIf { current && request.method == "GET" }?.let(::oneRange)
    val part = asked?.within(size)
    return when {
        asked == null -> answer(request, HTTP_OK, file, 0, size, headers.build())
        part == null -> {
            headers.add("Content-Range", "bytes */$size")
            answer(request, UNSATISFIABLE, file, 0, 0, headers.build())
        }
        else -> {
            val (first, last) = part
            headers.add("Content-Range", "bytes $first-$last/$size")
            answer(request, HTTP_PARTIAL, file, first, last - first + 1, headers.build())
        }
    }
}

private class ByteRange(
    private val first: Long?,
    private val last: Long?,
) {
    fun within(size: Long): Pair<Long, Long>? {
        val start = first ?: (size - checkNotNull(last)).coerceAtLeast(0)
        val end = if (first == null) size - 1 else (last ?: Long.MAX_VALUE).coerceAtMost(size - 1)
        return if (start < size && (first != null || last != 0L)) start to end else null
    }
}

private val RANGE = Regex("bytes=(\\d{0,18})-(\\d{0,18})")

private fun oneRange(header: String): ByteRange? {
    val (first, last) = RANGE.matchEntire(header.trim())?.destructured ?: return null
    val range = ByteRange(first.toLongOrNull(), last.toLongOrNull())
    val backwards = first.isNotEmpty() && last.isNotEmpty() && last.toLong() < first.toLong()
    return range.takeUnless { (first.isEmpty() && last.isEmpty()) || backwards }
}

@Suppress("LongParameterList")
private fun answer(
    request: Request,
    code: Int,
    file: File,
    from: Long,
    length: Long,
    headers: Headers,
): Response {
    val type = headers["Content-Type"]?.toMediaTypeOrNull()
    return Response
        .Builder()
        .request(request)
        .protocol(Protocol.HTTP_1_1)
        .code(code)
        .message("Downloaded")
        .headers(headers.newBuilder().set("Content-Length", length.toString()).build())
        .body(FileBody(file, from, if (request.method == "HEAD") 0 else length, type))
        .build()
}

/** Part of a file, opened only when someone reads it. */
private class FileBody(
    private val file: File,
    private val from: Long,
    private val length: Long,
    private val type: MediaType?,
) : ResponseBody() {
    private val opened =
        lazy {
            val input = FileInputStream(file)
            input.channel.position(from)
            object : ForwardingSource(input.source()) {
                private var left = length

                override fun read(
                    sink: Buffer,
                    byteCount: Long,
                ): Long {
                    if (left == 0L) return -1
                    val count = super.read(sink, minOf(byteCount, left))
                    if (count < 0) throw IOException("A download is shorter than it was")
                    left -= count
                    return count
                }
            }.buffer()
        }

    override fun contentType() = type

    override fun contentLength() = length

    override fun source(): BufferedSource = opened.value

    override fun close() {
        if (opened.isInitialized()) opened.value.close()
    }
}
