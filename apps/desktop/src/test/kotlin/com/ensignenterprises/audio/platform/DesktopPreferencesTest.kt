package com.ensignenterprises.audio.platform

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DesktopPreferencesTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun keepsValuesInMemoryWhenTheFileCannotBeWritten() {
        // The parent is a regular file, so creating the preferences directory fails.
        val blocked = folder.newFile("blocked").toPath()
        val preferences = DesktopPreferences(blocked.resolve("preferences.properties"))

        preferences.update("recent" to "book-1")

        assertEquals("book-1", preferences.getString("recent", null))
    }
}
