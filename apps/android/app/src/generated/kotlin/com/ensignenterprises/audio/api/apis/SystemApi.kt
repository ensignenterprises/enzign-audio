package com.ensignenterprises.audio.api.apis

import com.ensignenterprises.audio.api.infrastructure.CollectionFormats.*
import retrofit2.http.*
import retrofit2.Response
import okhttp3.RequestBody
import com.squareup.moshi.Json

import com.ensignenterprises.audio.api.models.Health
import com.ensignenterprises.audio.api.models.Problem
import com.ensignenterprises.audio.api.models.SystemInfo

interface SystemApi {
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

}
