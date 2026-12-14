package com.ensignenterprises.audio.spotify

import androidx.annotation.StringRes
import com.ensignenterprises.audio.R
import com.ensignenterprises.audio.spotify.web.AlbumJson
import com.ensignenterprises.audio.spotify.web.ImageJson
import com.ensignenterprises.audio.spotify.web.NamedJson
import com.ensignenterprises.audio.spotify.web.PageJson
import com.ensignenterprises.audio.spotify.web.PlaylistJson
import com.ensignenterprises.audio.spotify.web.SpotifyBearer
import com.ensignenterprises.audio.spotify.web.SpotifySignedOut
import com.ensignenterprises.audio.spotify.web.SpotifyWebApi
import com.ensignenterprises.audio.spotify.web.TrackJson
import com.squareup.moshi.JsonDataException
import com.squareup.moshi.JsonEncodingException
import okhttp3.OkHttpClient
import retrofit2.HttpException
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory
import retrofit2.create
import java.io.IOException
import kotlin.math.abs

internal enum class SpotifyShelf(
    @param:StringRes val label: Int,
) {
    PLAYLISTS(R.string.spotify_playlists),
    SONGS(R.string.spotify_songs),
    ALBUMS(R.string.spotify_albums),
}

/** One row of the Spotify library, exactly as Spotify names it. */
internal data class SpotifyItem(
    val uri: String,
    val title: String,
    val subtitle: String,
    val artwork: String?,
    val link: String?,
    val explicit: Boolean = false,
)

internal sealed interface SpotifyLoad {
    data class Loaded(
        val items: List<SpotifyItem>,
        val nextOffset: Int?,
    ) : SpotifyLoad

    data class Failed(
        val problem: SpotifyLoadProblem,
    ) : SpotifyLoad
}

internal enum class SpotifyLoadProblem {
    NETWORK,

    /** Spotify refused this account, as it does for anyone not on a development-mode app's tester list. */
    NOT_ALLOWED,

    RATE_LIMITED,
    SIGNED_OUT,
}

/** Reads the signed-in user's playlists, liked songs and saved albums, a page at a time. */
internal class SpotifyLibrary(
    private val api: SpotifyWebApi,
) {
    suspend fun load(
        shelf: SpotifyShelf,
        offset: Int,
    ): SpotifyLoad =
        try {
            when (shelf) {
                SpotifyShelf.PLAYLISTS -> api.playlists(PAGE_SIZE, offset).toLoad(offset) { it.toItem() }
                SpotifyShelf.SONGS -> api.savedTracks(PAGE_SIZE, offset).toLoad(offset) { it.track?.toItem() }
                SpotifyShelf.ALBUMS -> api.savedAlbums(PAGE_SIZE, offset).toLoad(offset) { it.album?.toItem() }
            }
        } catch (_: SpotifySignedOut) {
            SpotifyLoad.Failed(SpotifyLoadProblem.SIGNED_OUT)
        } catch (e: HttpException) {
            SpotifyLoad.Failed(
                when (e.code()) {
                    HTTP_FORBIDDEN -> SpotifyLoadProblem.NOT_ALLOWED
                    HTTP_TOO_MANY_REQUESTS -> SpotifyLoadProblem.RATE_LIMITED
                    HTTP_UNAUTHORIZED -> SpotifyLoadProblem.SIGNED_OUT
                    else -> SpotifyLoadProblem.NETWORK
                },
            )
        } catch (_: IOException) {
            SpotifyLoad.Failed(SpotifyLoadProblem.NETWORK)
        } catch (_: JsonDataException) {
            SpotifyLoad.Failed(SpotifyLoadProblem.NETWORK)
        } catch (_: JsonEncodingException) {
            SpotifyLoad.Failed(SpotifyLoadProblem.NETWORK)
        }

    companion object {
        const val PAGE_SIZE = 50
        private const val HTTP_UNAUTHORIZED = 401
        private const val HTTP_FORBIDDEN = 403
        private const val HTTP_TOO_MANY_REQUESTS = 429
        const val WEB_API = "https://api.spotify.com/"

        /** A library that signs every Web API call with [token] (see [SpotifySession.accessToken]). */
        fun create(
            token: suspend (rejected: String?) -> String?,
            http: OkHttpClient,
            baseUrl: String = WEB_API,
        ) = SpotifyLibrary(
            Retrofit
                .Builder()
                .baseUrl(baseUrl)
                .client(http.newBuilder().addInterceptor(SpotifyBearer(token)).build())
                .addConverterFactory(MoshiConverterFactory.create(spotifyMoshi))
                .build()
                .create<SpotifyWebApi>(),
        )
    }
}

private fun <T> PageJson<T>.toLoad(
    offset: Int,
    convert: (T) -> SpotifyItem?,
): SpotifyLoad {
    val rows = items.orEmpty()
    val following = offset + rows.size
    val more = next != null && rows.isNotEmpty() && (total == null || following < total)
    return SpotifyLoad.Loaded(rows.mapNotNull { it?.let(convert) }, following.takeIf { more })
}

private fun PlaylistJson.toItem(): SpotifyItem? = item(uri, name, owner?.displayName.orEmpty(), images, links?.spotify)

private fun TrackJson.toItem(): SpotifyItem? =
    item(uri, name, artists.names(), album?.images, links?.spotify)?.copy(explicit = explicit == true)

private fun AlbumJson.toItem(): SpotifyItem? = item(uri, name, artists.names(), images, links?.spotify)

private fun item(
    uri: String?,
    name: String?,
    subtitle: String,
    images: List<ImageJson>?,
    link: String?,
): SpotifyItem? {
    if (uri == null || !uri.startsWith("spotify:") || name.isNullOrEmpty()) return null
    return SpotifyItem(
        uri = uri,
        title = name,
        subtitle = subtitle,
        artwork = images?.artwork(),
        link = link?.takeIf { it.startsWith("https://open.spotify.com/") },
    )
}

private fun List<NamedJson>?.names() = orEmpty().mapNotNull { it.name }.joinToString(", ")

private const val ARTWORK_SIZE = 300

/** The image closest to the size a row shows, served from Spotify's own image host over HTTPS. */
private fun List<ImageJson>.artwork(): String? =
    filter { it.url?.startsWith("https://") == true }
        .minByOrNull { abs((it.width ?: ARTWORK_SIZE) - ARTWORK_SIZE) }
        ?.url

@get:StringRes
internal val SpotifyLoadProblem.message: Int
    get() =
        when (this) {
            SpotifyLoadProblem.NETWORK -> R.string.spotify_network
            SpotifyLoadProblem.NOT_ALLOWED -> R.string.spotify_not_allowed
            SpotifyLoadProblem.RATE_LIMITED -> R.string.spotify_rate_limited
            SpotifyLoadProblem.SIGNED_OUT -> R.string.spotify_expired
        }
