package com.ensignenterprises.audio.downloads

import com.ensignenterprises.audio.api.apis.LibraryApi
import com.ensignenterprises.audio.api.apis.PlaylistsApi
import com.ensignenterprises.audio.api.infrastructure.Serializer
import com.ensignenterprises.audio.api.models.LibraryAlbumDetail
import com.ensignenterprises.audio.api.models.LibraryBookDetail
import com.ensignenterprises.audio.api.models.LibraryTrack
import com.ensignenterprises.audio.api.models.PlaylistDetail
import com.ensignenterprises.audio.library.loadLibrary
import com.ensignenterprises.audio.playback.artworkKey
import okhttp3.Call

/** What the server says is in a collection, with the answer itself to show it later without a connection. */
internal class CollectionDetail(
    val title: String,
    val artist: String?,
    val tracks: List<LibraryTrack>,
    val covers: List<String>,
    val json: ByteArray,
)

/** Where downloads come from: one paired server's library. */
internal class DownloadSource(
    private val library: LibraryApi,
    private val playlists: PlaylistsApi,
    val calls: Call.Factory,
    /** Whether the server answers at all, to tell a bad file from a lost connection. */
    val isUp: suspend () -> Boolean,
) {
    /** Null when the server can't be reached or doesn't have it. */
    suspend fun detail(
        kind: SavedKind,
        id: String,
    ): CollectionDetail? =
        loadLibrary {
            when (kind) {
                SavedKind.ALBUM -> album(library.getLibraryAlbum(id))
                SavedKind.BOOK -> book(library.getLibraryBook(id))
                SavedKind.PLAYLIST -> playlist(playlists.getPlaylist(id))
            }
        }

    suspend fun cover(item: String): ByteArray? =
        loadLibrary {
            library.getLibraryCover(item.substringBefore('/'), item.substringAfter('/')).use { it.bytes() }
        }

    private fun album(detail: LibraryAlbumDetail) =
        CollectionDetail(
            detail.album.title,
            detail.album.artist,
            detail.tracks,
            listOf("album/" + detail.album.id),
            json(detail, LibraryAlbumDetail::class.java),
        )

    private fun book(detail: LibraryBookDetail) =
        CollectionDetail(
            detail.book.title,
            detail.book.author ?: detail.book.artist,
            detail.parts,
            listOf("book/" + detail.book.id),
            json(detail, LibraryBookDetail::class.java),
        )

    private fun playlist(detail: PlaylistDetail): CollectionDetail {
        val tracks = detail.items.mapNotNull { it.track }
        val covers = tracks.map { artworkKey(it.id, it.albumId, it.bookId) }.distinct()
        return CollectionDetail(detail.playlist.name, null, tracks, covers, json(detail, PlaylistDetail::class.java))
    }

    private fun <T> json(
        value: T,
        type: Class<T>,
    ): ByteArray =
        Serializer.moshi
            .adapter(type)
            .toJson(value)
            .toByteArray()
}
