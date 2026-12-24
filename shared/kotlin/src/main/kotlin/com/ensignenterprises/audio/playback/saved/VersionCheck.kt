package com.ensignenterprises.audio.playback.saved

import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.io.InterruptedIOException
import java.net.HttpURLConnection.HTTP_INTERNAL_ERROR
import java.net.HttpURLConnection.HTTP_NOT_MODIFIED
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit

/**
 * Asks the server whether [url] still has the version with [tag], without
 * downloading it. Doesn't wait long, because the saved track can play without
 * an answer. Interrupting the thread gives up at once.
 */
internal fun OkHttpClient.stillHas(
    url: HttpUrl,
    tag: String,
    started: (Call) -> Unit = {},
): Boolean {
    val request =
        Request
            .Builder()
            .url(url)
            .head()
            .header("If-None-Match", tag)
            .build()
    val call = newCall(request).also { it.timeout().timeout(PATIENCE_SECONDS, TimeUnit.SECONDS) }
    started(call)
    val answer = CompletableFuture<Int>()
    call.enqueue(
        object : Callback {
            override fun onFailure(
                call: Call,
                e: IOException,
            ) {
                answer.completeExceptionally(e)
            }

            override fun onResponse(
                call: Call,
                response: Response,
            ) {
                response.close()
                if (response.code < HTTP_INTERNAL_ERROR) {
                    answer.complete(response.code)
                } else {
                    answer.completeExceptionally(IOException("The server can't answer now"))
                }
            }
        },
    )
    try {
        return answer.get() == HTTP_NOT_MODIFIED
    } catch (error: InterruptedException) {
        call.cancel()
        throw InterruptedIOException().initCause(error)
    } catch (error: ExecutionException) {
        throw IOException("The server did not answer", error)
    }
}

private const val PATIENCE_SECONDS = 4L
