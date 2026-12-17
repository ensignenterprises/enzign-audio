package com.ensignenterprises.audio.welcome

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.ensignenterprises.audio.platform.AndroidScreenEffects
import com.ensignenterprises.audio.streaming.StreamingAccount
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class WelcomeScreenTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private var connects = 0

    private fun show(
        notice: String? = null,
        spotify: StreamingAccount = StreamingAccount.Unavailable,
    ) = rule.setContent {
        AndroidScreenEffects {
            MaterialTheme {
                // Stand-in pages: the real ones read the installed app's library and Spotify account.
                WelcomeScreen(
                    onConnect = { connects++ },
                    notice = notice,
                    spotify = spotify,
                    spotifyPage = { Text("Test Spotify", it) },
                    bookshelf = { Text("Test shelf", it) },
                )
            }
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
    fun streamingServicesWithoutKeysAreComingSoonAndCannotBeUsed() {
        show()
        rule.onNodeWithText("Spotify — coming soon").assertIsDisplayed().assertIsNotEnabled()
        rule.onNodeWithText("Apple Music — coming soon").assertIsDisplayed().assertIsNotEnabled()
    }

    @Test
    fun spotifySignInOpensWithoutAServerAndBackReturnsToTheWelcomePage() {
        show(spotify = StreamingAccount.SignedOut)
        rule.onNodeWithText("Spotify — coming soon").assertDoesNotExist()
        rule.onNodeWithText("Apple Music — coming soon").assertIsDisplayed()
        rule.onNodeWithText("Sign in to Spotify").assertHasClickAction().performClick()
        rule.onNodeWithText("Test Spotify").assertIsDisplayed()
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.onNodeWithText("Connect to your server").assertIsDisplayed()
        assertEquals(0, connects)
    }

    @Test
    fun aSignedInPhoneOffersItsSpotifyLibrary() {
        show(spotify = StreamingAccount.SignedIn)
        rule.onNodeWithText("Your Spotify library").performClick()
        rule.onNodeWithText("Test Spotify").assertIsDisplayed()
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
