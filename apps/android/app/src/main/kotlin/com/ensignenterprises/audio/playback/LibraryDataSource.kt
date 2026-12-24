package com.ensignenterprises.audio.playback

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.HttpDataSource.HttpDataSourceException
import androidx.media3.datasource.TransferListener
import com.ensignenterprises.audio.playback.saved.TrackPieces
import com.ensignenterprises.audio.playback.saved.TrackReader
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import java.io.IOException

/** Reads one track for one preparation of the player, through a [TrackReader]. */
@OptIn(UnstableApi::class)
internal class LibraryDataSource(
    private val remotes: Media3Remote.Factory,
    private val saved: (HttpUrl) -> TrackPieces?,
) : DataSource {
    private var remote: Media3Remote? = null
    private var reader: TrackReader? = null
    private var spec: DataSpec? = null

    override fun open(dataSpec: DataSpec): Long {
        val fresh = reader == null || spec?.uri != dataSpec.uri
        spec = dataSpec
        if (fresh) {
            val url = dataSpec.uri.toString().toHttpUrl()
            val opened = remotes.create(url).also { remote = it }
            reader = TrackReader(opened, saved(url))
        }
        val length = reporting(HttpDataSourceException.TYPE_OPEN) { checkNotNull(reader).open(dataSpec.position) }
        return if (length == null) C.LENGTH_UNSET.toLong() else length - dataSpec.position
    }

    override fun read(
        buffer: ByteArray,
        offset: Int,
        length: Int,
    ): Int =
        if (length == 0) {
            0
        } else {
            reporting(HttpDataSourceException.TYPE_READ) { checkNotNull(reader).read(buffer, offset, length) }
        }

    /** The player's recovery tells errors apart by the kinds that Media3's own sources throw. */
    private inline fun <T> reporting(
        type: Int,
        block: () -> T,
    ): T =
        try {
            block()
        } catch (error: HttpDataSourceException) {
            throw error
        } catch (error: IOException) {
            throw HttpDataSourceException.createForIOException(error, checkNotNull(spec), type)
        }

    override fun addTransferListener(transferListener: TransferListener) = Unit

    override fun getUri(): Uri? = spec?.uri

    override fun getResponseHeaders(): Map<String, List<String>> = remote?.headers.orEmpty()

    /** The player opens it again after a seek, and the reader still knows the version. */
    override fun close() {
        remote?.close()
    }

    class Factory(
        client: OkHttpClient,
        private val saved: (HttpUrl) -> TrackPieces? = { null },
    ) : DataSource.Factory {
        private val remotes = Media3Remote.Factory(client)

        override fun createDataSource(): DataSource = LibraryDataSource(remotes, saved)
    }
}
