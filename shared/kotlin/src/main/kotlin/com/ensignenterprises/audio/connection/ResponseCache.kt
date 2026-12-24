package com.ensignenterprises.audio.connection

import okhttp3.Interceptor
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import java.io.Closeable
import java.io.IOException
import java.net.HttpURLConnection.HTTP_BAD_GATEWAY
import java.net.HttpURLConnection.HTTP_GATEWAY_TIMEOUT
import java.net.HttpURLConnection.HTTP_NOT_FOUND
import java.net.HttpURLConnection.HTTP_NOT_MODIFIED
import java.net.HttpURLConnection.HTTP_OK
import java.util.concurrent.TimeUnit

/**
 * Keeps pictures and lists that the server lets this device keep, so they show
 * at once and are downloaded again only after a change. Requests still name
 * [PairedOrigin] here, so an answer from home also counts away. Without a
 * connection an old answer is better than none. Audio passes through.
 */
internal class ResponseCache(
    private val folder: ResponseFolder,
    private val change: ChangeMark? = null,
    private val now: () -> Long = System::currentTimeMillis,
) : Interceptor,
    Closeable by folder {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val plain = OWN_CONDITIONS.none { request.header(it) != null }
        val eligible = request.method == "GET" && plain && PairedOrigin.sameOrigin(request.url)
        if (!eligible) return chain.proceed(request)
        val saved = folder.read(request.url.toString())
        return when {
            request.cacheControl.onlyIfCached ->
                saved?.takeIf(::showable)?.answer(request) ?: nothingSaved(request)
            saved?.fresh(now()) == true -> saved.answer(request)
            else -> ask(chain, request, saved)
        }
    }

    private fun showable(saved: SavedResponse) = change?.allows(saved) != false

    private fun nothingSaved(request: Request): Response =
        Response
            .Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(HTTP_GATEWAY_TIMEOUT)
            .message("Not saved")
            .body("".toResponseBody())
            .build()

    private fun ask(
        chain: Interceptor.Chain,
        request: Request,
        saved: SavedResponse?,
    ): Response {
        val tag = saved?.tag.orEmpty()
        val asked = if (tag.isEmpty()) request else request.newBuilder().header("If-None-Match", tag).build()
        val response =
            try {
                chain.proceed(asked)
            } catch (error: IOException) {
                if (saved == null || !showable(saved) || chain.call().isCanceled()) throw error
                return saved.answer(request)
            }
        return when {
            response.code == HTTP_OK -> keep(request, response)
            response.code == HTTP_NOT_MODIFIED && saved != null -> {
                response.close()
                folder.store(saved.current(now()))
                saved.answer(request)
            }
            response.code in TUNNEL_DOWN && saved != null && showable(saved) -> {
                response.close()
                saved.answer(request)
            }
            else -> {
                if (response.code == HTTP_NOT_FOUND) folder.delete(request.url.toString())
                response
            }
        }
    }

    private fun keep(
        request: Request,
        response: Response,
    ): Response {
        val body = response.body
        val seconds = response.keptSeconds()
        // Reading ahead leaves a longer answer whole for the caller.
        if (body == null || seconds == null || body.source().request(MAX_ANSWER + 1)) return response
        val bytes = body.bytes()
        folder.store(
            SavedResponse(
                url = request.url.toString(),
                tag = response.header("ETag").orEmpty(),
                type = response.header("Content-Type").orEmpty(),
                checkedAt = now(),
                freshMillis = TimeUnit.SECONDS.toMillis(seconds),
                body = bytes,
            ),
        )
        return response.newBuilder().body(bytes.toResponseBody(body.contentType())).build()
    }

    /** How long the answer is good without asking again, or null if it must not be kept. */
    private fun Response.keptSeconds(): Long? {
        val type = header("Content-Type").orEmpty()
        val picture = type.startsWith("image/")
        val caching = cacheControl
        return when {
            caching.noStore || !(picture || type.startsWith("application/json")) -> null
            // Through the tunnel, a server from before cover tags says nothing about them.
            picture && header("Cache-Control") == null -> TimeUnit.DAYS.toSeconds(1)
            header("ETag") == null -> null
            caching.noCache -> 0
            else -> caching.maxAgeSeconds.coerceAtLeast(0).toLong()
        }
    }

    private companion object {
        const val MAX_ANSWER = 4L * 1024 * 1024
        val OWN_CONDITIONS = listOf("Range", "If-None-Match")

        val TUNNEL_DOWN = setOf(HTTP_BAD_GATEWAY, HTTP_GATEWAY_TIMEOUT)
    }
}
