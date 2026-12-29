package com.ensignenterprises.audio.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Opens a book at what a search of all books found in it, while it is read aloud. */
class SoughtSceneTest : ReaderSceneTest() {
    private val spoken = book.words.position(0, 3, 2)
    override val sought = Sought("paragraph 9", readerSearch(chapters, book.words).find("paragraph 9").finds.last())

    init {
        narration.voice = "Offline"
        narration.start(book, spoken, persist = { place = it })
    }

    /** The voice goes on word by word meanwhile, but the find is two chapters away. */
    private fun assertStillThere(at: ReaderPosition?) = assertEquals(spoken.chapter to spoken.item, at?.chapter to at?.item)

    @Test
    fun theVoiceReadsOnWhereItIs() {
        settle()
        assertTrue(narration.playing)
        assertStillThere(narration.position)
        val found = pixels()
        // The button that leads back to the voice, under the tools.
        click(200f, 125f)
        assertFalse(found.contentEquals(pixels()))
        assertStillThere(narration.position)
    }

    @Test
    fun closingTheBookSavesThePlaceOfTheVoice() {
        settle()
        onUi { shown.value = false }
        settle()
        assertStillThere(place)
    }
}
