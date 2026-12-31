package com.ensignenterprises.audio.playback

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ConvertedTracksTest {
    private val converted = ConvertedTracks()
    private val track = "https://127.0.0.1/api/v1/media/tracks/one".toHttpUrl()
    private val asAac = "https://127.0.0.1/api/v1/media/tracks/one?formats=mp4%3Aaac".toHttpUrl()

    @Test
    fun aFailedTrackIsConvertedNowAndTheNextTime() {
        assertEquals(track, converted.url(track))
        assertEquals("mp4:aac", converted.convert(track)?.queryParameter("formats"))
        assertEquals("mp4:aac", converted.url(track).queryParameter("formats"))
        assertEquals("/api/v1/media/tracks/two", converted.url(track.resolve("two")!!).encodedPath)
        assertNull(converted.url(track.resolve("two")!!).query)
    }

    @Test
    fun aFailedConversionIsNotAskedForAgain() = assertNull(converted.convert(asAac))

    @Test
    fun aCleanedVoiceStaysAsItIs() {
        val clean = track.newBuilder().addQueryParameter("voice", "clean").build()
        converted.convert(track)
        assertEquals(clean, converted.url(clean))
        assertNull(converted.convert(clean))
    }
}
