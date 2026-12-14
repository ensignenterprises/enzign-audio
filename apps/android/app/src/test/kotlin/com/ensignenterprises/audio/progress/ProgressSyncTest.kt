package com.ensignenterprises.audio.progress

import com.ensignenterprises.audio.api.apis.ProgressApi
import com.ensignenterprises.audio.api.models.FavoriteKind
import com.ensignenterprises.audio.api.models.PlayedUpdate
import com.ensignenterprises.audio.api.models.Progress
import com.ensignenterprises.audio.api.models.ProgressKind
import com.ensignenterprises.audio.api.models.ProgressList
import com.ensignenterprises.audio.api.models.ProgressUpdate
import com.ensignenterprises.audio.api.models.RecentList
import kotlinx.coroutines.runBlocking
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
        assertEquals("local-part", newerPosition(local, serverAt(3_000, finished = true))?.partId)
        assertNull(newerPosition(null, serverAt(3_000, finished = true)))
    }

    private class FakeApi : ProgressApi {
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
        ): ProgressList = error("unused")

        override suspend fun listRecents(limit: Int?): RecentList = error("unused")

        override suspend fun markPlayed(
            kind: FavoriteKind,
            itemId: String,
            playedUpdate: PlayedUpdate?,
        ) = error("unused")
    }

    @Test
    fun movesDevicePositionsOnceAndRetriesWhileOffline() {
        val preferences =
            MemoryPreferences(
                mapOf(
                    PART_PREFIX + "old-book" to "old-part",
                    POSITION_PREFIX + "old-book" to 1234L,
                    PART_PREFIX + "done-book" to "",
                ),
            )
        val api = FakeApi()
        val uploader = ProgressUploader(api, preferences)
        uploader.record(BookPosition("book-1", "part-1", 50, updatedAtMs = 10, rate = 1.5f))

        api.failure = IOException("offline")
        runBlocking { uploader.flush() }
        assertTrue(api.saved.isEmpty())
        assertFalse(preferences.getBoolean(POSITIONS_MOVED, false))

        api.failure = null
        runBlocking { uploader.flush() }
        assertEquals(setOf("book-1", "old-book"), api.saved.map { it.first }.toSet())
        val old = api.saved.single { it.first == "old-book" }.second
        assertEquals("old-part", old.trackId)
        assertEquals(1234L, old.positionMs)
        assertEquals(1L, old.updatedAt?.toInstant()?.toEpochMilli())
        assertTrue(preferences.getBoolean(POSITIONS_MOVED, false))

        api.saved.clear()
        runBlocking { uploader.flush() }
        assertTrue("nothing is sent twice", api.saved.isEmpty())
    }

    @Test
    fun dropsPositionsTheServerRejects() {
        val api = FakeApi()
        val uploader = ProgressUploader(api, MemoryPreferences(mapOf(POSITIONS_MOVED to true)))
        uploader.record(BookPosition("gone", "part", 1, 1))
        api.failure = HttpException(Response.error<Unit>(404, "".toResponseBody()))
        runBlocking { uploader.flush() }
        api.failure = null
        runBlocking { uploader.flush() }
        assertTrue(api.saved.isEmpty())
    }
}
