package com.ensignenterprises.audio.household

import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.ensignenterprises.audio.api.apis.DevicesApi
import com.ensignenterprises.audio.api.apis.ProfilesApi
import com.ensignenterprises.audio.connection.PairedOrigin
import com.ensignenterprises.audio.platform.SecureInvite
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean

class HouseholdScreenTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun createsProfileShowsSecureInviteAndApprovesArrivingDevice() {
        val arrived = AtomicBoolean()
        val approved = AtomicBoolean()
        var shared: String? = null
        val api = PairedOrigin.api(fixtureClient(arrived, approved))
        val household = Household(api.createService(ProfilesApi::class.java), api.createService(DevicesApi::class.java))
        rule.setContent {
            MaterialTheme {
                Surface {
                    HouseholdScreen(household, {}, { shared = it }, protectInvite = { SecureInvite() })
                }
            }
        }

        rule.waitUntil(10_000) {
            rule.onAllNodes(hasContentDescription("New profile")).fetchSemanticsNodes().isNotEmpty() &&
                rule.onAllNodes(hasText("Fixture Admin")).fetchSemanticsNodes().isNotEmpty()
        }
        rule.onNodeWithContentDescription("New profile").performClick()
        rule.onNodeWithText("Name").performTextInput("Fixture Member")
        rule.onNodeWithText("Invite").performClick()
        rule.waitUntil(10_000) {
            rule.onAllNodes(hasContentDescription("Pairing QR code")).fetchSemanticsNodes().isNotEmpty()
        }
        rule.onNodeWithContentDescription("Pairing QR code").assertIsDisplayed()
        rule.runOnIdle {
            assertTrue(rule.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
            assertNull(shared)
        }
        rule.onNodeWithContentDescription("Share link").performClick()
        rule.runOnIdle { assertEquals(SYNTHETIC_LINK, shared) }

        arrived.set(true)
        rule.waitUntil(10_000) {
            rule.onAllNodes(hasText("ABCD-EFGH-IJKL-MNOP")).fetchSemanticsNodes().isNotEmpty()
        }
        rule.onNodeWithText("Approve").performClick()
        rule.waitUntil(10_000) {
            approved.get() && rule.onAllNodes(hasContentDescription("Close invite")).fetchSemanticsNodes().isEmpty()
        }
        rule.onNodeWithContentDescription("Close invite").assertDoesNotExist()
        rule.runOnIdle {
            assertFalse(rule.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
        }
    }

    private fun fixtureClient(
        arrived: AtomicBoolean,
        approved: AtomicBoolean,
    ): OkHttpClient =
        OkHttpClient
            .Builder()
            .addInterceptor { chain ->
                val request = chain.request()
                val path = request.url.encodedPath
                val (status, json) =
                    when {
                        path.endsWith("/profiles") && request.method == "GET" ->
                            200 to """{"items":[$ADMIN]}"""
                        path.endsWith("/profiles") && request.method == "POST" ->
                            201 to MEMBER
                        path.endsWith("/devices/pairings") ->
                            201 to INVITE
                        path.endsWith("/devices") ->
                            200 to """{"items":[${if (arrived.get()) DEVICE else ""}]}"""
                        path.endsWith("/devices/fixture-phone/approval") -> {
                            approved.set(true)
                            204 to ""
                        }
                        else -> 404 to "{}"
                    }
                Response
                    .Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .code(status)
                    .message("Synthetic fixture")
                    .body(json.toResponseBody("application/json".toMediaType()))
                    .build()
            }.build()

    private companion object {
        const val SYNTHETIC_LINK = "enzign-audio://pair?addr=synthetic&code=synthetic"
        const val DATE = "2026-01-01T00:00:00Z"
        const val ADMIN =
            """{"id":"fixture-admin","displayName":"Fixture Admin","role":"admin","createdAt":"$DATE"}"""
        const val MEMBER =
            """{"id":"fixture-member","displayName":"Fixture Member","role":"member","createdAt":"$DATE"}"""
        const val INVITE =
            """{"link":"$SYNTHETIC_LINK","address":"synthetic","code":"synthetic","expiresAt":"2099-01-01T00:00:00Z"}"""
        const val DEVICE =
            """{"id":"fixture-phone","name":"Fixture Phone","profileId":"fixture-member",""" +
                """"pairedAt":"$DATE","status":"pending","fingerprint":"ABCD-EFGH-IJKL-MNOP"}"""
    }
}
