package com.ensignenterprises.audio.playback

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.net.InetAddress

@OptIn(UnstableApi::class)
class LibraryDataSourceTest {
    @Test
    fun anotherVersionOfTheFileNeverContinuesTheOldOne() {
        // Android refuses plain HTTP.
        val held = HeldCertificate.Builder().addSubjectAlternativeName("127.0.0.1").build()
        val certificates = HandshakeCertificates.Builder().heldCertificate(held)
        val keys = certificates.addTrustedCertificate(held.certificate).build()
        val client = OkHttpClient.Builder().sslSocketFactory(keys.sslSocketFactory(), keys.trustManager).build()
        MockWebServer().use { server ->
            server.useHttps(keys.sslSocketFactory(), false)
            server.start(InetAddress.getByName("127.0.0.1"), 0)
            server.enqueue(MockResponse().setHeader("ETag", "\"first\"").setBody("0123456789"))
            server.enqueue(MockResponse().setHeader("ETag", "\"second\"").setBody("abcdefghij"))
            server.enqueue(MockResponse().setHeader("ETag", "\"second\"").setBody("abcdefghij"))
            val uri = Uri.parse("https://127.0.0.1:${server.port}/track")
            val source = LibraryDataSource.Factory(client).createDataSource()
            assertEquals(10L, source.open(DataSpec(uri)))
            source.close()
            assertThrows(HttpDataSource.HttpDataSourceException::class.java) {
                source.open(
                    DataSpec
                        .Builder()
                        .setUri(uri)
                        .setPosition(5)
                        .build(),
                )
            }
            source.close()
            // The player prepares it again, from the start.
            assertEquals(10L, LibraryDataSource.Factory(client).createDataSource().open(DataSpec(uri)))
            assertNull(server.takeRequest().getHeader("If-Range"))
            val resumed = server.takeRequest()
            assertEquals("bytes=5-", resumed.getHeader("Range"))
            assertEquals("\"first\"", resumed.getHeader("If-Range"))
        }
    }
}
