package com.ensignenterprises.audio.playback

import com.ensignenterprises.audio.api.infrastructure.Serializer
import com.ensignenterprises.audio.api.models.LibraryTrack
import com.ensignenterprises.audio.connection.PairedOrigin
import com.ensignenterprises.audio.platform.ShelfPreferences
import com.squareup.moshi.Types

internal enum class QueueKind(
    val storageKey: String,
) {
    MUSIC("music"),
    SPOKEN("spoken"),
    ;

    val other get() = if (this == MUSIC) SPOKEN else MUSIC
}

internal val PlaybackItem.queueKind get() = if (bookId == null) QueueKind.MUSIC else QueueKind.SPOKEN

internal data class LocalPlaybackTrack(
    val track: LibraryTrack,
    val albumArtist: String? = null,
    val storyResume: StoryResume? = null,
) {
    fun entry(): QueueEntry {
        val book = track.bookId
        val entry =
            if (book == null) {
                track.musicEntry(PairedOrigin)
            } else {
                track.bookEntry(PairedOrigin, book, track.collection, track.artist)
            }
        return entry.copy(albumArtist = albumArtist, storyResume = storyResume)
    }
}

internal fun QueueEntry.localTrack(): LocalPlaybackTrack =
    LocalPlaybackTrack(
        track.copy(
            title = item.title,
            artist = item.artist,
            collection = item.collection,
            albumId = item.albumId,
            bookId = item.bookId,
            artistId = item.artistId,
        ),
        albumArtist,
        storyResume,
    )

internal data class LocalPlaybackCursor(
    val index: Int,
    val positionMs: Long,
    val repeat: RepeatMode,
    val speed: Float,
    val shuffleOrder: List<Int>? = null,
    val lastPlayedAtMs: Long = 0,
    val finished: Boolean = false,
) {
    fun rewoundPosition(nowMs: Long): Long =
        if (lastPlayedAtMs > 0 && nowMs - lastPlayedAtMs >= SPOKEN_BREAK_MS) {
            (positionMs - SPOKEN_REWIND_MS).coerceAtLeast(0)
        } else {
            positionMs
        }
}

internal data class LocalPlaybackQueue(
    val tracks: List<LocalPlaybackTrack>,
    val cursor: LocalPlaybackCursor,
) {
    fun entries(): List<QueueEntry> = tracks.map(LocalPlaybackTrack::entry)
}

/** One store per pairing. Track metadata stays on the device so restore works while disconnected. */
internal class LocalQueueStore(
    private val preferences: ShelfPreferences,
) {
    private val tracksAdapter =
        Serializer.moshi.adapter<List<LocalPlaybackTrack>>(
            Types.newParameterizedType(List::class.java, LocalPlaybackTrack::class.java),
        )
    private val cursorAdapter = Serializer.moshi.adapter(LocalPlaybackCursor::class.java)
    private val saved = QueueKind.entries.associateWith(::read).toMutableMap()

    var active: QueueKind? =
        preferences.getString(ACTIVE_QUEUE, null)?.let { key ->
            QueueKind.entries.firstOrNull { it.storageKey == key }
        }
        private set

    fun queue(kind: QueueKind): LocalPlaybackQueue? = saved[kind]

    @Suppress("SpreadOperator")
    fun save(
        kind: QueueKind,
        queue: LocalPlaybackQueue,
    ) {
        val previous = saved[kind]
        val changes =
            buildList {
                if (previous?.tracks != queue.tracks) add(trackKey(kind) to tracksAdapter.toJson(queue.tracks))
                if (previous?.cursor != queue.cursor) add(cursorKey(kind) to cursorAdapter.toJson(queue.cursor))
                if (active != kind) add(ACTIVE_QUEUE to kind.storageKey)
            }
        if (changes.isNotEmpty()) preferences.update(*changes.toTypedArray())
        saved[kind] = queue
        active = kind
    }

    fun clearActive() {
        val kind = active ?: return
        preferences.update(trackKey(kind) to null, cursorKey(kind) to null, ACTIVE_QUEUE to null)
        saved[kind] = null
        active = null
    }

    private fun read(kind: QueueKind): LocalPlaybackQueue? =
        preferences.read {
            val tracks = getString(trackKey(kind), null) ?: return@read null
            val cursor = getString(cursorKey(kind), null) ?: return@read null
            decode(kind, tracks, cursor)
        }

    private fun decode(
        kind: QueueKind,
        tracks: String,
        cursor: String,
    ): LocalPlaybackQueue? =
        runCatching {
            val entries = requireNotNull(tracksAdapter.fromJson(tracks))
            val at = requireNotNull(cursorAdapter.fromJson(cursor))
            require(at.index in entries.indices && at.positionMs >= 0 && at.speed in MIN_RATE..MAX_RATE)
            require(at.shuffleOrder == null || at.shuffleOrder.isPermutationOf(entries.indices))
            require(entries.all { (it.track.bookId != null) == (kind == QueueKind.SPOKEN) })
            entries.forEachIndexed { index, entry ->
                PairedOrigin.mediaUrl(entry.track.mediaUrl)
                entry.storyResume?.let { resume ->
                    val destination = index.toLong() + resume.partOffset
                    require(destination in 0L until entries.size.toLong() && resume.positionMs >= 0)
                    require(entry.track.bookId == entries[destination.toInt()].track.bookId)
                }
            }
            LocalPlaybackQueue(entries, at)
        }.getOrNull()
}

private fun List<Int>.isPermutationOf(indices: IntRange): Boolean {
    if (size != indices.count()) return false
    return all { it in indices } && toSet().size == size
}

internal fun playbackPreferencesKey(pairingKey: String): String = "playback-$pairingKey"

internal fun ShelfPreferences.hasLocalQueue(kind: QueueKind): Boolean = getString(cursorKey(kind), null) != null

private fun cursorKey(kind: QueueKind): String = "playback.queue.${kind.storageKey}.cursor"

private fun trackKey(kind: QueueKind): String = "playback.queue.${kind.storageKey}.tracks"

private const val ACTIVE_QUEUE = "playback.queue.active"
private const val SPOKEN_BREAK_MS = 5 * 60 * 1000L
private const val SPOKEN_REWIND_MS = 5000L
