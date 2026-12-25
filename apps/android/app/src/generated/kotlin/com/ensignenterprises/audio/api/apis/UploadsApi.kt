package com.ensignenterprises.audio.api.apis

import com.ensignenterprises.audio.api.infrastructure.CollectionFormats.*
import retrofit2.http.*
import retrofit2.Response
import okhttp3.RequestBody
import com.squareup.moshi.Json

import com.ensignenterprises.audio.api.models.Problem
import com.ensignenterprises.audio.api.models.Upload
import com.ensignenterprises.audio.api.models.UploadPolicy
import com.ensignenterprises.audio.api.models.UploadRequest

import okhttp3.MultipartBody

interface UploadsApi {
    /**
     * PATCH uploads/{uploadId}
     * Send the next chunk
     * Appends the body at Upload-Offset, which must equal the upload&#39;s current offset. A chunk is at most UploadPolicy.chunkBytes. After a failed or interrupted request, read the offset with getUpload and resend from there.
     * Responses:
     *  - 401: The LAN HTTPS request did not provide a valid device credential.
     *  - 200: The chunk was stored.
     *  - 400: RFC 9457 problem details.
     *  - 403: RFC 9457 problem details.
     *  - 404: RFC 9457 problem details.
     *  - 409: RFC 9457 problem details.
     *
     * @param uploadOffset
     * @param uploadId
     * @param body
     * @return [Upload]
     */
    @PATCH("uploads/{uploadId}")
    suspend fun appendUpload(@Header("Upload-Offset") uploadOffset: kotlin.Long, @Path("uploadId") uploadId: kotlin.String, @Body body: RequestBody): Upload

    /**
     * DELETE uploads/{uploadId}
     * Cancel an upload and discard its bytes
     *
     * Responses:
     *  - 401: The LAN HTTPS request did not provide a valid device credential.
     *  - 204: The upload was discarded.
     *  - 403: RFC 9457 problem details.
     *  - 404: RFC 9457 problem details.
     *  - 409: RFC 9457 problem details.
     *
     * @param uploadId
     * @return [Unit]
     */
    @DELETE("uploads/{uploadId}")
    suspend fun cancelUpload(@Path("uploadId") uploadId: kotlin.String)

    /**
     * POST uploads/{uploadId}/complete
     * Check the file and add it to the library folder
     * Requires every byte. The server validates the audio with FFprobe, moves the file into place without overwriting anything (a taken name gets a number), and scans only that file. A file that fails the check is discarded with 400. When the library folder already holds the same bytes, the copy is discarded and existing is true. A spoken part in several files counts as the same only in the same folder, because the folder is its book.
     * Responses:
     *  - 401: The LAN HTTPS request did not provide a valid device credential.
     *  - 200: The file is in the library folder.
     *  - 400: RFC 9457 problem details.
     *  - 403: RFC 9457 problem details.
     *  - 404: RFC 9457 problem details.
     *  - 409: RFC 9457 problem details.
     *
     * @param uploadId
     * @return [Upload]
     */
    @POST("uploads/{uploadId}/complete")
    suspend fun completeUpload(@Path("uploadId") uploadId: kotlin.String): Upload

    /**
     * POST uploads
     * Start an upload
     * Reserves an upload of size bytes into a library folder. Send the bytes with appendUpload, then call completeUpload. An upload nobody touches for 24 hours is discarded. Only the profile that started an upload may continue it.
     * Responses:
     *  - 401: The LAN HTTPS request did not provide a valid device credential.
     *  - 201: The upload was started.
     *  - 400: RFC 9457 problem details.
     *  - 403: RFC 9457 problem details.
     *  - 404: RFC 9457 problem details.
     *  - 409: RFC 9457 problem details.
     *
     * @param uploadRequest
     * @return [Upload]
     */
    @POST("uploads")
    suspend fun createUpload(@Body uploadRequest: UploadRequest): Upload

    /**
     * GET uploads/{uploadId}
     * Read an upload&#39;s offset, to resume it
     *
     * Responses:
     *  - 401: The LAN HTTPS request did not provide a valid device credential.
     *  - 200: The upload and how many bytes the server holds.
     *  - 403: RFC 9457 problem details.
     *  - 404: RFC 9457 problem details.
     *
     * @param uploadId
     * @return [Upload]
     */
    @GET("uploads/{uploadId}")
    suspend fun getUpload(@Path("uploadId") uploadId: kotlin.String): Upload

    /**
     * GET uploads/policy
     * Say whether this device may upload, and where
     * Any paired device may ask. allowed is true for admins, and for members when the server runs with -member-uploads. Folders are listed only when allowed is true.
     * Responses:
     *  - 401: The LAN HTTPS request did not provide a valid device credential.
     *  - 200: Upload limits and the library folders that take uploads.
     *  - 403: RFC 9457 problem details.
     *
     * @return [UploadPolicy]
     */
    @GET("uploads/policy")
    suspend fun getUploadPolicy(): UploadPolicy

}
