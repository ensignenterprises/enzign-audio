package com.ensignenterprises.audio.api.apis

import com.ensignenterprises.audio.api.infrastructure.CollectionFormats.*
import retrofit2.http.*
import retrofit2.Response
import okhttp3.RequestBody
import com.squareup.moshi.Json

import com.ensignenterprises.audio.api.models.FavoriteKind
import com.ensignenterprises.audio.api.models.PlaybackQueue
import com.ensignenterprises.audio.api.models.PlayedUpdate
import com.ensignenterprises.audio.api.models.Problem
import com.ensignenterprises.audio.api.models.Progress
import com.ensignenterprises.audio.api.models.ProgressKind
import com.ensignenterprises.audio.api.models.ProgressList
import com.ensignenterprises.audio.api.models.ProgressUpdate
import com.ensignenterprises.audio.api.models.QueueSnapshot
import com.ensignenterprises.audio.api.models.RecentList
import com.ensignenterprises.audio.api.models.SpokenBookmarkList
import com.ensignenterprises.audio.api.models.SpokenPosition

interface ProgressApi {
    /**
     * DELETE me/progress/{kind}/{itemId}
     * Forget the position in a track or book
     * Idempotent.
     * Responses:
     *  - 401: The LAN HTTPS request did not provide a valid device credential.
     *  - 204: No position is saved.
     *  - 403: RFC 9457 problem details. 403 means the caller is not a paired device.
     *
     * @param kind
     * @param itemId
     * @return [Unit]
     */
    @DELETE("me/progress/{kind}/{itemId}")
    suspend fun deleteProgress(@Path("kind") kind: ProgressKind, @Path("itemId") itemId: kotlin.String)

    /**
     * DELETE me/bookmarks/{bookId}/{bookmarkId}
     * Forget a bookmark on this profile
     *
     * Responses:
     *  - 204: Bookmark absent.
     *  - 401: The LAN HTTPS request did not provide a valid device credential.
     *  - 403: RFC 9457 problem details. 403 means the caller is not a paired device.
     *
     * @param bookId
     * @param bookmarkId
     * @return [Unit]
     */
    @DELETE("me/bookmarks/{bookId}/{bookmarkId}")
    suspend fun deleteSpokenBookmark(@Path("bookId") bookId: kotlin.String, @Path("bookmarkId") bookmarkId: kotlin.String)

    /**
     * GET me/queue
     * Resume the last queue saved by this profile, with current media URLs
     *
     * Responses:
     *  - 200: Tracks in saved playback order, including duplicates.
     *  - 401: The LAN HTTPS request did not provide a valid device credential.
     *  - 403: RFC 9457 problem details. 403 means the caller is not a paired device.
     *  - 404: RFC 9457 problem details. 403 means the caller is not a paired device.
     *
     * @return [PlaybackQueue]
     */
    @GET("me/queue")
    suspend fun getPlaybackQueue(): PlaybackQueue

    /**
     * GET me/progress/{kind}/{itemId}
     * Get the position in one track or book
     *
     * Responses:
     *  - 401: The LAN HTTPS request did not provide a valid device credential.
     *  - 200: The saved position.
     *  - 403: RFC 9457 problem details. 403 means the caller is not a paired device.
     *  - 404: RFC 9457 problem details. 403 means the caller is not a paired device.
     *
     * @param kind
     * @param itemId
     * @return [Progress]
     */
    @GET("me/progress/{kind}/{itemId}")
    suspend fun getProgress(@Path("kind") kind: ProgressKind, @Path("itemId") itemId: kotlin.String): Progress


    /**
    * enum for parameter state
    */
    enum class StateListProgress(val value: kotlin.String) {
        @Json(name = "continue") `continue`("continue"),
        @Json(name = "all") all("all")
    }

    /**
     * GET me/progress
     * List listening positions, most recently updated first
     *
     * Responses:
     *  - 401: The LAN HTTPS request did not provide a valid device credential.
     *  - 200: Positions, with library details for items that are present.
     *  - 400: RFC 9457 problem details. 403 means the caller is not a paired device.
     *  - 403: RFC 9457 problem details. 403 means the caller is not a paired device.
     *
     * @param state continue lists unfinished, visible items for a \&quot;continue listening\&quot; row; all lists everything. (optional, default to State.`continue`)
     * @param limit  (optional, default to 20)
     * @param bookIds Only return positions for these books, with no embedded catalog details. (optional)
     * @return [ProgressList]
     */
    @GET("me/progress")
    suspend fun listProgress(@Query("state") state: StateListProgress? = StateListProgress.`continue`, @Query("limit") limit: kotlin.Int? = 20, @Query("bookIds") bookIds: @JvmSuppressWildcards kotlin.collections.List<kotlin.String>? = null): ProgressList

    /**
     * GET me/recents
     * List recently played items, newest first
     *
     * Responses:
     *  - 401: The LAN HTTPS request did not provide a valid device credential.
     *  - 200: Recently played items, with library details for items that are present.
     *  - 400: RFC 9457 problem details. 403 means the caller is not a paired device.
     *  - 403: RFC 9457 problem details. 403 means the caller is not a paired device.
     *
     * @param limit  (optional, default to 40)
     * @return [RecentList]
     */
    @GET("me/recents")
    suspend fun listRecents(@Query("limit") limit: kotlin.Int? = 40): RecentList

    /**
     * GET me/bookmarks/{bookId}
     * List this profile&#39;s bookmarks for one audiobook or story
     *
     * Responses:
     *  - 200: Saved bookmarks, newest first.
     *  - 401: The LAN HTTPS request did not provide a valid device credential.
     *  - 403: RFC 9457 problem details. 403 means the caller is not a paired device.
     *
     * @param bookId
     * @return [SpokenBookmarkList]
     */
    @GET("me/bookmarks/{bookId}")
    suspend fun listSpokenBookmarks(@Path("bookId") bookId: kotlin.String): SpokenBookmarkList

    /**
     * PUT me/recents/{kind}/{itemId}
     * Record that the profile played a track, album or book
     * The server keeps the latest play of each item, up to 200 items.
     * Responses:
     *  - 401: The LAN HTTPS request did not provide a valid device credential.
     *  - 204: Recorded.
     *  - 403: RFC 9457 problem details. 403 means the caller is not a paired device.
     *  - 404: RFC 9457 problem details. 403 means the caller is not a paired device.
     *
     * @param kind
     * @param itemId
     * @param playedUpdate  (optional)
     * @return [Unit]
     */
    @PUT("me/recents/{kind}/{itemId}")
    suspend fun markPlayed(@Path("kind") kind: FavoriteKind, @Path("itemId") itemId: kotlin.String, @Body playedUpdate: PlayedUpdate? = null)

    /**
     * PUT me/queue
     * Replace this profile&#39;s saved queue for handoff to another device
     *
     * Responses:
     *  - 204: Queue saved.
     *  - 400: RFC 9457 problem details. 403 means the caller is not a paired device.
     *  - 401: The LAN HTTPS request did not provide a valid device credential.
     *  - 403: RFC 9457 problem details. 403 means the caller is not a paired device.
     *  - 404: RFC 9457 problem details. 403 means the caller is not a paired device.
     *
     * @param queueSnapshot
     * @return [Unit]
     */
    @PUT("me/queue")
    suspend fun savePlaybackQueue(@Body queueSnapshot: QueueSnapshot)

    /**
     * PUT me/progress/{kind}/{itemId}
     * Save the position in a track or book
     * Replaces the saved state; omitted optional fields take their defaults, so playing a finished or hidden item again shows it again. The newest updatedAt wins: a save older than the stored one changes nothing and returns the stored state. updatedAt later than the server&#39;s clock counts as now. The item must be in the library, and a book&#39;s trackId must be one of its parts.
     * Responses:
     *  - 401: The LAN HTTPS request did not provide a valid device credential.
     *  - 200: The stored state after the save.
     *  - 400: RFC 9457 problem details. 403 means the caller is not a paired device.
     *  - 403: RFC 9457 problem details. 403 means the caller is not a paired device.
     *  - 404: RFC 9457 problem details. 403 means the caller is not a paired device.
     *
     * @param kind
     * @param itemId
     * @param progressUpdate
     * @return [Progress]
     */
    @PUT("me/progress/{kind}/{itemId}")
    suspend fun saveProgress(@Path("kind") kind: ProgressKind, @Path("itemId") itemId: kotlin.String, @Body progressUpdate: ProgressUpdate): Progress

    /**
     * PUT me/bookmarks/{bookId}/{bookmarkId}
     * Create or replace a bookmark with a client-generated ID
     *
     * Responses:
     *  - 204: Bookmark saved.
     *  - 400: RFC 9457 problem details. 403 means the caller is not a paired device.
     *  - 401: The LAN HTTPS request did not provide a valid device credential.
     *  - 403: RFC 9457 problem details. 403 means the caller is not a paired device.
     *  - 404: RFC 9457 problem details. 403 means the caller is not a paired device.
     *
     * @param bookId
     * @param bookmarkId
     * @param spokenPosition
     * @return [Unit]
     */
    @PUT("me/bookmarks/{bookId}/{bookmarkId}")
    suspend fun saveSpokenBookmark(@Path("bookId") bookId: kotlin.String, @Path("bookmarkId") bookmarkId: kotlin.String, @Body spokenPosition: SpokenPosition)

}
