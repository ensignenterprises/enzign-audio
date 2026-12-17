package com.ensignenterprises.audio.connection

import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okio.BufferedSource
import okio.ForwardingSource
import okio.buffer
import java.io.Closeable
import java.io.IOException
import java.net.HttpURLConnection.HTTP_BAD_GATEWAY
import java.net.HttpURLConnection.HTTP_UNAUTHORIZED
import java.net.Proxy
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * One HTTP client for a paired server that reaches it at home over pinned
 * HTTPS or away through the tailcat tunnel (ADR 0015). Callers address
 * [PairedOrigin]; each request is rewritten to the route [RouteSelector] picks.
 * The bearer credential goes only to the pinned home server. An idempotent
 * request that fails at home is retried once away.
 */
internal class ServerRoutes(
    record: PairingRecord,
    private val tunnels: Tunnels,
    private val unauthorized: () -> Unit,
) : Closeable {
    private val home = record.lan?.let { HomeRoute(PinnedServer(it.address, it.pin), it.credential) }
    private val away = record.remote
    private val lock = Any()
    private var tunnel: Tunnel? = null

    @Volatile private var closed = false

    val selector = RouteSelector(hasHome = home != null, hasAway = away != null, probeHome = ::probeHome)

    val client: OkHttpClient =
        (home?.server?.pinned(OkHttpClient.Builder()) ?: OkHttpClient.Builder().proxy(Proxy.NO_PROXY))
            .followRedirects(false)
            .followSslRedirects(false)
            .readTimeout(READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .addInterceptor(::route)
            .build()

    // Short timeouts: an unreachable home address must not delay the tunnel.
    private val probeClient =
        client
            .newBuilder()
            .apply { interceptors().clear() }
            .connectTimeout(PROBE_CONNECT_MILLIS, TimeUnit.MILLISECONDS)
            .callTimeout(PROBE_CALL_MILLIS, TimeUnit.MILLISECONDS)
            .retryOnConnectionFailure(false)
            .build()

    private fun route(chain: Interceptor.Chain): Response {
        if (closed) throw IOException("Connection closed")
        val original = chain.request()
        if (!PairedOrigin.sameOrigin(original.url)) throw IOException("Request outside the paired server")
        val first = selector.select()
        val response =
            try {
                chain.proceed(target(original, first))
            } catch (error: IOException) {
                val retry = retryRoute(chain, first, error)
                return finish(chain.proceed(target(original, retry)), retry)
            }
        return finish(response, first)
    }

    /** The route to retry a failed request on, or [error] if it must not be retried. */
    private fun retryRoute(
        chain: Interceptor.Chain,
        failed: Route,
        error: IOException,
    ): Route {
        if (chain.call().isCanceled()) throw error
        selector.failed(failed)
        val retry = selector.select()
        if (retry == failed || chain.request().method !in IDEMPOTENT) throw error
        return retry
    }

    private fun finish(
        response: Response,
        route: Route,
    ): Response {
        // The bridge answers 502 when the tunnel can't reach the server.
        if (route == Route.AWAY && response.code == HTTP_BAD_GATEWAY) selector.failed(route)
        val body = response.body
        if (response.code != HTTP_UNAUTHORIZED || body == null) {
            if (response.code == HTTP_UNAUTHORIZED) unauthorized()
            return response
        }
        // Revocation closes these routes, which cancels every call. Report it once the
        // caller has closed this response, or the 401 itself arrives as "Canceled".
        return response.newBuilder().body(AfterClose(body, unauthorized)).build()
    }

    private class AfterClose(
        private val delegate: ResponseBody,
        private val action: () -> Unit,
    ) : ResponseBody() {
        private val done = AtomicBoolean()

        override fun contentType() = delegate.contentType()

        override fun contentLength() = delegate.contentLength()

        // string() and bytes() close only the source, so closing it must count too.
        private val source by lazy {
            object : ForwardingSource(delegate.source()) {
                override fun close() {
                    try {
                        super.close()
                    } finally {
                        finished()
                    }
                }
            }.buffer()
        }

        override fun source(): BufferedSource = source

        override fun close() {
            try {
                delegate.close()
            } finally {
                finished()
            }
        }

        private fun finished() {
            if (done.compareAndSet(false, true)) action()
        }
    }

    private fun target(
        request: Request,
        route: Route,
    ): Request {
        val logical = request.url
        val builder = request.newBuilder().removeHeader("Authorization")
        return when (route) {
            Route.HOME -> {
                val home = checkNotNull(home)
                builder
                    .url(home.server.origin.rebase(logical))
                    .header("Authorization", "Bearer ${home.credential}")
                    .build()
            }
            Route.AWAY -> builder.url(tunnel().baseUrl.rebase(logical)).build()
        }
    }

    private fun tunnel(): Tunnel =
        synchronized(lock) {
            if (closed) throw IOException("Connection closed")
            tunnel ?: tunnels.open(checkNotNull(away).address, away.deviceKey).also { tunnel = it }
        }

    private fun probeHome(): Boolean {
        val home = home ?: return false
        val request =
            Request
                .Builder()
                .url(home.server.origin.rebase(PairedOrigin.mediaUrl(HEALTH_PATH)))
                .header("Authorization", "Bearer ${home.credential}")
                .build()
        return try {
            // Any answer from the pinned server means home is reachable.
            probeClient.newCall(request).execute().close()
            true
        } catch (_: IOException) {
            false
        }
    }

    override fun close() {
        val open =
            synchronized(lock) {
                closed = true
                tunnel.also { tunnel = null }
            }
        client.dispatcher.cancelAll()
        client.connectionPool.evictAll()
        open?.close()
    }

    private class HomeRoute(
        val server: PinnedServer,
        val credential: String,
    )

    private companion object {
        const val HEALTH_PATH = "/api/v1/system/health"
        const val READ_TIMEOUT_SECONDS = 30L
        const val PROBE_CONNECT_MILLIS = 1500L
        const val PROBE_CALL_MILLIS = 3000L
        val IDEMPOTENT = setOf("GET", "HEAD")
    }
}

/** Moves [logical]'s path and query under this base URL, which ends in a slash. */
private fun HttpUrl.rebase(logical: HttpUrl): HttpUrl =
    newBuilder()
        .addEncodedPathSegments(logical.encodedPath.removePrefix("/"))
        .encodedQuery(logical.encodedQuery)
        .build()
