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
import com.ensignenterprises.audio.uploads.Uploads
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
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
    unauthorized: (DeviceConnection) -> Unit,
) : Closeable {
    var record = record
        private set
    val server = PairedOrigin
    private val downloadFolder = downloadPlace?.let { DownloadFolder(it.folder) }
    private val answers = cacheFolder?.let { ResponseCache(ResponseFolder(it)) }
    private val routes =
        ServerRoutes(record, tunnels, downloadFolder?.let(::DownloadedAnswers), answers) { unauthorized(this) }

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
    val ebooks: EbooksApi by lazy { server.api(client).createService(EbooksApi::class.java) }
    val favorites: FavoritesApi by lazy { server.api(client).createService(FavoritesApi::class.java) }
    val playlists: PlaylistsApi by lazy { server.api(client).createService(PlaylistsApi::class.java) }
    val progress: ProgressApi by lazy { server.api(client).createService(ProgressApi::class.java) }
    val profiles: ProfilesApi by lazy { server.api(client).createService(ProfilesApi::class.java) }

    val system: SystemApi by lazy { server.api(client).createService(SystemApi::class.java) }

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
        routes.close()
    }
}
