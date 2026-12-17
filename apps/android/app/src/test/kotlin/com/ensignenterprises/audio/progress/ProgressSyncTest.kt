package com.ensignenterprises.audio.progress

import com.ensignenterprises.audio.api.apis.ProgressApi
import com.ensignenterprises.audio.api.models.FavoriteKind
import com.ensignenterprises.audio.api.models.PlayedUpdate
import com.ensignenterprises.audio.api.models.Progress
import com.ensignenterprises.audio.api.models.ProgressKind
import com.ensignenterprises.audio.api.models.ProgressList
import com.ensignenterprises.audio.api.models.ProgressUpdate
import com.ensignenterprises.audio.api.models.QueueSnapshot
import com.ensignenterprises.audio.api.models.RecentList
import com.ensignenterprises.audio.api.models.SpokenPosition
import com.ensignenterprises.audio.platform.AndroidPreferences
import com.squareup.moshi.JsonDataException
import kotlinx.coroutines.runBlocking
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.HttpException
import retrofit2.Response
import java.io.IOException
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset

class ProgressSyncTest {
    private fun serverAt(
        ms: Long,
        finished: Boolean = false,
    ) = Progress(
        kind = ProgressKind.book,
        id = "book-1",
        trackId = "server-part",
        positionMs = 9,
        playbackRate = 1f,
        hidden = false,
        updatedAt = OffsetDateTime.ofInstant(Instant.ofEpochMilli(ms), ZoneOffset.UTC),
        finishedAt = if (finished) OffsetDateTime.now() else null,
    )

    @Test
    fun resumesFromTheNewerPosition() {
        val local = BookPosition("book-1", "local-part", 5, updatedAtMs = 2_000)
        assertEquals("local-part", newerPosition(local, serverAt(1_000))?.partId)
        assertEquals("server-part", newerPosition(local, serverAt(3_000))?.partId)
        // A position saved before this phone recorded times loses.
        assertEquals("server-part", newerPosition(local.copy(updatedAtMs = 0), serverAt(1))?.partId)
        // A book finished more recently elsewhere starts over; an older finish does not count.
        assertNull(newerPosition(local, serverAt(3_000, finished = true)))
        assertEquals("local-part", newerPosition(local, serverAt(1_000, finished = true))?.partId)
        assertNull(newerPosition(local.copy(finished = true), null))
    }

    private class FakeApi : ProgressApi {
        override suspend fun listSpokenBookmarks(bookId: String) = error("unused")

        override suspend fun saveSpokenBookmark(
            bookId: String,
            bookmarkId: String,
            spokenPosition: SpokenPosition,
        ) = error("unused")

        override suspend fun deleteSpokenBookmark(
            bookId: String,
            bookmarkId: String,
        ) = error("unused")

        override suspend fun getPlaybackQueue() = error("unused")

        override suspend fun savePlaybackQueue(queueSnapshot: QueueSnapshot) = error("unused")

        val saved = mutableListOf<Pair<String, ProgressUpdate>>()
        var failure: Exception? = null

        override suspend fun saveProgress(
            kind: ProgressKind,
            itemId: String,
            progressUpdate: ProgressUpdate,
        ): Progress {
            failure?.let { throw it }
            saved += itemId to progressUpdate
            val part = progressUpdate.trackId.orEmpty()
            return Progress(kind, itemId, part, progressUpdate.positionMs, 1f, false, OffsetDateTime.now())
        }

        override suspend fun deleteProgress(
            kind: ProgressKind,
            itemId: String,
        ) = error("unused")

        override suspend fun getProgress(
            kind: ProgressKind,
            itemId: String,
        ): Progress = error("unused")

        override suspend fun listProgress(
            state: ProgressApi.StateListProgress?,
            limit: Int?,
            bookIds: List<String>?,
        ): ProgressList = error("unused")

        override suspend fun listRecents(limit: Int?): RecentList = error("unused")

        override suspend fun markPlayed(
            kind: FavoriteKind,
            itemId: String,
            playedUpdate: PlayedUpdate?,
        ) = error("unused")
    }

    @Test
    fun sendsSavedPositionsUntilTheServerTakesThem() {
        val preferences =
            MemoryPreferences(
                mapOf(
                    // Saved by an earlier version: no time, rate or finished flag.
                    PART_PREFIX + "old-book" to "old-part",
                    POSITION_PREFIX + "old-book" to 1234L,
                    // Finished by an earlier version: nothing to resume.
                    PART_PREFIX + "done-book" to "",
                    PART_PREFIX + "book-1" to "part-1",
                    POSITION_PREFIX + "book-1" to 50L,
                    UPDATED_PREFIX + "book-1" to 10L,
                    RATE_PREFIX + "book-1" to 1.5f,
                ),
            )
        val api = FakeApi()

        api.failure = IOException("offline")
        runBlocking { ProgressUploader(api, AndroidPreferences(preferences)).flush() }
        assertTrue(api.saved.isEmpty())

        // A new uploader, as after a restart, still has the queue.
        api.failure = null
        runBlocking { ProgressUploader(api, AndroidPreferences(preferences)).flush() }
        assertEquals(setOf("book-1", "old-book"), api.saved.map { it.first }.toSet())
        val old = api.saved.single { it.first == "old-book" }.second
        assertEquals("old-part", old.trackId)
        assertEquals(1234L, old.positionMs)
        assertEquals(1L, old.updatedAt?.toInstant()?.toEpochMilli())
        assertEquals(
            1.5f,
            api.saved
                .single { it.first == "book-1" }
                .second.playbackRate,
        )

        api.saved.clear()
        runBlocking { ProgressUploader(api, AndroidPreferences(preferences)).flush() }
        assertTrue("nothing is sent twice", api.saved.isEmpty())

        preferences
            .edit()
            .putLong(UPDATED_PREFIX + "book-1", 20L)
            .putBoolean(FINISHED_PREFIX + "book-1", true)
            .apply()
        runBlocking { ProgressUploader(api, AndroidPreferences(preferences)).flush() }
        assertEquals(
            true,
            api.saved
                .single()
                .second.finished,
        )
    }

    @Test
    fun authorizationFailuresLeaveProgressQueued() {
        val preferences = MemoryPreferences(mapOf(PART_PREFIX + "book" to "part", UPDATED_PREFIX + "book" to 5L))
        val api = FakeApi()
        for (status in listOf(401, 403)) {
            api.failure = HttpException(Response.error<Unit>(status, "".toResponseBody()))
            runBlocking { ProgressUploader(api, AndroidPreferences(preferences)).flush() }
        }
        api.failure = null
        runBlocking { ProgressUploader(api, AndroidPreferences(preferences)).flush() }
        assertEquals("book", api.saved.single().first)
    }

    @Test
    fun dropsPositionsTheServerRejectsAndSurvivesBadResponses() {
        val preferences = MemoryPreferences(mapOf(PART_PREFIX + "gone" to "part", UPDATED_PREFIX + "gone" to 5L))
        val api = FakeApi()
        api.failure = JsonDataException("bad body")
        runBlocking { ProgressUploader(api, AndroidPreferences(preferences)).flush() }
        api.failure = HttpException(Response.error<Unit>(404, "".toResponseBody()))
        runBlocking { ProgressUploader(api, AndroidPreferences(preferences)).flush() }
        api.failure = null
        runBlocking { ProgressUploader(api, AndroidPreferences(preferences)).flush() }
        assertTrue(api.saved.isEmpty())
    }
}
