package com.ensignenterprises.audio.library

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Surface
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.ensignenterprises.audio.api.models.LibrarySong
import com.ensignenterprises.audio.api.models.LibraryTrack
import com.ensignenterprises.audio.platform.AndroidScreenEffects
import com.ensignenterprises.audio.theme.AppearanceSetting
import com.ensignenterprises.audio.theme.ArchiveTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class MusicBrowserTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun shuffleUsesTheSelectedSubtreeAndFilter() {
        val song = LibraryTrack("a", "/media/a", "Summer", 60000, "flac", false, emptyList())
        val songs =
            listOf(
                LibrarySong(song, "root", listOf("Live", "2026")),
                LibrarySong(song.copy(id = "b", title = "Winter", codec = "mp3"), "root", listOf("Live")),
                LibrarySong(song.copy(id = "c", title = "Autumn"), "root", listOf("Studio")),
            )
        var played = emptyList<String>()
        rule.setContent {
            AndroidScreenEffects {
                ArchiveTheme {
                    Surface {
                        Column {
                            AppearanceSetting()
                            MusicList(songs, true, true) { queue, index, shuffle ->
                                assertEquals(true, shuffle)
                                assertEquals(0, index)
                                played = queue.map { it.id }
                            }
                        }
                    }
                }
            }
        }
        rule.onNodeWithText("Warm theme").performClick()
        rule.onNodeWithText("Warm dark colors").assertIsDisplayed()
        rule.onNodeWithText("Warm theme").performClick()
        rule.onNodeWithText("Following system").assertIsDisplayed()
        rule.onNodeWithText("Folders").performClick()
        rule.onNodeWithText("Music").performClick()
        rule.onNodeWithText("Live").performClick()
        rule.onNodeWithText("Show tracks").performClick()
        rule.onNode(hasSetTextAction()).performTextInput("flac")
        rule.waitUntil(5000) {
            rule
                .onAllNodes(
                    androidx.compose.ui.test
                        .hasText("Music / Live · 1 track"),
                ).fetchSemanticsNodes()
                .isNotEmpty()
        }
        rule.onNodeWithText("Shuffle").performClick()
        rule.runOnIdle { assertEquals(listOf("a"), played) }
    }
}
