package com.ensignenterprises.audio.progress

import com.ensignenterprises.audio.api.apis.ProgressApi
import com.ensignenterprises.audio.api.models.FavoriteKind
import com.ensignenterprises.audio.api.models.PlayedUpdate
import com.ensignenterprises.audio.library.ShelfEntry
import com.ensignenterprises.audio.library.nextShelfEntry
import com.ensignenterprises.audio.library.readJsonArray
import com.ensignenterprises.audio.library.shelfEntry
import com.ensignenterprises.audio.library.writeJsonArray
import com.ensignenterprises.audio.platform.ShelfPreferences
import com.squareup.moshi.JsonDataException
import retrofit2.HttpException
import java.io.IOException
import java.net.HttpURLConnection.HTTP_FORBIDDEN
import java.net.HttpURLConnection.HTTP_UNAUTHORIZED
import java.time.Instant
import java.time.ZoneOffset

/** Something this device played. [sentAtMs] is null until the server took it. */
internal data class Play(
    val entry: ShelfEntry,
    val atMs: Long,
    val sentAtMs: Long? = null,
)

/**
 * What this device played, newest first. The player records here, wherever
 * playback was started, and the recents page shows it at once. It is also the
 * upload queue, so a play without a connection reaches the server later.
 */
internal class PlayLog(
    private val preferences: ShelfPreferences,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val lock = Any()

    fun record(entry: ShelfEntry) =
        change { plays -> (listOf(Play(entry, now())) + plays.filterNot { it.entry.key == entry.key }).take(LIMIT) }

    /** Sends the oldest first, and stops at the first that has to wait. */
    suspend fun flush(api: ProgressApi) {
        preferences.plays().filter { it.sentAtMs == null }.sortedBy(Play::atMs).forEach { play ->
            if (!send(api, play)) return
            val sent = play.copy(sentAtMs = now())
            change { plays -> plays.map { if (it == play) sent else it } }
        }
    }

    /** Returns true when the server took the play or will never take it. */
    private suspend fun send(
        api: ProgressApi,
        play: Play,
    ): Boolean {
        // The server's clock is the better one, unless the play had to wait.
        val waited = now() - play.atMs !in 0..FRESH_MS
        val at = Instant.ofEpochMilli(play.atMs).atOffset(ZoneOffset.UTC).takeIf { waited }
        return try {
            api.recordPlayed(play.entry, PlayedUpdate(at))
            true
        } catch (error: HttpException) {
            error.code() in CLIENT_ERRORS && error.code() != HTTP_UNAUTHORIZED && error.code() != HTTP_FORBIDDEN
        } catch (_: IOException) {
            false
        } catch (_: JsonDataException) {
            false
        }
    }

    private fun change(edit: (List<Play>) -> List<Play>) =
        synchronized(lock) {
            val json =
                writeJsonArray(edit(preferences.plays())) { writer, play ->
                    writer.beginArray()
                    writer.value(play.atMs)
                    writer.value(play.sentAtMs ?: NOT_SENT)
                    writer.shelfEntry(play.entry)
                    writer.endArray()
                }
            preferences.update(PLAYS to json)
        }

    private companion object {
        /** As many as the server keeps for a profile. */
        const val LIMIT = 200
        const val FRESH_MS = 60_000L
        val CLIENT_ERRORS = 400..499
    }
}

internal fun ShelfPreferences.plays(): List<Play> =
    readJsonArray(getString(PLAYS, null)) { reader ->
        reader.beginArray()
        val at = reader.nextLong()
        val sent = reader.nextLong().takeIf { it != NOT_SENT }
        val play = Play(reader.nextShelfEntry(), at, sent)
        reader.endArray()
        play
    }

/**
 * Tells the server the entry was played. Retrofit rejects a null body before
 * sending, and the generated default is null, so an empty update has to say
 * that the server records its own time.
 */
internal suspend fun ProgressApi.recordPlayed(
    entry: ShelfEntry,
    update: PlayedUpdate = PlayedUpdate(),
) = markPlayed(entry.kind, entry.id, update)

private val ShelfEntry.kind
    get() =
        when {
            book -> FavoriteKind.book
            song -> FavoriteKind.track
            else -> FavoriteKind.album
        }

internal const val PLAYS = "plays"
private const val NOT_SENT = -1L
