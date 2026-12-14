package com.ensignenterprises.audio.spotify

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.ensignenterprises.audio.spotify.web.NamedJson
import com.ensignenterprises.audio.spotify.web.OwnerJson
import com.ensignenterprises.audio.spotify.web.PageJson
import com.ensignenterprises.audio.spotify.web.PlaylistJson
import com.ensignenterprises.audio.spotify.web.SavedAlbumJson
import com.ensignenterprises.audio.spotify.web.SavedTrackJson
import com.ensignenterprises.audio.spotify.web.SpotifyWebApi
import com.ensignenterprises.audio.spotify.web.TrackJson
import com.ensignenterprises.audio.streaming.SignInProblem
import com.ensignenterprises.audio.streaming.StreamingAccount
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import retrofit2.HttpException
import retrofit2.Response

class SpotifyScreenTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun signingInExplainsWhatHappensAndWhatPlaybackNeeds() {
        var signIns = 0
        rule.setContent { MaterialTheme { SpotifySignIn(StreamingAccount.SignedOut, { signIns++ }) } }
        rule.onNodeWithText("Your sign-in stays on this phone", substring = true).assertIsDisplayed()
        rule.onNodeWithText("Playing from here needs the Spotify app and Spotify Premium.").assertIsDisplayed()
        rule.onNodeWithText("Sign in to Spotify").performClick()
        assertEquals(1, signIns)
    }

    @Test
    fun aDeniedSignInExplainsTheTesterList() {
        rule.setContent { MaterialTheme { SpotifySignIn(StreamingAccount.Failed(SignInProblem.DENIED), {}) } }
        rule.onNodeWithText("only accounts the publisher has added can sign in", substring = true).assertIsDisplayed()
    }

    @Test
    fun aBuildWithoutKeysSaysComingSoonAndOffersNoButton() {
        rule.setContent { MaterialTheme { SpotifySignIn(StreamingAccount.Unavailable, {}) } }
        rule.onNodeWithText("Spotify sign-in is coming soon.").assertIsDisplayed()
        rule.onNodeWithText("Sign in to Spotify").assertDoesNotExist()
    }

    @Test
    fun theLibraryShowsEachShelfWithSpotifysNames() {
        show(FakeWebApi())
        rule.onNodeWithText("Road Trip").assertIsDisplayed()
        rule.onNodeWithText("Sam").assertIsDisplayed()
        rule.onNodeWithText("Liked songs").performClick()
        rule.waitUntil { rule.onAllNodesWithTextCount("Night Drive") == 1 }
        rule.onNodeWithText("A, B").assertIsDisplayed()
        rule.onNodeWithText("Albums").performClick()
        rule.waitUntil { rule.onAllNodesWithTextCount("Nothing saved here in Spotify yet") == 1 }
    }

    @Test
    fun aRefusedAccountIsExplainedAndCanRetry() {
        val api = FakeWebApi(failFirst = true)
        show(api)
        rule.onNodeWithText("only accounts the publisher has added can use it", substring = true).assertIsDisplayed()
        rule.onNodeWithText("Retry").performClick()
        rule.waitUntil { rule.onAllNodesWithTextCount("Road Trip") == 1 }
    }

    @Test
    fun returningToAShelfRestartsTheLoadCancelledBySwitchingTabs() {
        val api = FakeWebApi(delayFirst = true)
        rule.setContent { MaterialTheme { SpotifyLibraryView(SpotifyLibrary(api), null, {}) } }
        rule.waitUntil { api.playlistRequests.value == 1 }
        rule.onNodeWithText("Albums").performClick()
        rule.waitUntil { rule.onAllNodesWithTextCount("Nothing saved here in Spotify yet") == 1 }
        rule.onNodeWithText("Playlists").performClick()
        rule.waitUntil { rule.onAllNodesWithTextCount("Road Trip") == 1 }
        assertEquals(2, api.playlistRequests.value)
    }

    @Test
    fun signingOutAsksFirst() {
        var signOuts = 0
        show(FakeWebApi()) { signOuts++ }
        rule.onNodeWithText("Sign out").performClick()
        rule.onNodeWithText("Sign out of Spotify?").assertIsDisplayed()
        rule.onNodeWithText("Cancel").performClick()
        assertEquals(0, signOuts)
        rule.onNodeWithText("Sign out").performClick()
        rule.onAllNodes(hasText("Sign out"))[1].performClick()
        assertEquals(1, signOuts)
    }

    @Test
    fun whatSpotifyIsPlayingShowsWithItsName() {
        val player = FakePlayer()
        player.nowPlaying.value = SpotifyNowPlaying("Night Drive", "A", paused = true)
        rule.setContent { MaterialTheme { SpotifyLibraryView(SpotifyLibrary(FakeWebApi()), player, {}) } }
        rule.onNodeWithText("Spotify · A").assertIsDisplayed()
        rule.onNodeWithContentDescription("Play").performClick()
        assertEquals(1, player.toggles)
    }

    private fun show(
        api: SpotifyWebApi,
        signOut: () -> Unit = {},
    ) {
        rule.setContent { MaterialTheme { SpotifyLibraryView(SpotifyLibrary(api), null, signOut) } }
        rule.waitUntil { rule.onAllNodesWithTextCount("Road Trip") == 1 || rule.onAllNodesWithTextCount("Retry") == 1 }
    }

    private fun ComposeTestRule.onAllNodesWithTextCount(text: String) =
        onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().size

    private class FakePlayer : SpotifyPlayer {
        override val nowPlaying = MutableStateFlow<SpotifyNowPlaying?>(null)
        var toggles = 0

        override fun play(
            uri: String,
            fallback: (SpotifyFallback) -> Unit,
        ) = Unit

        override fun togglePause() {
            toggles++
        }

        override fun close() = Unit
    }

    private companion object {
        val ARTISTS = listOf(NamedJson("A"), NamedJson("B"))
    }

    private class FakeWebApi(
        private var failFirst: Boolean = false,
        private val delayFirst: Boolean = false,
    ) : SpotifyWebApi {
        val playlistRequests = MutableStateFlow(0)

        override suspend fun playlists(
            limit: Int,
            offset: Int,
        ): PageJson<PlaylistJson> {
            playlistRequests.value++
            if (delayFirst && playlistRequests.value == 1) awaitCancellation()
            if (failFirst) {
                failFirst = false
                throw HttpException(Response.error<Any>(403, "".toResponseBody()))
            }
            val playlist = PlaylistJson("Road Trip", "spotify:playlist:p1", null, OwnerJson("Sam"), null, null)
            return PageJson(listOf(playlist), null, 0, 1)
        }

        override suspend fun savedTracks(
            limit: Int,
            offset: Int,
        ) = PageJson(
            listOf(
                SavedTrackJson(TrackJson("Night Drive", "spotify:track:t1", true, ARTISTS, null, null)),
            ),
            null,
            0,
            1,
        )

        override suspend fun savedAlbums(
            limit: Int,
            offset: Int,
        ) = PageJson<SavedAlbumJson>(emptyList<SavedAlbumJson?>(), null, 0, 0)
    }
}
