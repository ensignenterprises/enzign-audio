package com.ensignenterprises.audio.profile

import com.ensignenterprises.audio.api.models.ProfileRole
import com.ensignenterprises.audio.connection.DeviceConnection
import com.ensignenterprises.audio.connection.NoTunnels
import com.ensignenterprises.audio.connection.PairingRecord
import com.ensignenterprises.audio.connection.SyntheticHttpsServer
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import org.junit.Assert.assertEquals
import org.junit.Test

class PairedProfileTest {
    @Test
    fun readsTheProfileThisDeviceActsFor() {
        SyntheticHttpsServer().use { server ->
            val connection =
                DeviceConnection(PairingRecord(lan = server.record), NoTunnels) { error("Unexpected revocation") }
            server.enqueue(
                MockResponse().setHeader("Content-Type", "application/json").setBody(
                    """
                    {"deviceId":"fixture-device","profile":{"id":"fixture-profile","displayName":"Test Friend",
                      "role":"member","createdAt":"2026-01-02T03:04:05Z"}}
                    """.trimIndent(),
                ),
            )
            val me = runBlocking { connection.profiles.getMe() }
            assertEquals("Test Friend", me.profile.displayName)
            assertEquals(ProfileRole.member, me.profile.role)
            val request = server.request()
            assertEquals("/api/v1/me", request.path)
            assertEquals("Bearer ${server.credential}", request.getHeader("Authorization"))
        }
    }
}
