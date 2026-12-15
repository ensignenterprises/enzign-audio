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
 * Reads the signed-in user's library playlists and albums from the Apple Music API, a page
 * at a time. The phone calls Apple directly with the build's developer token and the user's
 * token; neither reaches the user's server.
 */
internal class AppleMusicLibrary(
    private val http: OkHttpClient,
    private val developerToken: String,
    private val userToken: () -> String?,
    private val tokenRejected: (String) -> Unit,
    private val base: HttpUrl = API.toHttpUrl(),
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val json =
        Moshi
            .Builder()
            .add(KotlinJsonAdapterFactory())
            .build()
            .adapter(PageJson::class.java)

    suspend fun load(
        shelf: AppleMusicShelf,
        next: String? = null,
    ): AppleMusicLoad {
        val user = userToken() ?: return AppleMusicLoad.Failed(AppleMusicLoadProblem.SIGNED_OUT)
        val url = if (next == null) firstPage(shelf) else nextPage(shelf, next)
        return if (url == null) AppleMusicLoad.Loaded(emptyList(), null) else fetch(shelf, url, user)
    }

    private suspend fun fetch(
        shelf: AppleMusicShelf,
        url: HttpUrl,
        user: String,
    ): AppleMusicLoad {
        val request =
            Request
                .Builder()
                .url(url)
                .header("Authorization", "Bearer $developerToken")
                .header("Music-User-Token", user)
                .build()
        return try {
            withContext(io) {
                http.newCall(request).execute().use { response ->
                    if (response.code == HTTP_FORBIDDEN) tokenRejected(user)
                    val page = if (response.code == HTTP_OK) response.body?.source()?.let(json::fromJson) else null
                    page?.toLoad(shelf) ?: AppleMusicLoad.Failed(problemFor(response.code))
                }
            }
        } catch (_: IOException) {
            failed(AppleMusicLoadProblem.NETWORK)
        } catch (_: JsonDataException) {
            failed(AppleMusicLoadProblem.NETWORK)
        } catch (_: JsonEncodingException) {
            failed(AppleMusicLoadProblem.NETWORK)
        }
    }

    private fun problemFor(code: Int) =
        when (code) {
            HTTP_UNAUTHORIZED -> AppleMusicLoadProblem.BUILD_KEY
            HTTP_FORBIDDEN -> AppleMusicLoadProblem.SIGNED_OUT
            HTTP_TOO_MANY_REQUESTS -> AppleMusicLoadProblem.RATE_LIMITED
            else -> AppleMusicLoadProblem.NETWORK
        }

    private fun firstPage(shelf: AppleMusicShelf): HttpUrl =
        base
            .newBuilder()
            .addPathSegments(shelf.path)
            .addQueryParameter("limit", PAGE_SIZE.toString())
            .addQueryParameter("include", "catalog")
            .build()

    /** Apple's `next` is a path on the same host. Anything else is ignored, so the tokens only ever go to Apple. */
    private fun nextPage(
        shelf: AppleMusicShelf,
        next: String,
    ): HttpUrl? {
        val plain = next.startsWith("/${shelf.path}?") && !next.contains('#') && !next.contains('\\')
        val url = if (plain) base.resolve(next) else null
        return url?.takeIf { it.host == base.host && it.scheme == base.scheme && it.encodedPath == "/${shelf.path}" }
    }

    private fun failed(problem: AppleMusicLoadProblem) = AppleMusicLoad.Failed(problem)

    companion object {
        const val API = "https://api.music.apple.com/"
        const val PAGE_SIZE = 100
        private const val HTTP_OK = 200
        private const val HTTP_UNAUTHORIZED = 401
        private const val HTTP_FORBIDDEN = 403
        private const val HTTP_TOO_MANY_REQUESTS = 429
    }
}

private fun PageJson.toLoad(shelf: AppleMusicShelf): AppleMusicLoad {
    val rows = data.orEmpty()
    return AppleMusicLoad.Loaded(rows.mapNotNull { it?.toItem(shelf.kind) }, next?.takeIf { rows.isNotEmpty() })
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
        catalogId = catalog?.takeIf { it.matches(CATALOG_ID) },
    )
}

private val CATALOG_ID = Regex("[A-Za-z0-9.\\-]{1,64}")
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
