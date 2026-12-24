package com.ensignenterprises.audio.playback

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSourceUtil
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.test.platform.app.InstrumentationRegistry
import com.ensignenterprises.audio.playback.saved.SavedAudio
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.InetAddress

@OptIn(UnstableApi::class)
class LibraryDataSourceTest {
    @get:Rule
    val folder = TemporaryFolder(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir)

    @Test
    fun anotherVersionOfTheFileNeverContinuesTheOldOne() =
        withServer { server, client, uri ->
            server.enqueue(file("0123456789", "\"first\""))
            server.enqueue(file("abcdefghij", "\"second\""))
            server.enqueue(file("abcdefghij", "\"second\""))
            val source = LibraryDataSource.Factory(client).createDataSource()
            assertEquals(10L, source.open(DataSpec(uri)))
            source.close()
            assertEquals(
                5L,
                source.open(
                    DataSpec
                        .Builder()
                        .setUri(uri)
                        .setPosition(5)
                        .build(),
                ),
            )
            val error =
                assertThrows(HttpDataSource.HttpDataSourceException::class.java) { source.read(ByteArray(5), 0, 5) }
            // The service prepares the track again after this one.
            assertEquals(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, error.reason)
            source.close()
            assertEquals(10L, LibraryDataSource.Factory(client).createDataSource().open(DataSpec(uri)))
            assertNull(server.takeRequest().getHeader("If-Range"))
            val resumed = server.takeRequest()
            assertEquals("bytes=5-", resumed.getHeader("Range"))
            assertEquals("\"first\"", resumed.getHeader("If-Range"))
        }

    @Test
    fun aSavedTrackNeedsNoDownload() =
        withServer { server, client, uri ->
            server.enqueue(file("0123456789", "\"first\""))
            repeat(2) {
                val saved = SavedAudio(folder.root, spare = 0)
                val source = LibraryDataSource.Factory(client, saved::track).createDataSource()
                assertEquals(10L, source.open(DataSpec(uri)))
                assertEquals("0123456789", String(DataSourceUtil.readToEnd(source)))
                source.close()
            }
            assertEquals(1, server.requestCount)
        }

    private fun file(
        body: String,
        tag: String,
    ) = MockResponse().setHeader("ETag", tag).setHeader("Accept-Ranges", "bytes").setBody(body)

    private fun withServer(test: (MockWebServer, OkHttpClient, Uri) -> Unit) {
        // Android refuses plain HTTP.
        val held = HeldCertificate.Builder().addSubjectAlternativeName("127.0.0.1").build()
        val certificates = HandshakeCertificates.Builder().heldCertificate(held)
        val keys = certificates.addTrustedCertificate(held.certificate).build()
        val client = OkHttpClient.Builder().sslSocketFactory(keys.sslSocketFactory(), keys.trustManager).build()
        MockWebServer().use { server ->
            server.useHttps(keys.sslSocketFactory(), false)
            server.start(InetAddress.getByName("127.0.0.1"), 0)
            test(server, client, Uri.parse("https://127.0.0.1:${server.port}/track"))
        }
    }
}
