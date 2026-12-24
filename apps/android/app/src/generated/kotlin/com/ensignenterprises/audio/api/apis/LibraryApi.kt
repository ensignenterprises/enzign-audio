package com.ensignenterprises.audio.api.apis

import com.ensignenterprises.audio.api.infrastructure.CollectionFormats.*
import retrofit2.http.*
import retrofit2.Response
import okhttp3.RequestBody
import okhttp3.ResponseBody
import com.squareup.moshi.Json

import com.ensignenterprises.audio.api.models.CleanVoice
import com.ensignenterprises.audio.api.models.CleanVoiceRequest
import com.ensignenterprises.audio.api.models.LibraryAlbumDetail
import com.ensignenterprises.audio.api.models.LibraryAlbumPage
import com.ensignenterprises.audio.api.models.LibraryArtistPage
import com.ensignenterprises.audio.api.models.LibraryArtistTracksPage
import com.ensignenterprises.audio.api.models.LibraryBookDetail
import com.ensignenterprises.audio.api.models.LibraryBookPage
import com.ensignenterprises.audio.api.models.LibraryMusicPage
import com.ensignenterprises.audio.api.models.LibraryPlacement
import com.ensignenterprises.audio.api.models.LibraryPlacementRequest
import com.ensignenterprises.audio.api.models.LibraryRoot
import com.ensignenterprises.audio.api.models.LibraryRootList
import com.ensignenterprises.audio.api.models.LibraryRootRequest
import com.ensignenterprises.audio.api.models.LibraryScan
import com.ensignenterprises.audio.api.models.LibrarySearchPage
import com.ensignenterprises.audio.api.models.LibraryStoryFolderDetail
import com.ensignenterprises.audio.api.models.Problem
import com.ensignenterprises.audio.api.models.ServerFolderList
import com.ensignenterprises.audio.api.models.TrackWaveform

interface LibraryApi {
    /**
     * POST library/roots
     * Add a library folder
     * Requires an admin. The path must be a readable folder inside one of the folder browser&#39;s starting places, and must not contain or sit inside another library folder. The server stores the resolved path and starts a scan.
     * Responses:
     *  - 401: The LAN HTTPS request did not provide a valid device credential.
     *  - 201: The folder was added.
     *  - 400: RFC 9457 problem details.
     *  - 403: RFC 9457 problem details.
     *  - 404: RFC 9457 problem details.
     *  - 409: RFC 9457 problem details.
     *
     * @param libraryRootRequest
     * @return [LibraryRoot]
     */
    @POST("library/roots")
    suspend fun addLibraryRoot(@Body libraryRootRequest: LibraryRootRequest): LibraryRoot

    /**
     * GET library/folders
     * Browse folders on the server
     * Requires an admin. Without path, lists the starting places: the server user&#39;s home folder, the system&#39;s drive and mount folders that exist, and the folder holding each start-up library folder. With path, lists the visible subfolders of that folder. Only folder names are returned, never files. Paths outside the starting places after resolving symbolic links, or through a hidden folder, return 404.
     * Responses:
     *  - 401: The LAN HTTPS request did not provide a valid device credential.
     *  - 200: Subfolders, or the starting places.
     *  - 400: RFC 9457 problem details.
     *  - 403: RFC 9457 problem details.
     *  - 404: RFC 9457 problem details.
     *
     * @param path Absolute folder path on the server, as returned by this operation. (optional)
     * @return [ServerFolderList]
     */
    @GET("library/folders")
    suspend fun browseServerFolders(@Query("path") path: kotlin.String? = null): ServerFolderList

    /**
     * DELETE library/tracks/{trackId}
     * Delete an imported file from the library inside an app
     * Deletes the audio file and its catalog entry. Only the library an app keeps on its own device allows this (ADR 0020). A server always answers 403, so an app can&#39;t delete files on it.
     * Responses:
     *  - 204: The file is deleted.
     *  - 401: The LAN HTTPS request did not provide a valid device credential.
     *  - 403: RFC 9457 problem details.
     *  - 404: RFC 9457 problem details.
     *
     * @param trackId
     * @return [Unit]
     */
    @DELETE("library/tracks/{trackId}")
    suspend fun deleteLibraryTrack(@Path("trackId") trackId: kotlin.String)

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
    * enum for parameter kind
    */
    enum class KindGetLibraryCover(val value: kotlin.String) {
        @Json(name = "album") album("album"),
        @Json(name = "book") book("book"),
        @Json(name = "track") track("track")
    }

    /**
     * GET library/covers/{kind}/{itemId}
     * Load local album, audiobook or track artwork
     * Clients may keep a cover for as long as Cache-Control allows, then ask again with If-None-Match. Older servers send neither header.
     * Responses:
     *  - 200: A JPEG thumbnail up to 768 pixels on the longest edge, with metadata removed.
     *  - 304: The client's thumbnail is current.
     *  - 400: RFC 9457 problem details.
     *  - 401: The LAN HTTPS request did not provide a valid device credential.
     *  - 404: RFC 9457 problem details.
     *  - 500: RFC 9457 problem details.
     *
     * @param kind
     * @param itemId
     * @param size Pixels needed on the longest edge. The server sends the smallest thumbnail it prepares that is at least this large, or the largest one. Omit for the largest.  (optional)
     * @param ifNoneMatch ETags of the thumbnails the client already has. (optional)
     * @return [ResponseBody]
     */
    @GET("library/covers/{kind}/{itemId}")
    suspend fun getLibraryCover(@Path("kind") kind: kotlin.String, @Path("itemId") itemId: kotlin.String, @Query("size") size: kotlin.Int? = null, @Header("If-None-Match") ifNoneMatch: kotlin.String? = null): ResponseBody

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
     * GET library/story-folders/{rootId}
     * Get the stories directly in a folder, in playback order
     *
     * Responses:
     *  - 401: The LAN HTTPS request did not provide a valid device credential.
     *  - 200: The folder and its separate books, including each book's playable files.
     *  - 404: RFC 9457 problem details.
     *  - 500: RFC 9457 problem details.
     *
     * @param rootId
     * @param folder Relative folder path from a book summary.
     * @return [LibraryStoryFolderDetail]
     */
    @GET("library/story-folders/{rootId}")
    suspend fun getLibraryStoryFolder(@Path("rootId") rootId: kotlin.String, @Query("folder") folder: kotlin.String): LibraryStoryFolderDetail

    /**
     * GET library/tracks/{trackId}/waveform
     * Read the audio levels of one minute of a library track
     * Request a whole-minute boundary. The window includes two seconds of overlap on each side where available. No samples are returned past the end of the track. Only cataloged files are decoded.
     * Responses:
     *  - 200: RMS levels from the verified source.
     *  - 400: RFC 9457 problem details.
     *  - 401: The LAN HTTPS request did not provide a valid device credential.
     *  - 404: RFC 9457 problem details.
     *  - 409: RFC 9457 problem details.
     *  - 503: RFC 9457 problem details.
     *
     * @param trackId
     * @param startMs
     * @return [TrackWaveform]
     */
    @GET("library/tracks/{trackId}/waveform")
    suspend fun getTrackWaveform(@Path("trackId") trackId: kotlin.String, @Query("startMs") startMs: kotlin.Long): TrackWaveform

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
     * GET library/artists/{artistId}/tracks
     * List tracks credited to a music artist on the track or album
     *
     * Responses:
     *  - 401: The LAN HTTPS request did not provide a valid device credential.
     *  - 200: The artist and one page of matching tracks.
     *  - 400: RFC 9457 problem details.
     *  - 404: RFC 9457 problem details.
     *  - 500: RFC 9457 problem details.
     *
     * @param artistId
     * @param limit  (optional, default to 50)
     * @param offset  (optional, default to 0)
     * @param q Filter titles and credits by indexed word prefixes. (optional)
     * @return [LibraryArtistTracksPage]
     */
    @GET("library/artists/{artistId}/tracks")
    suspend fun listLibraryArtistTracks(@Path("artistId") artistId: kotlin.String, @Query("limit") limit: kotlin.Int? = 50, @Query("offset") offset: kotlin.Int? = 0, @Query("q") q: kotlin.String? = null): LibraryArtistTracksPage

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
     * List audiobooks and stories by date, oldest first, then undated titles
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
    * enum for parameter kind
    */
    enum class KindListLibraryMusic(val value: kotlin.String) {
        @Json(name = "music") music("music"),
        @Json(name = "spoken") spoken("spoken")
    }

    /**
     * GET library/music
     * List indexed audio with folder names in stable track ID order
     *
     * Responses:
     *  - 401: The LAN HTTPS request did not provide a valid device credential.
     *  - 200: A page of audio of the selected kind.
     *  - 400: RFC 9457 problem details.
     *  - 500: RFC 9457 problem details.
     *
     * @param limit  (optional, default to 50)
     * @param after Resume after this track ID. (optional)
     * @param kind Select music or spoken audio. (optional, default to Kind.music)
     * @param bulk For loading the whole list in few requests. The server ignores limit and sends up to 1,000 items, or fewer if they have many chapters. Follow nextAfter until it is absent. Older servers ignore this and use limit.  (optional, default to false)
     * @return [LibraryMusicPage]
     */
    @GET("library/music")
    suspend fun listLibraryMusic(@Query("limit") limit: kotlin.Int? = 50, @Query("after") after: kotlin.String? = null, @Query("kind") kind: KindListLibraryMusic? = KindListLibraryMusic.music, @Query("bulk") bulk: kotlin.Boolean? = false): LibraryMusicPage

    /**
     * GET library/roots
     * List library folders
     * Requires an admin. Lists folders from the server&#39;s start-up settings (managed, read-only here) followed by folders added from an app. setupNeeded is true when no folder is configured.
     * Responses:
     *  - 401: The LAN HTTPS request did not provide a valid device credential.
     *  - 200: Library folders on the server.
     *  - 403: RFC 9457 problem details.
     *
     * @return [LibraryRootList]
     */
    @GET("library/roots")
    suspend fun listLibraryRoots(): LibraryRootList


    /**
    * enum for parameter kind
    */
    enum class KindMoveLibraryItem(val value: kotlin.String) {
        @Json(name = "album") album("album"),
        @Json(name = "book") book("book"),
        @Json(name = "track") track("track")
    }

    /**
     * PUT library/placements/{kind}/{itemId}
     * Move a track, album or story between music and stories (admin only)
     * Only the catalog changes. Files stay where they are, track IDs stay the same and later scans keep the choice. A single track becomes its own story, and an album becomes one story with its tracks as parts, or one for each library folder that holds some of them. Moving an item to where it already is changes nothing.
     * Responses:
     *  - 200: The item is there now.
     *  - 400: RFC 9457 problem details.
     *  - 401: The LAN HTTPS request did not provide a valid device credential.
     *  - 403: RFC 9457 problem details.
     *  - 404: RFC 9457 problem details.
     *  - 500: RFC 9457 problem details.
     *
     * @param kind
     * @param itemId
     * @param libraryPlacementRequest
     * @return [LibraryPlacement]
     */
    @PUT("library/placements/{kind}/{itemId}")
    suspend fun moveLibraryItem(@Path("kind") kind: kotlin.String, @Path("itemId") itemId: kotlin.String, @Body libraryPlacementRequest: LibraryPlacementRequest): LibraryPlacement

    /**
     * POST media/tracks/{trackId}/voice
     * Clean a speech recording around a listening position
     * Starts cleaning at the position and waits up to ten seconds for enough audio to play from there. Ask again while ready is false. The server then continues through the rest of the recording and keeps the result. Play it with voice&#x3D;clean on the track&#39;s media URL. Needs the voice-cleanup capability.
     * Responses:
     *  - 200: Whether playback can start at the position.
     *  - 400: RFC 9457 problem details.
     *  - 401: The LAN HTTPS request did not provide a valid device credential.
     *  - 404: RFC 9457 problem details.
     *  - 409: RFC 9457 problem details.
     *  - 503: RFC 9457 problem details.
     *
     * @param trackId
     * @param cleanVoiceRequest
     * @return [CleanVoice]
     */
    @POST("media/tracks/{trackId}/voice")
    suspend fun prepareCleanVoice(@Path("trackId") trackId: kotlin.String, @Body cleanVoiceRequest: CleanVoiceRequest): CleanVoice


    /**
    * enum for parameter quality
    */
    enum class QualityPrewarmTrack(val value: kotlin.String) {
        @Json(name = "high") high("high")
    }

    /**
     * POST library/prewarm/{trackId}
     * Request an AAC copy of the next track
     * Best effort. The server may skip the request when disabled, already cached, busy or unsupported. Play normally even if preparation fails. Without quality, this prepares only ALAC and WMA tracks, for clients that can&#39;t play them.
     * Responses:
     *  - 202: Request received. No completion guarantee.
     *  - 401: The LAN HTTPS request did not provide a valid device credential.
     *
     * @param trackId
     * @param quality Prepare the copy that quality&#x3D;high gets from the media operation.  (optional)
     * @return [Unit]
     */
    @POST("library/prewarm/{trackId}")
    suspend fun prewarmTrack(@Path("trackId") trackId: kotlin.String, @Query("quality") quality: QualityPrewarmTrack? = null)

    /**
     * DELETE library/roots/{rootId}
     * Remove a library folder
     * Requires an admin. Removes a folder added from an app and its catalog entries. Files on disk are untouched. Managed folders return 409.
     * Responses:
     *  - 401: The LAN HTTPS request did not provide a valid device credential.
     *  - 204: The folder was removed.
     *  - 403: RFC 9457 problem details.
     *  - 404: RFC 9457 problem details.
     *  - 409: RFC 9457 problem details.
     *
     * @param rootId
     * @return [Unit]
     */
    @DELETE("library/roots/{rootId}")
    suspend fun removeLibraryRoot(@Path("rootId") rootId: kotlin.String)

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
