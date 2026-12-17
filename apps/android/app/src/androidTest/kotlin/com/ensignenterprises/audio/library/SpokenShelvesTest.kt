package com.ensignenterprises.audio.library

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class SpokenShelvesTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun browsePeopleAndSeries() {
        val book = ShelfEntry("one", "First book", "Author", true, 1, "Reader One", "Trilogy", 1.0)
        val page = ShelfPage(listOf(book), false, false, false) {}
        var opened: ShelfEntry? = null
        rule.setContent { MaterialTheme { SpokenShelves(page, { opened = it }, browseFolders = {}) {} } }
        rule.onNodeWithText("Authors").performClick()
        rule.onNodeWithText("Author").performClick()
        rule.onNodeWithText("First book").assertIsDisplayed()
        rule.onNodeWithText("Narrators").performClick()
        rule.onNodeWithText("Reader One").performClick()
        rule.onNodeWithText("First book").assertIsDisplayed()
        rule.onNodeWithText("Series").performClick()
        rule.onNodeWithText("Trilogy · Author").performClick()
        rule.onNodeWithText("First book").performClick()
        rule.runOnIdle { assertEquals(book, opened) }
    }
}
