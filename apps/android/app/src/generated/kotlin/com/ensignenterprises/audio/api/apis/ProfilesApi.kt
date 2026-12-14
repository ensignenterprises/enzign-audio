package com.ensignenterprises.audio.api.apis

import com.ensignenterprises.audio.api.infrastructure.CollectionFormats.*
import retrofit2.http.*
import retrofit2.Response
import okhttp3.RequestBody
import com.squareup.moshi.Json

import com.ensignenterprises.audio.api.models.Me
import com.ensignenterprises.audio.api.models.Problem
import com.ensignenterprises.audio.api.models.Profile
import com.ensignenterprises.audio.api.models.ProfileList
import com.ensignenterprises.audio.api.models.ProfileRename
import com.ensignenterprises.audio.api.models.ProfileRequest

interface ProfilesApi {
    /**
     * POST profiles
     * Create a profile
     * Requires an admin. New profiles are members unless role says admin. Members can browse, play and keep their own data, but cannot pair devices, manage profiles or scan the library.
     * Responses:
     *  - 401: The LAN HTTPS request did not provide a valid device credential.
     *  - 201: The new profile.
     *  - 400: RFC 9457 problem details.
     *  - 403: RFC 9457 problem details.
     *  - 409: RFC 9457 problem details.
     *
     * @param profileRequest
     * @return [Profile]
     */
    @POST("profiles")
    suspend fun createProfile(@Body profileRequest: ProfileRequest): Profile

    /**
     * DELETE profiles/{profileId}
     * Delete a profile and everything it owns
     * Requires an admin. Revokes the profile&#39;s devices and deletes its data. The last admin cannot be deleted, and a device cannot delete its own profile.
     * Responses:
     *  - 401: The LAN HTTPS request did not provide a valid device credential.
     *  - 204: The profile was deleted.
     *  - 403: RFC 9457 problem details.
     *  - 404: RFC 9457 problem details.
     *  - 409: RFC 9457 problem details.
     *
     * @param profileId
     * @return [Unit]
     */
    @DELETE("profiles/{profileId}")
    suspend fun deleteProfile(@Path("profileId") profileId: kotlin.String)

    /**
     * GET me
     * The calling device and its profile
     * Apps show which profile they are paired as. The admin socket acts for no profile and gets 404.
     * Responses:
     *  - 401: The LAN HTTPS request did not provide a valid device credential.
     *  - 200: The caller's device and profile.
     *  - 404: RFC 9457 problem details.
     *
     * @return [Me]
     */
    @GET("me")
    suspend fun getMe(): Me

    /**
     * GET profiles
     * List household profiles
     * Requires an admin. Profiles are ordered by display name.
     * Responses:
     *  - 401: The LAN HTTPS request did not provide a valid device credential.
     *  - 200: All profiles.
     *  - 403: RFC 9457 problem details.
     *
     * @return [ProfileList]
     */
    @GET("profiles")
    suspend fun listProfiles(): ProfileList

    /**
     * PATCH profiles/{profileId}
     * Rename a profile
     * Requires an admin.
     * Responses:
     *  - 401: The LAN HTTPS request did not provide a valid device credential.
     *  - 200: The renamed profile.
     *  - 400: RFC 9457 problem details.
     *  - 403: RFC 9457 problem details.
     *  - 404: RFC 9457 problem details.
     *  - 409: RFC 9457 problem details.
     *
     * @param profileId
     * @param profileRename
     * @return [Profile]
     */
    @PATCH("profiles/{profileId}")
    suspend fun renameProfile(@Path("profileId") profileId: kotlin.String, @Body profileRename: ProfileRename): Profile

}
