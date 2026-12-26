package com.ensignenterprises.audio.applemusic

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import coil3.ImageLoader
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class AppleMusicPlayerBarTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun aFailureSaysWhyAndOffersARetry() {
        val item = AppleMusicItem("l.1", AppleMusicKind.ALBUM, "Album", "Band", null, "1440")
        val failed = AppleMusicPhase.Failed(AppleMusicPlayProblem.SUBSCRIPTION, 10)
        var retries = 0
        rule.setContent {
            MaterialTheme {
                AppleMusicPlayerBar(AppleMusicNowPlaying(item, failed), ImageLoader(rule.activity)) { retries++ }
            }
        }
        rule.onNodeWithText("Playing needs an active Apple Music subscription. (error 10)").assertIsDisplayed()
        rule.onNodeWithText("Retry").performClick()
        assertEquals(1, retries)
    }
}
