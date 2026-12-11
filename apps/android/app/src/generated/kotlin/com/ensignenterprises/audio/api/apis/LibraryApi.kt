package com.ensignenterprises.audio.api.apis

import com.ensignenterprises.audio.api.infrastructure.CollectionFormats.*
import retrofit2.http.*
import retrofit2.Response
import okhttp3.RequestBody
import com.squareup.moshi.Json

import com.ensignenterprises.audio.api.models.LibraryAlbumDetail
import com.ensignenterprises.audio.api.models.LibraryAlbumPage
import com.ensignenterprises.audio.api.models.LibraryArtistPage
import com.ensignenterprises.audio.api.models.LibraryBookDetail
import com.ensignenterprises.audio.api.models.LibraryBookPage
import com.ensignenterprises.audio.api.models.LibraryScan
import com.ensignenterprises.audio.api.models.LibrarySearchPage
import com.ensignenterprises.audio.api.models.Problem

interface LibraryApi {
    /**
     * GET library/albums/{albumId}
     * Get an album and its tracks in disc and track order
     *
     * Responses:
     *  - 401: The LAN HTTPS request did not provide a valid device credential.
     *  - 200: An album with its tracks and their embedded chapters.
     *  - 404: RFC 9457 problem details.
     *  - 500: RFC 9457 problem details.
     *
     * @param albumId
     * @return [LibraryAlbumDetail]
     */
    @GET("library/albums/{albumId}")
    suspend fun getLibraryAlbum(@Path("albumId") albumId: kotlin.String): LibraryAlbumDetail

    /**
     * GET library/books/{bookId}
     * Get a book and its ordered parts
     *
     * Responses:
     *  - 401: The LAN HTTPS request did not provide a valid device credential.
     *  - 200: A book with its parts and their embedded chapters. Chapter times are relative to each part.
     *  - 404: RFC 9457 problem details.
     *  - 500: RFC 9457 problem details.
     *
     * @param bookId
     * @return [LibraryBookDetail]
     */
    @GET("library/books/{bookId}")
    suspend fun getLibraryBook(@Path("bookId") bookId: kotlin.String): LibraryBookDetail

    /**
     * GET library/scans/{scanId}
     * Get a recent library scan&#39;s status
     *
     * Responses:
     *  - 401: The LAN HTTPS request did not provide a valid device credential.
     *  - 200: Scan progress. Recent scans are retained until the server restarts.
     *  - 404: RFC 9457 problem details.
     *
     * @param scanId
     * @return [LibraryScan]
     */
    @GET("library/scans/{scanId}")
    suspend fun getLibraryScan(@Path("scanId") scanId: kotlin.String): LibraryScan

    /**
     * GET library/albums
     * List albums in title order
     *
     * Responses:
     *  - 401: The LAN HTTPS request did not provide a valid device credential.
     *  - 200: A page of albums.
     *  - 400: RFC 9457 problem details.
     *  - 500: RFC 9457 problem details.
     *
     * @param limit  (optional, default to 50)
     * @param offset  (optional, default to 0)
     * @return [LibraryAlbumPage]
     */
    @GET("library/albums")
    suspend fun listLibraryAlbums(@Query("limit") limit: kotlin.Int? = 50, @Query("offset") offset: kotlin.Int? = 0): LibraryAlbumPage

    /**
     * GET library/artists
     * List music artists in name order
     *
     * Responses:
     *  - 401: The LAN HTTPS request did not provide a valid device credential.
     *  - 200: A page of artists credited on albums or tracks.
     *  - 400: RFC 9457 problem details.
     *  - 500: RFC 9457 problem details.
     *
     * @param limit  (optional, default to 50)
     * @param offset  (optional, default to 0)
     * @return [LibraryArtistPage]
     */
    @GET("library/artists")
    suspend fun listLibraryArtists(@Query("limit") limit: kotlin.Int? = 50, @Query("offset") offset: kotlin.Int? = 0): LibraryArtistPage

    /**
     * GET library/books
     * List audiobooks and stories in title order
     *
     * Responses:
     *  - 401: The LAN HTTPS request did not provide a valid device credential.
     *  - 200: A page of books.
     *  - 400: RFC 9457 problem details.
     *  - 500: RFC 9457 problem details.
     *
     * @param limit  (optional, default to 50)
     * @param offset  (optional, default to 0)
     * @return [LibraryBookPage]
     */
    @GET("library/books")
    suspend fun listLibraryBooks(@Query("limit") limit: kotlin.Int? = 50, @Query("offset") offset: kotlin.Int? = 0): LibraryBookPage

    /**
     * GET library/search
     * Search tracks and book parts by title, artist or collection
     * Every word is matched as a case-insensitive prefix. Results are sorted by relevance, then title.
     * Responses:
     *  - 401: The LAN HTTPS request did not provide a valid device credential.
     *  - 200: A page of matching audio files with their album or book IDs.
     *  - 400: RFC 9457 problem details.
     *  - 500: RFC 9457 problem details.
     *
     * @param q
     * @param limit  (optional, default to 50)
     * @param offset  (optional, default to 0)
     * @return [LibrarySearchPage]
     */
    @GET("library/search")
    suspend fun searchLibrary(@Query("q") q: kotlin.String, @Query("limit") limit: kotlin.Int? = 50, @Query("offset") offset: kotlin.Int? = 0): LibrarySearchPage

    /**
     * POST library/scans
     * Start a library scan
     * Returns the active scan if one is already running. Paired devices need an admin profile.
     * Responses:
     *  - 401: The LAN HTTPS request did not provide a valid device credential.
     *  - 202: The scan was accepted or is already running.
     *  - 400: RFC 9457 problem details.
     *  - 403: RFC 9457 problem details.
     *  - 503: RFC 9457 problem details.
     *
     * @param full Re-probe all audio files when starting a new scan. (optional, default to false)
     * @param acceptLargeRemovals Allow pruning a successfully scanned root even if the walk finds fewer audio candidates than half its previously cataloged tracks. (optional, default to false)
     * @return [LibraryScan]
     */
    @POST("library/scans")
    suspend fun startLibraryScan(@Query("full") full: kotlin.Boolean? = false, @Query("acceptLargeRemovals") acceptLargeRemovals: kotlin.Boolean? = false): LibraryScan

}
