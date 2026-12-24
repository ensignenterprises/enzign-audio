package com.ensignenterprises.audio.downloads

import com.ensignenterprises.audio.connection.PairedOrigin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Request
import okhttp3.Response
import okio.BufferedSource
import okio.appendingSink
import okio.buffer
import okio.sink
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection.HTTP_GONE
import java.net.HttpURLConnection.HTTP_NOT_FOUND
import java.net.HttpURLConnection.HTTP_OK
import java.net.HttpURLConnection.HTTP_PARTIAL
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal sealed interface Fetched {
    data class Done(
        val track: SavedTrack,
    ) : Fetched

    /** The server doesn't have it any more. */
    data object Missing : Fetched

    /** The server can't be reached, or is busy. */
    data object TryAgain : Fetched

    /** The server refuses this file for now, as after an edit that it hasn't scanned. */
    data object Refused : Fetched

    data object NoSpace : Fetched
}

/** Downloads one audio file, going on from an unfinished one when it is still the same version. */
internal class TrackDownload(
    private val folder: DownloadFolder,
    private val calls: Call.Factory,
) {
    suspend fun fetch(
        track: SavedTrack,
        received: (Long) -> Unit,
    ): Fetched =
        withContext(Dispatchers.IO) {
            val part = folder.unfinished(track.id)
            val versionFile = folder.version(track.id)
            val version = if (part.exists() && versionFile.exists()) versionFile.readText() else ""
            val request = Request.Builder().url(PairedOrigin.mediaUrl(track.path))
            if (version.isNotEmpty()) {
                request.header("Range", "bytes=${part.length()}-").header("If-Range", version)
            }
            try {
                calls.newCall(request.build()).await().use { response ->
                    when (response.code) {
                        HTTP_OK, HTTP_PARTIAL -> save(track, response, part, versionFile, received)
                        HTTP_NOT_FOUND, HTTP_GONE -> Fetched.Missing
                        UNSATISFIABLE -> {
                            // The unfinished file is not a start of the current one.
                            part.delete()
                            Fetched.TryAgain
                        }
                        in SERVER_ERRORS -> Fetched.TryAgain
                        else -> Fetched.Refused
                    }
                }
            } catch (_: IOException) {
                if (folder.usableSpace < SPARE_BYTES) Fetched.NoSpace else Fetched.TryAgain
            }
        }

    private suspend fun save(
        track: SavedTrack,
        response: Response,
        part: File,
        versionFile: File,
        received: (Long) -> Unit,
    ): Fetched {
        val body = checkNotNull(response.body)
        val start = if (response.code == HTTP_PARTIAL) part.length() else 0
        val length = body.contentLength()
        if (folder.usableSpace < length.coerceAtLeast(0) + SPARE_BYTES) return Fetched.NoSpace
        val tag = response.header("ETag").orEmpty()
        part.parentFile?.mkdirs()
        // The tag goes first: without it an unfinished file starts over.
        if (start == 0L) {
            part.delete()
            versionFile.writeText(tag)
        }
        write(body.source(), part, start, received)
        val total = part.length()
        return when {
            // A converted song has no length; the server breaks the connection if it can't finish one.
            length >= 0 && total != start + length -> Fetched.TryAgain
            total == 0L -> Fetched.Refused
            else -> {
                folder.finish(track.id)
                versionFile.delete()
                val type = response.header("Content-Type").orEmpty()
                Fetched.Done(track.copy(state = SavedState.DONE, bytes = total, type = type, tag = tag))
            }
        }
    }

    private suspend fun write(
        source: BufferedSource,
        part: File,
        start: Long,
        received: (Long) -> Unit,
    ) = withContext(Dispatchers.IO) {
        (if (start > 0) part.appendingSink() else part.sink()).buffer().use { sink ->
            var total = start
            while (true) {
                ensureActive()
                val count = source.read(sink.buffer, CHUNK)
                if (count < 0) break
                sink.emitCompleteSegments()
                total += count
                received(total)
            }
        }
    }

    private companion object {
        const val UNSATISFIABLE = 416
        const val CHUNK = 64L * 1024
        val SERVER_ERRORS = 500..599

        // Leaves room for the system and for this app's other files.
        const val SPARE_BYTES = 200L * 1024 * 1024
    }
}

private suspend fun Call.await(): Response =
    suspendCancellableCoroutine { waiting ->
        waiting.invokeOnCancellation { cancel() }
        enqueue(
            object : Callback {
                override fun onFailure(
                    call: Call,
                    e: IOException,
                ) = waiting.resumeWithException(e)

                override fun onResponse(
                    call: Call,
                    response: Response,
                ) = waiting.resume(response) { _, late, _ -> late.close() }
            },
        )
    }
