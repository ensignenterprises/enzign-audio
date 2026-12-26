package com.ensignenterprises.audio.applemusic

import androidx.annotation.StringRes
import com.ensignenterprises.audio.R
import com.squareup.moshi.JsonDataException
import com.squareup.moshi.JsonEncodingException
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException

internal enum class AppleMusicShelf(
    @param:StringRes val label: Int,
    val path: String,
    val kind: AppleMusicKind,
) {
    PLAYLISTS(R.string.apple_music_playlists, "v1/me/library/playlists", AppleMusicKind.PLAYLIST),
    ALBUMS(R.string.apple_music_albums, "v1/me/library/albums", AppleMusicKind.ALBUM),
}

/**
 * One row of the user's Apple Music library, exactly as Apple names it. [catalogId] is null
 * for items only the Apple Music app can play.
 */
internal data class AppleMusicItem(
    val id: String,
    val kind: AppleMusicKind,
    val title: String,
    val subtitle: String,
    val artwork: String?,
    val catalogId: String?,
    /** The album a song is on. */
    val album: String = "",
)

internal sealed interface AppleMusicLoad {
    /** [next] is Apple's path to the following page, or null on the last one. */
    data class Loaded(
        val items: List<AppleMusicItem>,
        val next: String?,
    ) : AppleMusicLoad

    data class Failed(
        val problem: AppleMusicLoadProblem,
    ) : AppleMusicLoad
}

internal enum class AppleMusicLoadProblem {
    NETWORK,

    /** Apple refused the developer token: this build's MusicKit key expired or was revoked. */
    BUILD_KEY,

    RATE_LIMITED,

    /** Apple refused the user's token, so the user must sign in again. */
    SIGNED_OUT,
}

/**
 * Reads the signed-in user's library playlists and albums, and the songs in them, from the
 * Apple Music API, a page at a time. The phone calls Apple directly with the build's developer token and the user's
 * token; neither reaches the user's server.
 */
internal class AppleMusicLibrary(
    http: OkHttpClient,
    private val developerToken: String,
    private val userToken: () -> String?,
    private val tokenRejected: (String) -> Unit,
    private val base: HttpUrl = API.toHttpUrl(),
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val http = http.newBuilder().followRedirects(false).build()
    private val json =
        Moshi
            .Builder()
            .add(KotlinJsonAdapterFactory())
            .build()
            .adapter(PageJson::class.java)

    suspend fun load(
        shelf: AppleMusicShelf,
        next: String? = null,
    ): AppleMusicLoad = load(shelf.path, shelf.kind, next)

    /** The songs in the user's playlist or album [collection], in its order. */
    suspend fun songs(
        collection: AppleMusicItem,
        next: String? = null,
    ): AppleMusicLoad {
        val shelf = AppleMusicShelf.entries.firstOrNull { it.kind == collection.kind }
        if (shelf == null || !collection.id.matches(APPLE_ID)) return NOTHING
        return load("${shelf.path}/${collection.id}/tracks", AppleMusicKind.SONG, next)
    }

    private suspend fun load(
        path: String,
        kind: AppleMusicKind,
        next: String?,
    ): AppleMusicLoad {
        val user = userToken() ?: return AppleMusicLoad.Failed(AppleMusicLoadProblem.SIGNED_OUT)
        val url = if (next == null) firstPage(path, kind) else nextPage(path, next)
        return if (url == null) NOTHING else fetch(url, user, tracks = kind == AppleMusicKind.SONG) { it.toLoad(kind) }
    }

    /** Search only on submission. Use the listener's actual storefront, even with an empty library. */
    suspend fun search(term: String): AppleMusicLoad {
        val query = term.trim()
        val user = userToken() ?: return failed(AppleMusicLoadProblem.SIGNED_OUT)
        val storefront = base.newBuilder().addPathSegments("v1/me/storefront").build()
        return if (query.isEmpty()) NOTHING else searchStorefront(storefront, user, query)
    }

    private suspend fun searchStorefront(
        storefront: HttpUrl,
        user: String,
        query: String,
    ): AppleMusicLoad =
        fetch(storefront, user) { page ->
            val country = page.data?.singleOrNull()?.id
            if (country == null || !country.matches(STOREFRONT)) return@fetch failed(AppleMusicLoadProblem.NETWORK)
            if (userToken() != user) return@fetch failed(AppleMusicLoadProblem.SIGNED_OUT)
            val url =
                base
                    .newBuilder()
                    .addPathSegments("v1/catalog/$country/search")
                    .addQueryParameter("types", "songs")
                    .addQueryParameter("term", query)
                    .addQueryParameter("limit", "25")
                    .build()
            // The public catalog needs only the developer token.
            fetch(url, null) { it.catalogSongs() }
        }

    private suspend fun fetch(
        url: HttpUrl,
        user: String?,
        tracks: Boolean = false,
        read: suspend (PageJson) -> AppleMusicLoad,
    ): AppleMusicLoad {
        val request =
            Request
                .Builder()
                .url(url)
                .header("Authorization", "Bearer $developerToken")
                .apply { if (user != null) header("Music-User-Token", user) }
                .build()
        return try {
            withContext(io) {
                val page =
                    http.newCall(request).execute().use { response ->
                        if (response.code == HTTP_NOT_FOUND && tracks) return@withContext NOTHING
                        if (response.code != HTTP_OK) return@withContext failed(problemFor(response.code, user))
                        response.body?.source()?.let(json::fromJson)
                    }
                if (page == null) failed(AppleMusicLoadProblem.NETWORK) else read(page)
            }
        } catch (_: IOException) {
            failed(AppleMusicLoadProblem.NETWORK)
        } catch (_: JsonDataException) {
            failed(AppleMusicLoadProblem.NETWORK)
        } catch (_: JsonEncodingException) {
            failed(AppleMusicLoadProblem.NETWORK)
        }
    }

    private fun problemFor(
        code: Int,
        user: String?,
    ) =
        when (code) {
            HTTP_UNAUTHORIZED -> AppleMusicLoadProblem.BUILD_KEY
            HTTP_FORBIDDEN ->
                if (user == null) {
                    AppleMusicLoadProblem.BUILD_KEY
                } else {
                    tokenRejected(user)
                    AppleMusicLoadProblem.SIGNED_OUT
                }
            HTTP_TOO_MANY_REQUESTS -> AppleMusicLoadProblem.RATE_LIMITED
            else -> AppleMusicLoadProblem.NETWORK
        }

    private fun firstPage(
        path: String,
        kind: AppleMusicKind,
    ): HttpUrl =
        base
            .newBuilder()
            .addPathSegments(path)
            .addQueryParameter("limit", PAGE_SIZE.toString())
            // Songs already carry their catalogue ID.
            .apply { if (kind != AppleMusicKind.SONG) addQueryParameter("include", "catalog") }
            .build()

    /** Apple's `next` is a path on the same host. Anything else is ignored, so the tokens only ever go to Apple. */
    private fun nextPage(
        path: String,
        next: String,
    ): HttpUrl? {
        val plain = next.startsWith("/$path?") && !next.contains('#') && !next.contains('\\')
        val url = if (plain) base.resolve(next) else null
        return url?.takeIf { it.host == base.host && it.scheme == base.scheme && it.encodedPath == "/$path" }
    }

    private fun failed(problem: AppleMusicLoadProblem) = AppleMusicLoad.Failed(problem)

    companion object {
        const val API = "https://api.music.apple.com/"
        const val PAGE_SIZE = 100
        private const val HTTP_OK = 200
        private const val HTTP_UNAUTHORIZED = 401
        private const val HTTP_FORBIDDEN = 403
        private const val HTTP_NOT_FOUND = 404
        private const val HTTP_TOO_MANY_REQUESTS = 429
        private val NOTHING = AppleMusicLoad.Loaded(emptyList(), null)
    }
}

private fun PageJson.toLoad(kind: AppleMusicKind): AppleMusicLoad {
    val rows = data.orEmpty()
    return AppleMusicLoad.Loaded(rows.mapNotNull { it?.toItem(kind) }, next?.takeIf { rows.isNotEmpty() })
}

private fun PageJson.catalogSongs(): AppleMusicLoad {
    val found = results ?: return AppleMusicLoad.Failed(AppleMusicLoadProblem.NETWORK)
    val songs =
        found.songs?.data.orEmpty().mapNotNull { row ->
            if (row?.type != "songs" || row.id == null || !row.id.matches(SONG_ID)) return@mapNotNull null
            row.toItem(AppleMusicKind.SONG)?.copy(catalogId = row.id)
        }
    return AppleMusicLoad.Loaded(songs.distinctBy { it.id }, null)
}

private fun ResourceJson.toItem(kind: AppleMusicKind): AppleMusicItem? {
    val name = attributes?.name?.takeIf { it.isNotBlank() }
    if (id == null || name == null) return null
    val catalog =
        relationships
            ?.catalog
            ?.data
            ?.firstOrNull()
            ?.id ?: attributes.playParams?.catalogId ?: attributes.playParams?.globalId
    return AppleMusicItem(
        id = id,
        kind = kind,
        title = name,
        subtitle = attributes.artistName.orEmpty(),
        artwork = attributes.artwork?.url?.appleMusicArtworkUrl(),
        // MusicKit plays a playlist's songs here, not its videos.
        catalogId = catalog?.takeIf { it.matches(APPLE_ID) && type != MUSIC_VIDEO },
        album = attributes.albumName.orEmpty(),
    )
}

private const val MUSIC_VIDEO = "library-music-videos"
private val STOREFRONT = Regex("[a-z]{2}")
private val SONG_ID = Regex("[0-9]{1,20}")
private val APPLE_ID = Regex("[A-Za-z0-9.\\-]{1,64}")
private const val ARTWORK_SIZE = "300"
private const val HTTPS_PORT = 443

/** Apple's artwork template at the size a row shows, only from Apple's image CDN over HTTPS. */
internal fun String.appleMusicArtworkUrl(): String? {
    val sized = replace("{w}", ARTWORK_SIZE).replace("{h}", ARTWORK_SIZE).replace("{f}", "jpg")
    val url = sized.toHttpUrlOrNull() ?: return null
    val ok = url.isHttps && url.host.endsWith(".mzstatic.com") && url.port == HTTPS_PORT && url.username.isEmpty()
    return url.toString().takeIf { ok }
}

@get:StringRes
internal val AppleMusicLoadProblem.message: Int
    get() =
        when (this) {
            AppleMusicLoadProblem.NETWORK -> R.string.apple_music_network
            AppleMusicLoadProblem.BUILD_KEY -> R.string.apple_music_build_key
            AppleMusicLoadProblem.RATE_LIMITED -> R.string.apple_music_rate_limited
            AppleMusicLoadProblem.SIGNED_OUT -> R.string.apple_music_expired
        }
