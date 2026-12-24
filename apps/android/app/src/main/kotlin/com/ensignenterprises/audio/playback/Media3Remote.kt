package com.ensignenterprises.audio.playback

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource.HttpDataSourceException
import androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException
import androidx.media3.datasource.okhttp.OkHttpDataSource
import com.ensignenterprises.audio.playback.saved.AnotherVersion
import com.ensignenterprises.audio.playback.saved.TrackRemote
import com.ensignenterprises.audio.playback.saved.TrackVersion
import com.ensignenterprises.audio.playback.saved.stillHas
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import java.io.IOException
import java.net.HttpURLConnection.HTTP_OK

/** Media3's own source gives up a request when the player interrupts it, as for a seek. */
@OptIn(UnstableApi::class)
internal class Media3Remote private constructor(
    private val client: OkHttpClient,
    private val source: OkHttpDataSource,
    private val url: HttpUrl,
) : TrackRemote {
    var headers: Map<String, List<String>> = emptyMap()
        private set

    override fun open(
        position: Long,
        end: Long?,
        tag: String?,
    ): TrackVersion? {
        val length = end?.minus(position) ?: C.LENGTH_UNSET.toLong()
        // Media3 asks for the whole file then, and gets it whatever its version is.
        val whole = position == 0L && end == null
        val spec =
            DataSpec
                .Builder()
                .setUri(Uri.parse(url.toString()))
                .setPosition(position)
                .setLength(length)
                .setHttpRequestHeaders(tag?.takeUnless { whole }?.let { mapOf(IF_RANGE to it) }.orEmpty())
                .build()
        val rest =
            try {
                source.open(spec)
            } catch (error: HttpDataSourceException) {
                val causes = generateSequence<Throwable>(error) { it.cause }
                throw causes.filterIsInstance<AnotherVersion>().firstOrNull() ?: error
            }
        headers = source.responseHeaders
        val total = value("Content-Range")?.substringAfterLast('/')?.toLongOrNull() ?: (position + rest)
        if (value("Accept-Ranges") != "bytes" || rest == C.LENGTH_UNSET.toLong()) return null
        return TrackVersion(value("ETag").orEmpty(), total, value("Content-Type").orEmpty())
    }

    private fun value(name: String) =
        headers.entries
            .find { it.key.equals(name, ignoreCase = true) }
            ?.value
            ?.firstOrNull()

    override fun read(
        buffer: ByteArray,
        offset: Int,
        count: Int,
    ): Int = source.read(buffer, offset, count)

    override fun current(tag: String): Boolean = client.stillHas(url, tag)

    override fun drop(error: IOException): Boolean {
        close()
        client.connectionPool.evictAll()
        return error !is InvalidResponseCodeException
    }

    override fun close() = source.close()

    class Factory(
        private val client: OkHttpClient,
    ) {
        private val sources =
            OkHttpDataSource.Factory(client.newBuilder().addInterceptor(::refuseAnotherVersion).build())

        fun create(url: HttpUrl) = Media3Remote(client, sources.createDataSource(), url)
    }
}

/** The server answers If-Range with the whole file when it has another version. */
private fun refuseAnotherVersion(chain: Interceptor.Chain): Response {
    val response = chain.proceed(chain.request())
    if (response.code == HTTP_OK && chain.request().header(IF_RANGE) != null) {
        response.close()
        throw AnotherVersion()
    }
    return response
}

private const val IF_RANGE = "If-Range"
