package com.ensignenterprises.audio.applemusic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PendingStartTest {
    private val pending = PendingStart<String>()

    @Test
    fun startsTheLatestItemOnce() {
        assertNull(pending.take())
        pending.play("album")
        pending.play("playlist")
        assertEquals("playlist" to true, pending.take())
        assertNull(pending.take())
    }

    @Test
    fun aPauseBeforeThePlayerExistsIsKeptUntilResumed() {
        pending.play("album")
        pending.pause()
        assertEquals("album" to false, pending.take())

        pending.play("album")
        pending.pause()
        pending.resume()
        assertEquals("album" to true, pending.take())
    }
}
