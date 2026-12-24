package com.ensignenterprises.audio.downloads

internal enum class SavedKind { ALBUM, BOOK, PLAYLIST }

/** MISSING is a track the server no longer has; the rest of its collection still plays. */
internal enum class SavedState { WAITING, DONE, MISSING }

/** An album, story or playlist kept on this device, with its track IDs in order. */
internal data class SavedCollection(
    val kind: SavedKind,
    val id: String,
    val title: String,
    val artist: String?,
    val tracks: List<String>,
    /** The covers that show it, such as album/ID. */
    val covers: List<String> = emptyList(),
) {
    /** Names it the way the library's pages do, such as album/ID. */
    val key get() = kind.name.lowercase() + "/" + id
}

/** One audio file. [path] is the server-relative URL this device's player asks for. */
internal data class SavedTrack(
    val id: String,
    val title: String,
    val path: String,
    val state: SavedState = SavedState.WAITING,
    val bytes: Long = 0,
    val type: String = "",
    val tag: String = "",
)

/** Everything one pairing keeps for listening without a connection. */
internal data class SavedLibrary(
    val collections: List<SavedCollection> = emptyList(),
    val tracks: Map<String, SavedTrack> = emptyMap(),
    val mobileData: Boolean = false,
) {
    val bytes get() = tracks.values.sumOf { it.bytes }

    /** The server's answers that these collections need without a connection. */
    val answers: Set<String>
        get() =
            collections.flatMapTo(HashSet()) { collection ->
                collection.covers.map(::coverPath) + listOfNotNull(detailPath(collection.key))
            }

    fun collection(key: String) = collections.find { it.key == key }

    fun nextWaiting(skipped: Set<String>): SavedTrack? =
        collections.firstNotNullOfOrNull { collection ->
            collection.tracks.firstNotNullOfOrNull { id ->
                tracks[id]?.takeIf { it.state == SavedState.WAITING && id !in skipped }
            }
        }

    /** Adds [collection] or replaces an older version of it, keeping files that are still wanted. */
    fun with(
        collection: SavedCollection,
        wanted: List<SavedTrack>,
    ): SavedLibrary {
        val known = collections.any { it.key == collection.key }
        val replaced = collections.map { if (it.key == collection.key) collection else it }
        val listed = if (known) replaced else collections + collection
        // The server lists a missing track again, as after its drive came back, so it is worth another try.
        val added = wanted.associateBy { it.id }.filterValues { !has(it) }
        return copy(collections = listed, tracks = tracks + added).pruned()
    }

    fun without(key: String): SavedLibrary = copy(collections = collections.filter { it.key != key }).pruned()

    /** Records what happened to a track, unless it was removed meanwhile. */
    fun with(track: SavedTrack): SavedLibrary {
        val wanted = track.id in tracks
        return if (wanted) copy(tracks = tracks + (track.id to track)) else this
    }

    private fun has(track: SavedTrack): Boolean {
        val known = tracks[track.id]
        return known != null && known.path == track.path && known.state != SavedState.MISSING
    }

    private fun pruned(): SavedLibrary {
        val wanted = collections.flatMapTo(HashSet()) { it.tracks }
        return copy(tracks = tracks.filterKeys { it in wanted })
    }
}
