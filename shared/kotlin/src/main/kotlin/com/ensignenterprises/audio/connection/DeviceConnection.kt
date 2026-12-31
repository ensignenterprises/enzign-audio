package com.ensignenterprises.audio.connection

import com.ensignenterprises.audio.api.apis.DevicesApi
import com.ensignenterprises.audio.api.apis.EbooksApi
import com.ensignenterprises.audio.api.apis.FavoritesApi
import com.ensignenterprises.audio.api.apis.LibraryApi
import com.ensignenterprises.audio.api.apis.PlaylistsApi
import com.ensignenterprises.audio.api.apis.ProfilesApi
import com.ensignenterprises.audio.api.apis.ProgressApi
import com.ensignenterprises.audio.api.apis.SystemApi
import com.ensignenterprises.audio.api.apis.UploadsApi
import com.ensignenterprises.audio.downloads.DownloadFolder
import com.ensignenterprises.audio.downloads.DownloadPlace
import com.ensignenterprises.audio.downloads.DownloadSource
import com.ensignenterprises.audio.downloads.DownloadedAnswers
import com.ensignenterprises.audio.downloads.Downloads
import com.ensignenterprises.audio.library.loadLibrary
import com.ensignenterprises.audio.playback.saved.SavedAudio
import com.ensignenterprises.audio.playback.saved.TrackPieces
import com.ensignenterprises.audio.reader.SharedBooks
import com.ensignenterprises.audio.updates.ServerUpdates
import com.ensignenterprises.audio.uploads.Uploads
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import okhttp3.CacheControl
import okhttp3.Dispatcher
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.Response
import java.io.Closeable
import java.io.File
import java.security.MessageDigest
import java.time.Duration

/**
 * A paired server, reached at home or away (ADR 0015). Use [server] for
 * library and media URLs and [client] for every request to them.
 */
internal class DeviceConnection(
    record: PairingRecord,
    tunnels: Tunnels,
    downloadPlace: DownloadPlace? = null,
    cacheFolder: File? = null,
    private val quality: AwayQuality? = null,
    unauthorized: (DeviceConnection) -> Unit,
) : Closeable {
    var record = record
        private set
    val server = PairedOrigin
    private val downloadFolder = downloadPlace?.let { DownloadFolder(it.folder) }
    private val downloaded = downloadFolder?.let(::DownloadedAnswers)
    private val savedAudio = cacheFolder?.let { SavedAudio(File(it, "audio")) { savesData } }
    private val change = cacheFolder?.let { ChangeMark(File(it, "marks/changed")) }
    private val answers = cacheFolder?.let { ResponseCache(ResponseFolder(it), change) }
    private val routes = ServerRoutes(record, tunnels, downloaded, answers, quality) { unauthorized(this) }

    /** Where to save a track that plays. Null for one that is on this device already. */
    fun savedPieces(url: HttpUrl): TrackPieces? = savedAudio?.takeIf { !downloaded(url.toString()) }?.track(url)

    /** Whether the track at a media [url] plays from a download. */
    fun downloaded(url: String) = url.toHttpUrlOrNull()?.let { downloaded?.plays(it) } == true

    /** Whether tracks come as smaller copies now, which the server has to prepare. */
    val savesData get() = quality?.savesData == true && routes.selector.chosen == Route.AWAY

    /** Whether this is the library inside this app rather than a server's. */
    val onDevice = record.onDeviceId != null

    /** Names this pairing's device-local data. Home credentials keep their earlier key. */
    val libraryKey: String =
        // A library added after deleting one must not find the old queue and recents.
        record.onDeviceId?.let { "$ON_DEVICE-$it" } ?: run {
            MessageDigest
                .getInstance("SHA-256")
                .digest((record.lan?.credential ?: checkNotNull(record.remote).deviceKey).toByteArray())
                .joinToString("") { "%02x".format(it) }
        }
    val client get() = routes.client
    val library: LibraryApi by lazy { server.api(client).createService(LibraryApi::class.java) }

    /**
     * Answers from what this device kept, and fails at once for anything else.
     * Null for the library inside this app.
     */
    val savedLibrary: LibraryApi? by lazy {
        answers?.let {
            // Its own dispatcher: saved lists must not queue behind requests to a slow server.
            val builder = client.newBuilder().dispatcher(Dispatcher())
            val local = builder.apply { interceptors().add(0, Interceptor(::onlySaved)) }.build()
            server.api(local).createService(LibraryApi::class.java)
        }
    }
    val ebooks: EbooksApi by lazy { server.api(client).createService(EbooksApi::class.java) }

    /** The shared bookshelf with what this device keeps of it. Null for the library inside this app. */
    val sharedBooks: SharedBooks? =
        cacheFolder?.let {
            SharedBooks({ ebooks }, File(it, "books")) { downloads?.waitsForWifi == true }
        }
    val favorites: FavoritesApi by lazy { server.api(client).createService(FavoritesApi::class.java) }
    val playlists: PlaylistsApi by lazy { server.api(client).createService(PlaylistsApi::class.java) }
    val progress: ProgressApi by lazy { server.api(client).createService(ProgressApi::class.java) }
    val profiles: ProfilesApi by lazy { server.api(client).createService(ProfilesApi::class.java) }

    val system: SystemApi by lazy { server.api(client).createService(SystemApi::class.java) }

    val updates by lazy { ServerUpdates(system) }

    val uploads: UploadsApi by lazy {
        val timeout = Duration.ofMinutes(2)
        val uploadClient =
            client
                .newBuilder()
                .readTimeout(timeout)
                .writeTimeout(timeout)
                .build()
        server.api(uploadClient).createService(UploadsApi::class.java)
    }

    /** Call before loading lists again after this app changed the library. The old ones no longer show. */
    fun libraryChanged() {
        change?.set()
    }

    private val work = lazy { CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate) }

    /** For work that outlives a screen, such as an import while the phone rotates. Ends with the connection. */
    val scope get() = work.value

    /** Files being added to this library. */
    val uploadQueue by lazy { Uploads(uploads, library, scope, onDevice) }

    private val savedDownloads =
        lazy {
            downloadFolder?.let {
                val source = DownloadSource(library, playlists, client) { loadLibrary { system.getHealth() } != null }
                Downloads(it, source, scope, checkNotNull(downloadPlace).rules)
            }
        }

    /** What this device keeps for listening without a connection, or null for the library inside the app. */
    val downloads: Downloads? by savedDownloads

    val devices: DevicesApi by lazy { server.api(client).createService(DevicesApi::class.java) }

    fun markApproved() {
        record = record.copy(pending = null)
    }

    /** The device changed networks, so the next request tries home first. */
    fun networkChanged() {
        routes.networkChanged()
        if (savedDownloads.isInitialized()) downloads?.networkChanged()
    }

    override fun close() {
        if (work.isInitialized()) scope.cancel()
        savedAudio?.close()
        sharedBooks?.close()
        routes.close()
    }
}

private fun onlySaved(chain: Interceptor.Chain): Response =
    chain.proceed(
        chain
            .request()
            .newBuilder()
            .cacheControl(CacheControl.FORCE_CACHE)
            .build(),
    )
