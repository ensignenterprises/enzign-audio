package com.ensignenterprises.audio.progress

import com.ensignenterprises.audio.api.apis.ProgressApi
import com.ensignenterprises.audio.api.models.ProgressKind
import com.ensignenterprises.audio.api.models.ProgressUpdate
import com.ensignenterprises.audio.platform.ShelfPreferences
import com.squareup.moshi.JsonDataException
import retrofit2.HttpException
import java.io.IOException
import java.net.HttpURLConnection.HTTP_FORBIDDEN
import java.net.HttpURLConnection.HTTP_UNAUTHORIZED
import java.time.Instant
import java.time.ZoneOffset

/**
 * Sends book positions saved on this phone to the server. The phone's saved
 * positions are the queue: each flush sends every position recorded after
 * the last one the server took for that book. Nothing waits only in memory,
 * so positions survive restarts and offline listening, and positions saved
 * before progress moved to the server go up the first time.
 */
internal class ProgressUploader(
    private val api: ProgressApi,
    private val preferences: ShelfPreferences,
) {
    suspend fun flush() {
        preferences
            .devicePositions()
            .filter { it.updatedAtMs > preferences.getLong(UPLOADED_PREFIX + it.bookId, NEVER) }
            .forEach { position ->
                if (upload(position)) {
                    preferences.update(UPLOADED_PREFIX + position.bookId to position.updatedAtMs)
                }
            }
    }

    /** Returns true when the server took the position or will never take it. */
    private suspend fun upload(position: BookPosition): Boolean =
        try {
            api.saveProgress(ProgressKind.book, position.bookId, position.update())
            true
        } catch (error: HttpException) {
            error.code() in CLIENT_ERRORS && error.code() != HTTP_UNAUTHORIZED && error.code() != HTTP_FORBIDDEN
        } catch (_: IOException) {
            false
        } catch (_: JsonDataException) {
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

private const val NEVER = -1L
private const val FIRST_CLIENT_ERROR = 400
private const val LAST_CLIENT_ERROR = 499
private val CLIENT_ERRORS = FIRST_CLIENT_ERROR..LAST_CLIENT_ERROR
private const val MIN_RATE = 0.25f
private const val MAX_RATE = 4f
