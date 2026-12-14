package com.ensignenterprises.audio.welcome

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class WelcomeScreenTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private var connects = 0

    private fun show(notice: String? = null) =
        rule.setContent {
            MaterialTheme {
                // A stand-in shelf: the real one reads the installed app's own library.
                WelcomeScreen(onConnect = { connects++ }, notice = notice, bookshelf = { Text("Test shelf", it) })
            }
        }

    @Test
    fun explainsTheAppAndOffersEveryChoice() {
        show()
        rule.onNodeWithText("Your music, audiobooks and books in one place.").assertIsDisplayed()
        rule.onNodeWithText("Connect to your server").assertIsDisplayed()
        rule.onNodeWithText("Read books on this phone").assertIsDisplayed()
        rule.onNodeWithText("No server yet?").assertIsDisplayed()
    }

    @Test
    fun connectStartsPairing() {
        show()
        rule.onNodeWithText("Connect to your server").performClick()
        assertEquals(1, connects)
    }

    @Test
    fun streamingServicesAreComingSoonAndCannotBeUsed() {
        show()
        rule.onNodeWithText("Spotify — coming soon").assertIsDisplayed().assertIsNotEnabled()
        rule.onNodeWithText("Apple Music — coming soon").assertIsDisplayed().assertIsNotEnabled()
    }

    @Test
    fun showsWhyThePhoneWasUnpaired() {
        show(notice = "This device’s access was revoked.")
        rule.onNodeWithText("This device’s access was revoked.").assertIsDisplayed()
    }

    @Test
    fun theBookshelfOpensWithoutAServerAndBackReturnsToTheWelcomePage() {
        show()
        rule.onNodeWithText("Read books on this phone").performClick()
        rule.onNodeWithText("Test shelf").assertIsDisplayed()
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.onNodeWithText("Connect to your server").assertIsDisplayed()
        assertEquals(0, connects)
    }
}
