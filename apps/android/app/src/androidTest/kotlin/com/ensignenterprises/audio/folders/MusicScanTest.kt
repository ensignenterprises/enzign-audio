package com.ensignenterprises.audio.folders

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Surface
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.ensignenterprises.audio.api.apis.LibraryApi
import com.ensignenterprises.audio.connection.PairedOrigin
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Rule
import org.junit.Test

class MusicScanTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun fullScanShowsMeasuredSongs() {
        val client =
            OkHttpClient
                .Builder()
                .addInterceptor { chain ->
                    val request = chain.request()
                    val full = request.method == "POST" && request.url.queryParameter("full") == "true"
                    val json =
                        if (full) {
                            """{"id":"one","state":"completed","startedAt":"2026-01-01T00:00:00Z",
                        "added":0,"updated":2,"removed":0,"unchanged":0,"skipped":0,"failedRoots":0,
                        "full":true,"discovered":2,"levelledTracks":2}"""
                        } else {
                            """{"setupNeeded":false,"roots":[]}"""
                        }
                    Response
                        .Builder()
                        .request(request)
                        .protocol(Protocol.HTTP_1_1)
                        .code(if (full) 202 else 200)
                        .message("synthetic")
                        .body(json.toResponseBody("application/json".toMediaType()))
                        .build()
                }.build()
        val api = PairedOrigin.api(client).createService(LibraryApi::class.java)
        rule.setContent {
            val scope = rememberCoroutineScope()
            val folders = remember { LibraryFolders(api, scope) }
            LaunchedEffect(folders) { folders.refresh() }
            Surface { Box(Modifier.safeDrawingPadding()) { LibraryFoldersScreen(api, folders) } }
        }
        val measure = "Full scan and measure loudness"
        val count = "2 songs with loudness data in this scan"
        rule.waitUntil(10000) { rule.onAllNodes(hasText(measure)).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText(measure).performScrollTo().performClick()
        rule.waitUntil(10000) { rule.onAllNodes(hasText(count)).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText(count).performScrollTo()
        rule.onNodeWithText("Scanning.", substring = true).assertDoesNotExist()
    }
}
