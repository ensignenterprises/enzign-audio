package com.ensignenterprises.audio.connection

import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okio.Buffer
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
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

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
    private val downloads: Interceptor? = null,
    private val cache: ResponseCache? = null,
    private val quality: AwayQuality? = null,
    private val unauthorized: () -> Unit,
) : Closeable {
    private val home = record.lan?.let { HomeRoute(PinnedServer(it.address, it.pin), it.credential) }
    private val away = record.remote
    private val lock = Any()
    private var tunnel: Tunnel? = null
    private var lastTunnelFailure: TimeMark? = null
    private var reopenAfter: TimeMark? = null

    @Volatile private var closed = false

    val selector = RouteSelector(hasHome = home != null, hasAway = away != null, probeHome = ::probeHome)

    val client: OkHttpClient =
        (home?.server?.pinned(OkHttpClient.Builder()) ?: OkHttpClient.Builder().proxy(Proxy.NO_PROXY))
            .followRedirects(false)
            .followSslRedirects(false)
            .readTimeout(READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            // First, so that downloads answer whatever the route.
            .apply { downloads?.let(::addInterceptor) }
            // Before the route too, so that an answer from home also counts away.
            .apply { cache?.let(::addInterceptor) }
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
        return try {
            sendVia(chain, original, first)
        } catch (error: IOException) {
            sendVia(chain, original, retryRoute(chain, first, error))
        }
    }

    private fun retryRoute(
        chain: Interceptor.Chain,
        first: Route,
        error: IOException,
    ): Route {
        val cancelled = chain.call().isCanceled() || Thread.currentThread().isInterrupted
        if (cancelled || chain.request().method !in IDEMPOTENT) throw error
        val retry = selector.select()
        if (retry == first) throw error
        return retry
    }

    private fun sendVia(
        chain: Interceptor.Chain,
        original: Request,
        route: Route,
    ): Response {
        val bridge = if (route == Route.AWAY) tunnel() else null
        val target = original.newBuilder().removeHeader("Authorization")
        if (bridge != null) {
            val saves = quality?.savesData == true && original.tag(OriginalOnly::class.java) == null
            target.url(bridge.baseUrl.rebase(if (saves) original.url.savingData() else original.url))
        } else {
            val home = checkNotNull(home)
            target.url(home.server.origin.rebase(original.url)).header("Authorization", "Bearer ${home.credential}")
        }
        val response =
            try {
                chain.proceed(target.build())
            } catch (error: IOException) {
                if (!chain.call().isCanceled() && !Thread.currentThread().isInterrupted) {
                    if (bridge == null) selector.failed(Route.HOME) else failedTunnel(bridge)
                }
                throw error
            }
        return finish(chain, response, bridge)
    }

    private fun finish(
        chain: Interceptor.Chain,
        response: Response,
        bridge: Tunnel?,
    ): Response {
        if (bridge != null && response.code == HTTP_BAD_GATEWAY) failedTunnel(bridge)
        val body = response.body
        if (body == null) {
            if (response.code == HTTP_UNAUTHORIZED) unauthorized()
            return response
        }
        // Revocation cancels calls. Wait for the caller to close the body so it can receive the 401.
        val onClose = if (response.code == HTTP_UNAUTHORIZED) unauthorized else null
        val onReadFailure: (() -> Unit)? =
            if (bridge == null || response.code == HTTP_BAD_GATEWAY) {
                null
            } else {
                {
                    // Media3 interrupts its loader on seek or skip without cancelling the OkHttp call.
                    if (!chain.call().isCanceled() && !Thread.currentThread().isInterrupted) failedTunnel(bridge)
                }
            }
        return if (onClose == null && onReadFailure == null) {
            response
        } else {
            response.newBuilder().body(RoutedBody(body, onClose, onReadFailure)).build()
        }
    }

    private class RoutedBody(
        private val delegate: ResponseBody,
        private val onClose: (() -> Unit)?,
        private val onReadFailure: (() -> Unit)?,
    ) : ResponseBody() {
        private val done = AtomicBoolean()

        override fun contentType() = delegate.contentType()

        override fun contentLength() = delegate.contentLength()

        // string() and bytes() close only the source, so closing it must count too.
        private val source by lazy {
            object : ForwardingSource(delegate.source()) {
                override fun read(
                    sink: Buffer,
                    byteCount: Long,
                ): Long =
                    try {
                        super.read(sink, byteCount)
                    } catch (error: IOException) {
                        onReadFailure?.invoke()
                        throw error
                    }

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
            if (done.compareAndSet(false, true)) onClose?.invoke()
        }
    }

    fun networkChanged() {
        synchronized(lock) {
            dropTunnel()
            lastTunnelFailure = null
            reopenAfter = null
            selector.networkChanged()
        }
    }

    private fun failedTunnel(failed: Tunnel) {
        synchronized(lock) {
            if (tunnel !== failed) return
            dropTunnel()
            selector.failed(Route.AWAY)
            val now = TimeSource.Monotonic.markNow()
            if (lastTunnelFailure?.elapsedNow()?.let { it < REOPEN_DELAY } == true) {
                reopenAfter = now + REOPEN_DELAY
            }
            lastTunnelFailure = now
        }
    }

    // Called with the lock held, so the old bridge closes before a replacement opens.
    private fun dropTunnel() {
        val open = tunnel
        tunnel = null
        try {
            open?.close()
        } catch (_: IOException) {
            // The bridge has already stopped its listener before reporting a close error.
        }
    }

    private fun tunnel(): Tunnel =
        synchronized(lock) {
            if (closed) throw IOException("Connection closed")
            tunnel?.let { return it }
            if (reopenAfter?.hasNotPassedNow() == true) throw IOException("Tunnel reconnect delayed")
            val remote = checkNotNull(away)
            try {
                tunnels.open(remote.address, remote.deviceKey).also { tunnel = it }
            } catch (error: IOException) {
                reopenAfter = TimeSource.Monotonic.markNow() + REOPEN_DELAY
                selector.failed(Route.AWAY)
                throw error
            }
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
        cache?.close()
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
        val REOPEN_DELAY = 1.seconds
        val IDEMPOTENT = setOf("GET", "HEAD")
    }
}

/** Moves [logical]'s path and query under this base URL, which ends in a slash. */
private fun HttpUrl.rebase(logical: HttpUrl): HttpUrl =
    newBuilder()
        .addEncodedPathSegments(logical.encodedPath.removePrefix("/"))
        .encodedQuery(logical.encodedQuery)
        .build()
