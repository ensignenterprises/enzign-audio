package com.ensignenterprises.audio.api.apis

import com.ensignenterprises.audio.api.infrastructure.CollectionFormats.*
import retrofit2.http.*
import retrofit2.Response
import okhttp3.RequestBody
import com.squareup.moshi.Json

import com.ensignenterprises.audio.api.models.Playlist
import com.ensignenterprises.audio.api.models.PlaylistAdd
import com.ensignenterprises.audio.api.models.PlaylistCreate
import com.ensignenterprises.audio.api.models.PlaylistDetail
import com.ensignenterprises.audio.api.models.PlaylistList
import com.ensignenterprises.audio.api.models.PlaylistOrder
import com.ensignenterprises.audio.api.models.PlaylistRename
import com.ensignenterprises.audio.api.models.Problem

interface PlaylistsApi {
    /**
     * POST me/playlists/{playlistId}/items
     * Add tracks at a position, or at the end
     * Every track must be in the library. A playlist holds at most 5000 items.
     * Responses:
     *  - 401: The LAN HTTPS request did not provide a valid device credential.
     *  - 200: The playlist after adding.
     *  - 400: RFC 9457 problem details. 403 means the caller is not a paired device.
     *  - 403: RFC 9457 problem details. 403 means the caller is not a paired device.
     *  - 404: RFC 9457 problem details. 403 means the caller is not a paired device.
     *
     * @param playlistId
     * @param playlistAdd
     * @return [PlaylistDetail]
     */
    @POST("me/playlists/{playlistId}/items")
    suspend fun addPlaylistItems(@Path("playlistId") playlistId: kotlin.String, @Body playlistAdd: PlaylistAdd): PlaylistDetail

    /**
     * POST me/playlists
     * Create a playlist, optionally with tracks
     *
     * Responses:
     *  - 401: The LAN HTTPS request did not provide a valid device credential.
     *  - 201: The new playlist.
     *  - 400: RFC 9457 problem details. 403 means the caller is not a paired device.
     *  - 403: RFC 9457 problem details. 403 means the caller is not a paired device.
     *  - 404: RFC 9457 problem details. 403 means the caller is not a paired device.
     *
     * @param playlistCreate
     * @return [PlaylistDetail]
     */
    @POST("me/playlists")
    suspend fun createPlaylist(@Body playlistCreate: PlaylistCreate): PlaylistDetail

    /**
     * DELETE me/playlists/{playlistId}
     * Delete a playlist
     *
     * Responses:
     *  - 401: The LAN HTTPS request did not provide a valid device credential.
     *  - 204: The playlist was deleted.
     *  - 403: RFC 9457 problem details. 403 means the caller is not a paired device.
     *  - 404: RFC 9457 problem details. 403 means the caller is not a paired device.
     *
     * @param playlistId
     * @return [Unit]
     */
    @DELETE("me/playlists/{playlistId}")
    suspend fun deletePlaylist(@Path("playlistId") playlistId: kotlin.String)

    /**
     * GET me/playlists/{playlistId}
     * Get a playlist and its items in order
     * Items whose track is missing from the library are listed without track details.
     * Responses:
     *  - 401: The LAN HTTPS request did not provide a valid device credential.
     *  - 200: The playlist.
     *  - 403: RFC 9457 problem details. 403 means the caller is not a paired device.
     *  - 404: RFC 9457 problem details. 403 means the caller is not a paired device.
     *
     * @param playlistId
     * @return [PlaylistDetail]
     */
    @GET("me/playlists/{playlistId}")
    suspend fun getPlaylist(@Path("playlistId") playlistId: kotlin.String): PlaylistDetail

    /**
     * GET me/playlists
     * List the profile&#39;s playlists by name
     * Requires a paired device.
     * Responses:
     *  - 401: The LAN HTTPS request did not provide a valid device credential.
     *  - 200: All of the profile's playlists.
     *  - 403: RFC 9457 problem details. 403 means the caller is not a paired device.
     *
     * @return [PlaylistList]
     */
    @GET("me/playlists")
    suspend fun listPlaylists(): PlaylistList

    /**
     * DELETE me/playlists/{playlistId}/items/{itemId}
     * Remove one item
     *
     * Responses:
     *  - 401: The LAN HTTPS request did not provide a valid device credential.
     *  - 200: The playlist after removing.
     *  - 403: RFC 9457 problem details. 403 means the caller is not a paired device.
     *  - 404: RFC 9457 problem details. 403 means the caller is not a paired device.
     *
     * @param playlistId
     * @param itemId
     * @return [PlaylistDetail]
     */
    @DELETE("me/playlists/{playlistId}/items/{itemId}")
    suspend fun removePlaylistItem(@Path("playlistId") playlistId: kotlin.String, @Path("itemId") itemId: kotlin.String): PlaylistDetail

    /**
     * PATCH me/playlists/{playlistId}
     * Rename a playlist
     *
     * Responses:
     *  - 401: The LAN HTTPS request did not provide a valid device credential.
     *  - 200: The renamed playlist.
     *  - 400: RFC 9457 problem details. 403 means the caller is not a paired device.
     *  - 403: RFC 9457 problem details. 403 means the caller is not a paired device.
     *  - 404: RFC 9457 problem details. 403 means the caller is not a paired device.
     *
     * @param playlistId
     * @param playlistRename
     * @return [Playlist]
     */
    @PATCH("me/playlists/{playlistId}")
    suspend fun renamePlaylist(@Path("playlistId") playlistId: kotlin.String, @Body playlistRename: PlaylistRename): Playlist

    /**
     * PUT me/playlists/{playlistId}/items
     * Put the playlist&#39;s items in a new order
     * itemIds must list every current item exactly once, or the server answers 409.
     * Responses:
     *  - 401: The LAN HTTPS request did not provide a valid device credential.
     *  - 200: The playlist in its new order.
     *  - 403: RFC 9457 problem details. 403 means the caller is not a paired device.
     *  - 404: RFC 9457 problem details. 403 means the caller is not a paired device.
     *  - 409: RFC 9457 problem details. 403 means the caller is not a paired device.
     *
     * @param playlistId
     * @param playlistOrder
     * @return [PlaylistDetail]
     */
    @PUT("me/playlists/{playlistId}/items")
    suspend fun reorderPlaylist(@Path("playlistId") playlistId: kotlin.String, @Body playlistOrder: PlaylistOrder): PlaylistDetail

}
