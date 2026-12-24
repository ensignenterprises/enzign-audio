package com.ensignenterprises.audio.api.apis

import com.ensignenterprises.audio.api.infrastructure.CollectionFormats.*
import retrofit2.http.*
import retrofit2.Response
import okhttp3.RequestBody
import com.squareup.moshi.Json

import com.ensignenterprises.audio.api.models.Health
import com.ensignenterprises.audio.api.models.InstallServerUpdateRequest
import com.ensignenterprises.audio.api.models.Problem
import com.ensignenterprises.audio.api.models.ServerUpdate
import com.ensignenterprises.audio.api.models.SystemInfo

interface SystemApi {
    /**
     * POST system/update/check
     * Look for a new version now
     * For admins. Returns at once; poll getServerUpdate for the result.
     * Responses:
     *  - 401: The LAN HTTPS request did not provide a valid device credential.
     *  - 202: The check started, or something else is already running.
     *  - 403: The update request was refused.
     *
     * @return [ServerUpdate]
     */
    @POST("system/update/check")
    suspend fun checkServerUpdate(): ServerUpdate

    /**
     * GET system/health
     * Server health
     * Checks that the server is running and can read its database.
     * Responses:
     *  - 401: The LAN HTTPS request did not provide a valid device credential.
     *  - 200: The server is running and the database is reachable.
     *  - 503: The server cannot read its database.
     *
     * @return [Health]
     */
    @GET("system/health")
    suspend fun getHealth(): Health

    /**
     * GET system/update
     * Whether the server can update itself, and to what
     * For admins. Looks for a new version in the background if the last look was more than six hours ago. Poll while state is checking or installing. While an update installs, the server stops answering for a moment and then reports how it went in last.
     * Responses:
     *  - 401: The LAN HTTPS request did not provide a valid device credential.
     *  - 200: What the updater knows and is doing.
     *  - 403: The update request was refused.
     *
     * @return [ServerUpdate]
     */
    @GET("system/update")
    suspend fun getServerUpdate(): ServerUpdate

    /**
     * GET system/info
     * Server version and capabilities
     * Apps call this after connecting to decide what they can use and to tell the user when the server needs an update.
     * Responses:
     *  - 401: The LAN HTTPS request did not provide a valid device credential.
     *  - 200: Server build, supported API versions and capabilities.
     *
     * @return [SystemInfo]
     */
    @GET("system/info")
    suspend fun getSystemInfo(): SystemInfo

    /**
     * POST system/update
     * Install the version on offer
     * For admins. The server backs up its database, restarts on the new version, and goes back to the old one if that fails.
     * Responses:
     *  - 401: The LAN HTTPS request did not provide a valid device credential.
     *  - 202: The update started.
     *  - 400: The update request was refused.
     *  - 403: The update request was refused.
     *  - 409: The update request was refused.
     *
     * @param installServerUpdateRequest
     * @return [ServerUpdate]
     */
    @POST("system/update")
    suspend fun installServerUpdate(@Body installServerUpdateRequest: InstallServerUpdateRequest): ServerUpdate

}
