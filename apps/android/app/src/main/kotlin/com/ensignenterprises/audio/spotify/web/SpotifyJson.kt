package com.ensignenterprises.audio.spotify.web

import com.squareup.moshi.Json

// The slices of Spotify's JSON this app reads (Web API as of the February 2026 changes).
// Every field is optional, so a field Spotify drops leaves a gap instead of failing the page.

internal class TokenResponse(
    @Json(name = "access_token") val accessToken: String?,
    @Json(name = "token_type") val tokenType: String?,
    @Json(name = "expires_in") val expiresIn: Long?,
    @Json(name = "refresh_token") val refreshToken: String?,
    val scope: String?,
)

internal class PageJson<T>(
    val items: List<T?>?,
    val next: String?,
    val offset: Int?,
    val total: Int?,
)

internal class ImageJson(
    val url: String?,
    val width: Int?,
)

internal class LinksJson(
    val spotify: String?,
)

internal class NamedJson(
    val name: String?,
)

internal class OwnerJson(
    @Json(name = "display_name") val displayName: String?,
)

internal class CountJson(
    val total: Int?,
)

internal class PlaylistJson(
    val name: String?,
    val uri: String?,
    val images: List<ImageJson>?,
    val owner: OwnerJson?,
    // Renamed from `tracks` in February 2026.
    val items: CountJson?,
    @Json(name = "external_urls") val links: LinksJson?,
)

internal class AlbumJson(
    val name: String?,
    val uri: String?,
    val images: List<ImageJson>?,
    val artists: List<NamedJson>?,
    @Json(name = "external_urls") val links: LinksJson?,
)

internal class TrackJson(
    val name: String?,
    val uri: String?,
    val explicit: Boolean?,
    val artists: List<NamedJson>?,
    val album: AlbumJson?,
    @Json(name = "external_urls") val links: LinksJson?,
)

internal class SavedTrackJson(
    val track: TrackJson?,
)

internal class SavedAlbumJson(
    val album: AlbumJson?,
)
