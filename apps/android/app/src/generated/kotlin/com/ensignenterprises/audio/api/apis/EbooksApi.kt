package com.ensignenterprises.audio.api.apis

import com.ensignenterprises.audio.api.infrastructure.CollectionFormats.*
import retrofit2.http.*
import retrofit2.Response
import okhttp3.RequestBody
import okhttp3.ResponseBody
import com.squareup.moshi.Json

import com.ensignenterprises.audio.api.models.EbookPage
import com.ensignenterprises.audio.api.models.Problem

interface EbooksApi {
    /**
     * GET ebooks/{ebookId}/content
     * Download a shared ebook by its opaque version ID
     *
     * Responses:
     *  - 200: Original file bytes for the native reader.
     *  - 401: The LAN HTTPS request did not provide a valid device credential.
     *  - 404: RFC 9457 problem details.
     *  - 503: RFC 9457 problem details.
     *
     * @param ebookId
     * @return [ResponseBody]
     */
    @GET("ebooks/{ebookId}/content")
    @Streaming
    suspend fun getEbookContent(@Path("ebookId") ebookId: kotlin.String): ResponseBody

    /**
     * GET ebooks
     * Browse shared TXT, EPUB and PDF files by title
     * Lists regular files directly inside the configured ebook folder. The title comes from the filename without its extension. A disabled shelf returns an empty page. Refresh the list if the folder changes.
     * Responses:
     *  - 200: One page of books.
     *  - 400: RFC 9457 problem details.
     *  - 401: The LAN HTTPS request did not provide a valid device credential.
     *  - 503: RFC 9457 problem details.
     *
     * @param offset  (optional, default to 0)
     * @param limit  (optional, default to 50)
     * @return [EbookPage]
     */
    @GET("ebooks")
    suspend fun listEbooks(@Query("offset") offset: kotlin.Int? = 0, @Query("limit") limit: kotlin.Int? = 50): EbookPage

}
