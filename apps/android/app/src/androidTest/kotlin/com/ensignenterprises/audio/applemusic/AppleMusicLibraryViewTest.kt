package com.ensignenterprises.audio.applemusic

import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.ensignenterprises.audio.R
import com.ensignenterprises.audio.playback.AudibleOwner
import com.ensignenterprises.audio.streaming.SignInProblem
import com.ensignenterprises.audio.streaming.StreamingAccount
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class AppleMusicLibraryViewTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val scope = CoroutineScope(Dispatchers.Main)
    private val asked = mutableListOf<Any>()

    @After
    fun close() = scope.cancel()

    @Test
    fun expiredBuildStillExplainsAndRetriesFailedCredentialDeletion() {
        var attempts = 0
        rule.setContent {
            ExpiredMusicKit(StreamingAccount.Failed(SignInProblem.STORAGE)) { attempts++ }
        }
        rule.onNodeWithText(rule.activity.getString(R.string.apple_music_storage)).assertExists()
        rule.onNodeWithText(rule.activity.getString(R.string.apple_music_sign_out)).performClick()
        assertEquals(1, attempts)
    }

    private fun page(vararg rows: String) = """{"data":[${rows.joinToString()}]}"""

    private fun song(
        name: String,
        artist: String,
        catalogId: String,
    ) = """{"id":"l.$catalogId","attributes":
        {"name":"$name","artistName":"$artist","playParams":{"catalogId":"$catalogId"}}}"""

    /** Apple's answers, without a network. */
    private val apple =
        OkHttpClient
            .Builder()
            .addInterceptor { chain ->
                val path = chain.request().url.encodedPath
                val body =
                    when {
                        path.endsWith("/storefront") -> page("""{"id":"ca"}""")
                        path == "/v1/catalog/ca/search" ->
                            """{"results":{"songs":{"data":[
                                {"id":"42","type":"songs","attributes":{"name":"Sky"}}
                            ]}}}"""
                        path.endsWith("/tracks") -> page(song("Lantern", "Ana", "11"), song("Tides", "Ben", "12"))
                        path.endsWith("/albums") -> page(song("Harbour", "Ana", "77"))
                        else -> page("""{"id":"p.1","attributes":{"name":"Road trip"}}""")
                    }
                Response
                    .Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(body.toResponseBody())
                    .build()
            }.build()

    private val musicKit =
        object : AppleMusicSdk {
            override var onEvent: (AppleMusicEvent) -> Unit = {}

            override fun isPlaying() = false

            override fun appInstalled() = true

            override fun signInIntent(developerToken: String): Intent? = null

            override fun grant(data: Intent?) = AppleMusicGrant.Failed

            override fun play(
                kind: AppleMusicKind,
                catalogId: String,
            ) = asked.add(catalogId)

            override fun playSongs(catalogIds: List<String>) = asked.add(catalogIds)

            override fun pause() = Unit

            override fun resume() = Unit

            override fun tokensChanged() = Unit
        }

    private fun await(text: String) {
        rule.waitUntil(WAIT_MILLIS) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun catalogPlaysASongOutsideTheListenersLibrary() {
        val library = AppleMusicLibrary(apple, "developer", { "user" }, {})
        val playback = AppleMusicPlayback(musicKit, AudibleOwner(), scope)
        rule.setContent { MaterialTheme { AppleMusicLibraryView(library, playback, signOut = {}) } }
        rule.onNodeWithText("Catalog").performClick()
        rule.onNodeWithText("Song or artist").performTextInput("Artist")
        rule.onNodeWithText("Search").performClick()
        await("Sky")
        rule.onNodeWithText("Sky").performClick()
        assertEquals(listOf<Any>("42"), asked)
    }

    @Test
    fun aPlaylistOpensItsSongsAndClosingItReturnsToTheSameTab() {
        val library = AppleMusicLibrary(apple, "developer", { "user" }, {})
        val playback = AppleMusicPlayback(musicKit, AudibleOwner(), scope)
        val restoration = StateRestorationTester(rule)
        restoration.setContent { MaterialTheme { AppleMusicLibraryView(library, playback, signOut = {}) } }

        // A playlist the user never shared can only play as a list of songs.
        await("Road trip")
        rule.onNodeWithText("Road trip").performClick()
        await("Tides")
        rule.onNodeWithText("Tides").performClick()
        rule.onNodeWithText("Play").performClick()
        assertEquals(listOf<Any>(listOf("12"), listOf("11", "12")), asked)
        rule.onNodeWithText("Shuffle").performClick()
        assertEquals(listOf("11", "12"), (asked.last() as List<*>).map { it.toString() }.sorted())
        rule.onNodeWithContentDescription("Back").performClick()

        rule.onNodeWithText("Albums").performClick()
        await("Harbour")
        rule.onNodeWithText("Harbour").performClick()
        restoration.emulateSavedInstanceStateRestore()
        await("Tides")
        asked.clear()
        rule.onNodeWithText("Shuffle").assertDoesNotExist()
        rule.onNodeWithText("Play").performClick()
        assertEquals(listOf<Any>("77"), asked)
        rule.onNodeWithContentDescription("Back").performClick()
        rule.onNodeWithText("Albums").assertIsSelected()
    }

    private companion object {
        const val WAIT_MILLIS = 10_000L
    }
}
