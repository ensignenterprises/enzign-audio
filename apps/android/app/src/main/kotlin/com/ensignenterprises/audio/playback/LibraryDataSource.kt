package com.ensignenterprises.audio.playback

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.okhttp.OkHttpDataSource
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import java.io.IOException
import java.net.HttpURLConnection.HTTP_OK

/**
 * Reads one track for one preparation of the player. Everything after the
 * first bytes must come from the same version of the file: a retagged one has
 * its audio elsewhere. If it changed, the player has to prepare it again.
 */
@OptIn(UnstableApi::class)
internal class LibraryDataSource private constructor(
    private val upstream: DataSource,
) : DataSource {
    private var tag: String? = null

    override fun open(dataSpec: DataSpec): Long {
        val known = tag?.takeIf { dataSpec.position > 0 }
        val spec = if (known == null) dataSpec else dataSpec.withAdditionalHeaders(mapOf(IF_RANGE to known))
        val length = upstream.open(spec)
        if (dataSpec.position == 0L) tag = responseHeaders.value("ETag")
        return length
    }

    override fun read(
        buffer: ByteArray,
        offset: Int,
        length: Int,
    ): Int = upstream.read(buffer, offset, length)

    override fun addTransferListener(transferListener: TransferListener) {
        upstream.addTransferListener(transferListener)
    }

    override fun getUri(): Uri? = upstream.uri

    override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders

    override fun close() = upstream.close()

    class Factory(
        client: OkHttpClient,
    ) : DataSource.Factory {
        private val requests =
            OkHttpDataSource.Factory(client.newBuilder().addInterceptor(::refuseAnotherVersion).build())

        override fun createDataSource(): DataSource = LibraryDataSource(requests.createDataSource())
    }
}

/** The server answers If-Range with the whole file when it has another version. */
private fun refuseAnotherVersion(chain: Interceptor.Chain): Response {
    val response = chain.proceed(chain.request())
    if (response.code == HTTP_OK && chain.request().header(IF_RANGE) != null) {
        response.close()
        throw IOException("The file changed")
    }
    return response
}

internal fun Map<String, List<String>>.value(name: String): String? =
    entries.find { it.key.equals(name, ignoreCase = true) }?.value?.firstOrNull()

private const val IF_RANGE = "If-Range"
