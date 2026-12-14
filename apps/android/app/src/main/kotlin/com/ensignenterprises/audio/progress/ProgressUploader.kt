package com.ensignenterprises.audio.progress

import android.content.SharedPreferences
import com.ensignenterprises.audio.api.apis.ProgressApi
import com.ensignenterprises.audio.api.models.ProgressKind
import com.ensignenterprises.audio.api.models.ProgressUpdate
import retrofit2.HttpException
import java.io.IOException
import java.time.Instant
import java.time.ZoneOffset

/**
 * Sends book positions to the server. Only the latest position of each book
 * waits; one that the server can't take now is retried on the next flush.
 * The first flush also moves positions this phone saved before.
 */
internal class ProgressUploader(
    private val api: ProgressApi,
    private val preferences: SharedPreferences,
) {
    private val pending = LinkedHashMap<String, BookPosition>()

    @Synchronized
    fun record(position: BookPosition) {
        pending[position.bookId] = position
    }

    private var deviceLoaded = false

    suspend fun flush() {
        val moving = !preferences.getBoolean(POSITIONS_MOVED, false)
        if (moving && !deviceLoaded) {
            deviceLoaded = true
            preferences.devicePositions().forEach { old -> synchronized(this) { pending.putIfAbsent(old.bookId, old) } }
        }
        val batch = synchronized(this) { pending.values.toList() }
        batch.forEach { position ->
            if (upload(position)) {
                synchronized(this) { if (pending[position.bookId] == position) pending.remove(position.bookId) }
            }
        }
        // The server keeps the newer position, so moving again after a restart is harmless.
        if (moving && synchronized(this) { pending.isEmpty() }) {
            preferences.edit().putBoolean(POSITIONS_MOVED, true).apply()
        }
    }

    /** Returns true when the server took the position or will never take it. */
    private suspend fun upload(position: BookPosition): Boolean =
        try {
            api.saveProgress(ProgressKind.book, position.bookId, position.update())
            true
        } catch (error: HttpException) {
            error.code() in CLIENT_ERRORS
        } catch (_: IOException) {
            false
        }
}

internal fun BookPosition.update() =
    ProgressUpdate(
        positionMs = positionMs,
        trackId = partId,
        playbackRate = rate.coerceIn(MIN_RATE, MAX_RATE),
        finished = finished,
        // Positions saved before times were recorded lose to any newer one.
        updatedAt = Instant.ofEpochMilli(updatedAtMs.coerceAtLeast(1)).atOffset(ZoneOffset.UTC),
    )

private const val FIRST_CLIENT_ERROR = 400
private const val LAST_CLIENT_ERROR = 499
private val CLIENT_ERRORS = FIRST_CLIENT_ERROR..LAST_CLIENT_ERROR
private const val MIN_RATE = 0.25f
private const val MAX_RATE = 4f
