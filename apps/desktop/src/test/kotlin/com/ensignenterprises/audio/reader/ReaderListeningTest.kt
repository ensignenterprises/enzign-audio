package com.ensignenterprises.audio.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReaderListeningTest {
    @Test
    fun naturalVoiceIsPreferredUnlessTheReaderMadeAChoice() {
        val options = listOf("system", "Kokoro · Michael (US)", "Kokoro · Heart (US)")
        assertEquals(options.last(), preferredNarrator(options, null))
        assertEquals("system", preferredNarrator(options, "system"))
        assertNull(preferredNarrator(emptyList(), "missing"))
        assertEquals("en-US", preferredNarrator(listOf("fr", "en-US"), null))
    }

    @Test
    fun continueListeningKeepsTheMostRecentUnfinishedWord() {
        val latest = ReaderBook(1, "Next", ReaderPosition(offset = 5, percent = 75), 2)
        val older = latest.copy(id = 2, lastOpened = 1)
        val finished = latest.copy(id = 3, lastOpened = 3, position = ReaderPosition(percent = 100))
        val unopened = latest.copy(id = 4, lastOpened = 0)
        assertEquals(listOf(latest, older), recentReading(listOf(older, unopened, finished, latest)))
    }
}
