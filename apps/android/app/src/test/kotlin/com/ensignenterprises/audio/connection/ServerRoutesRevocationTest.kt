package com.ensignenterprises.audio.connection

import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import org.junit.Assert.assertEquals
import org.junit.Test

class ServerRoutesRevocationTest {
    // The repository closes the routes as soon as it hears of a 401. Closing
    // before the caller has the response used to cancel that very call, so the
    // caller saw "Canceled" instead of the 401.
    @Test
    fun closingOnUnauthorizedStillDeliversThe401() {
        SyntheticHttpsServer().use { server ->
            var routes: ServerRoutes? = null
            var revocations = 0
            routes =
                ServerRoutes(PairingRecord(lan = server.record), NoTunnels) {
                    revocations++
                    requireNotNull(routes).close()
                }
            server.enqueue(MockResponse().setResponseCode(401))
            val request = Request.Builder().url(PairedOrigin.mediaUrl("/api/v1/me")).build()

            val code =
                routes.client
                    .newCall(request)
                    .execute()
                    .use { it.code }

            assertEquals(401, code)
            assertEquals(1, revocations)
        }
    }

    @Test
    fun readingTheBodyAsAStringAlsoReportsRevocation() {
        SyntheticHttpsServer().use { server ->
            var revocations = 0
            val routes = ServerRoutes(PairingRecord(lan = server.record), NoTunnels) { revocations++ }
            server.enqueue(MockResponse().setResponseCode(401).setBody("{}"))
            val request = Request.Builder().url(PairedOrigin.mediaUrl("/api/v1/me")).build()

            val body =
                requireNotNull(
                    routes.client
                        .newCall(request)
                        .execute()
                        .body,
                )
            assertEquals("{}", body.string())

            assertEquals(1, revocations)
            routes.close()
        }
    }
}
