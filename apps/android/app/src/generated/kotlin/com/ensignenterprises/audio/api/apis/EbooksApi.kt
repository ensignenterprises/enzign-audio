package com.ensignenterprises.audio.api.apis

import com.ensignenterprises.audio.api.infrastructure.CollectionFormats.*
import retrofit2.http.*
import retrofit2.Response
import okhttp3.RequestBody
import okhttp3.ResponseBody
import com.squareup.moshi.Json

import com.ensignenterprises.audio.api.models.Ebook
import com.ensignenterprises.audio.api.models.EbookPage
import com.ensignenterprises.audio.api.models.EbookReading
import com.ensignenterprises.audio.api.models.Problem

import okhttp3.MultipartBody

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
     * GET me/ebooks/{ebookId}
     * Read this profile&#39;s place and highlights, starting at revision zero
     *
     * Responses:
     *  - 200: Current reading state for the selected version.
     *  - 401: The LAN HTTPS request did not provide a valid device credential.
     *  - 403: RFC 9457 problem details. 403 means the caller is not a paired device.
     *  - 404: RFC 9457 problem details. 403 means the caller is not a paired device.
     *
     * @param ebookId
     * @return [EbookReading]
     */
    @GET("me/ebooks/{ebookId}")
    suspend fun getEbookReading(@Path("ebookId") ebookId: kotlin.String): EbookReading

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

    /**
     * PUT me/ebooks/{ebookId}
     * Save this profile&#39;s place and highlights if the revision still matches
     *
     * Responses:
     *  - 200: Saved reading state with the new revision.
     *  - 400: RFC 9457 problem details. 403 means the caller is not a paired device.
     *  - 401: The LAN HTTPS request did not provide a valid device credential.
     *  - 403: RFC 9457 problem details. 403 means the caller is not a paired device.
     *  - 404: RFC 9457 problem details. 403 means the caller is not a paired device.
     *  - 409: RFC 9457 problem details. 403 means the caller is not a paired device.
     *
     * @param ebookId
     * @param ebookReading
     * @return [EbookReading]
     */
    @PUT("me/ebooks/{ebookId}")
    suspend fun saveEbookReading(@Path("ebookId") ebookId: kotlin.String, @Body ebookReading: EbookReading): EbookReading

    /**
     * POST ebooks
     * Add a new book to the shared folder (admin only)
     * Shares the original file with every paired profile. Requires a writable, configured shelf. Accepts at most 32 MiB. Never replaces a file.
     * Responses:
     *  - 201: New shared book.
     *  - 400: RFC 9457 problem details.
     *  - 401: The LAN HTTPS request did not provide a valid device credential.
     *  - 403: RFC 9457 problem details.
     *  - 409: RFC 9457 problem details.
     *  - 413: RFC 9457 problem details.
     *  - 503: RFC 9457 problem details.
     *
     * @param filename
     * @param body
     * @return [Ebook]
     */
    @POST("ebooks")
    suspend fun uploadEbook(@Query("filename") filename: kotlin.String, @Body body: RequestBody): Ebook

}
