package com.ensignenterprises.audio.applemusic

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import coil3.ImageLoader
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test

class AppleMusicSongsViewTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val credits = listOf("Lantern" to "Ana", "Harbour" to "Ben", "Lantern" to "Ana", "Tides" to "Ana")
    private val songs =
        credits.mapIndexed { index, (title, artist) ->
            AppleMusicItem("i.$title", AppleMusicKind.SONG, title, artist, null, "$index")
        }
    private val played = mutableListOf<List<String?>>()
    private var all = 0
    private var closed = 0

    @Before
    fun open() {
        val actions =
            AppleMusicSongsActions(
                playAll = { all++ },
                play = { list, index -> played += list.drop(index).map { it.catalogId } },
                close = { closed++ },
            )
        rule.setContent {
            MaterialTheme {
                val state = remember { AppleMusicSongs { AppleMusicLoad.Loaded(songs, null) } }
                AppleMusicSongsView("Road trip", state, ImageLoader(rule.activity), actions)
            }
        }
    }

    private fun back() = rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }

    @Test
    fun aTappedSongPlaysOnThroughThePlaylist() {
        rule.onNodeWithText("Harbour").performClick()
        rule.onAllNodesWithText("Lantern")[1].performClick()
        rule.onNodeWithText("Play").performClick()
        assertEquals(listOf(listOf("1", "2", "3"), listOf("2", "3")), played)
        assertEquals(1, all)
    }

    @Test
    fun aSearchFindsASongAndPlaysOnFromItsPlace() {
        rule.onNode(hasSetTextAction()).performTextInput("harb")
        rule.onNodeWithText("Tides").assertDoesNotExist()
        rule.onNodeWithText("Harbour").performClick()
        assertEquals(listOf(listOf("1", "2", "3")), played)
    }

    @Test
    fun anArtistPlaysWithoutTheOthersAndBackReturnsToThePlaylist() {
        rule.onNodeWithText("Artists").performClick()
        rule.onNodeWithText("Ana").performClick()
        rule.onNodeWithText("Harbour").assertDoesNotExist()
        rule.onNodeWithText("Play").performClick()
        rule.onNodeWithText("Tides").performClick()
        assertEquals(listOf(listOf("0", "2", "3"), listOf("3")), played)
        back()
        rule.onNodeWithText("Road trip").assertIsDisplayed()
        assertEquals(0, closed)
        back()
        assertEquals(1, closed)
    }
}
