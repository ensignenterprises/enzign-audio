package com.ensignenterprises.audio.api.apis

import com.ensignenterprises.audio.api.infrastructure.CollectionFormats.*
import retrofit2.http.*
import retrofit2.Response
import okhttp3.RequestBody
import com.squareup.moshi.Json

import com.ensignenterprises.audio.api.models.FavoriteKind
import com.ensignenterprises.audio.api.models.FavoriteList
import com.ensignenterprises.audio.api.models.Problem

interface FavoritesApi {
    /**
     * PUT me/favorites/{kind}/{itemId}
     * Add a favorite
     * Idempotent. The item must be in the library.
     * Responses:
     *  - 401: The LAN HTTPS request did not provide a valid device credential.
     *  - 204: The item is a favorite.
     *  - 403: RFC 9457 problem details. 403 means the caller is not a paired device.
     *  - 404: RFC 9457 problem details. 403 means the caller is not a paired device.
     *
     * @param kind
     * @param itemId
     * @return [Unit]
     */
    @PUT("me/favorites/{kind}/{itemId}")
    suspend fun addFavorite(@Path("kind") kind: FavoriteKind, @Path("itemId") itemId: kotlin.String)

    /**
     * GET me/favorites
     * List the profile&#39;s favorites, newest first
     * Requires a paired device; the admin socket has no profile. Items missing from the library, for example on an unplugged drive, are listed without details.
     * Responses:
     *  - 401: The LAN HTTPS request did not provide a valid device credential.
     *  - 200: All of the profile's favorites.
     *  - 403: RFC 9457 problem details. 403 means the caller is not a paired device.
     *
     * @return [FavoriteList]
     */
    @GET("me/favorites")
    suspend fun listFavorites(): FavoriteList

    /**
     * DELETE me/favorites/{kind}/{itemId}
     * Remove a favorite
     * Idempotent.
     * Responses:
     *  - 401: The LAN HTTPS request did not provide a valid device credential.
     *  - 204: The item is not a favorite.
     *  - 403: RFC 9457 problem details. 403 means the caller is not a paired device.
     *
     * @param kind
     * @param itemId
     * @return [Unit]
     */
    @DELETE("me/favorites/{kind}/{itemId}")
    suspend fun removeFavorite(@Path("kind") kind: FavoriteKind, @Path("itemId") itemId: kotlin.String)

}
