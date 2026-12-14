package com.ensignenterprises.audio.connection

import com.ensignenterprises.audio.api.apis.FavoritesApi
import com.ensignenterprises.audio.api.apis.LibraryApi
import com.ensignenterprises.audio.api.apis.PlaylistsApi
import com.ensignenterprises.audio.api.apis.ProfilesApi
import com.ensignenterprises.audio.api.apis.ProgressApi
import com.ensignenterprises.audio.api.models.LANConnection

internal class DeviceConnection(
    record: LANConnection,
    unauthorized: (DeviceConnection) -> Unit,
) {
    val server = PinnedServer(record.address, record.pin)
    private val credential = record.credential.also { decodeConnectionSecret(it) }
    val libraryKey =
        java.security.MessageDigest
            .getInstance(
                "SHA-256",
            ).digest(credential.toByteArray())
            .joinToString("") { "%02x".format(it) }
    val client by lazy { server.client(credential) { unauthorized(this) } }
    val library: LibraryApi by lazy { server.api(client).createService(LibraryApi::class.java) }
    val favorites: FavoritesApi by lazy { server.api(client).createService(FavoritesApi::class.java) }
    val playlists: PlaylistsApi by lazy { server.api(client).createService(PlaylistsApi::class.java) }
    val progress: ProgressApi by lazy { server.api(client).createService(ProgressApi::class.java) }
    val profiles: ProfilesApi by lazy { server.api(client).createService(ProfilesApi::class.java) }
}
