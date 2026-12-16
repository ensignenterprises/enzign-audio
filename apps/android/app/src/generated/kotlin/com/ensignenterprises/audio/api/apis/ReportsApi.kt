package com.ensignenterprises.audio.api.apis

import com.ensignenterprises.audio.api.infrastructure.CollectionFormats.*
import retrofit2.http.*
import retrofit2.Response
import okhttp3.RequestBody
import com.squareup.moshi.Json

import com.ensignenterprises.audio.api.models.DuplicatePage
import com.ensignenterprises.audio.api.models.Problem

interface ReportsApi {
    /**
     * GET library/duplicates
     * Find possible duplicate library files
     * Admin only. Lists files with matching byte size and duration in group order. A match is a hint for review, not proof of identical audio. The admin receives server paths. No files are modified.
     * Responses:
     *  - 200: One page of candidate files. A group may span pages.
     *  - 400: RFC 9457 problem details.
     *  - 401: The LAN HTTPS request did not provide a valid device credential.
     *  - 403: RFC 9457 problem details.
     *  - 500: RFC 9457 problem details.
     *
     * @param limit  (optional, default to 50)
     * @param offset  (optional, default to 0)
     * @return [DuplicatePage]
     */
    @GET("library/duplicates")
    suspend fun listDuplicateCandidates(@Query("limit") limit: kotlin.Int? = 50, @Query("offset") offset: kotlin.Int? = 0): DuplicatePage

}
