package com.ensignenterprises.audio.spotify.web

import retrofit2.http.GET
import retrofit2.http.Query

/** The read-only Web API calls behind the Spotify library view. */
internal interface SpotifyWebApi {
    @GET("v1/me/playlists")
    suspend fun playlists(
        @Query("limit") limit: Int,
        @Query("offset") offset: Int,
    ): PageJson<PlaylistJson>

    @GET("v1/me/tracks")
    suspend fun savedTracks(
        @Query("limit") limit: Int,
        @Query("offset") offset: Int,
    ): PageJson<SavedTrackJson>

    @GET("v1/me/albums")
    suspend fun savedAlbums(
        @Query("limit") limit: Int,
        @Query("offset") offset: Int,
    ): PageJson<SavedAlbumJson>
}
