package com.ensignenterprises.audio.household

import com.ensignenterprises.audio.api.models.Device
import com.ensignenterprises.audio.api.models.DeviceStatus
import com.ensignenterprises.audio.api.models.ProfileRole
import com.ensignenterprises.audio.connection.DeviceConnection
import com.ensignenterprises.audio.connection.NoTunnels
import com.ensignenterprises.audio.connection.PairingRecord
import com.ensignenterprises.audio.connection.SyntheticHttpsServer
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.OffsetDateTime

class HouseholdTest {
    @Test
    fun inviteOnlyMatchesNewDevicesForTheInvitedProfile() {
        val old = device("old", "target")
        val other = device("other", "other-profile")
        val arrived = device("arrived", "target")
        val watcher = InviteArrival("target", listOf(old))
        assertNull(watcher.find(listOf(old, other)))
        assertEquals(arrived, watcher.find(listOf(old, other, arrived)))
        val snapshot = HouseholdSnapshot(devices = listOf(old, other, arrived.copy(status = DeviceStatus.approved)))
        assertEquals(2, snapshot.pendingCount)
        assertEquals(listOf(old, arrived.copy(status = DeviceStatus.approved)), snapshot.devicesFor("target"))
    }

    @Test
    fun homeInviteForcesFiveMinutesAndAwayUsesSelectedDuration() =
        runBlocking {
            SyntheticHttpsServer().use { server ->
                DeviceConnection(PairingRecord(lan = server.record), NoTunnels) {}.use { connection ->
                    val household = Household(connection.profiles, connection.devices)
                    server.enqueue(MockResponse().setBody(PROFILE))
                    val profile = household.create("Reader", ProfileRole.member)
                    server.request()
                    for ((homeOnly, expectedMinutes) in listOf(true to 5, false to 60)) {
                        server.enqueue(MockResponse().setBody(INVITE))
                        household.invite(profile, homeOnly, 60)
                        val request = server.request()
                        assertEquals("/api/v1/devices/pairings", request.path)
                        val body = request.body.readUtf8()
                        assertTrue(body.contains("\"profileName\":\"Reader\""))
                        assertTrue(body.contains("\"validMinutes\":$expectedMinutes"))
                    }
                }
            }
        }

    @Test
    fun countdownExtendsPastAnHour() {
        assertEquals("04:59", inviteCountdown(299))
        assertEquals("23:59:59", inviteCountdown(86_399))
    }

    private fun device(
        id: String,
        profileId: String,
    ) = Device(id, "Fixture device", profileId, date, DeviceStatus.pending, fingerprint = "ABCD-EFGH")

    private companion object {
        const val DATE = "2026-01-01T00:00:00Z"
        const val PROFILE = """{"id":"test","displayName":"Reader","role":"member","createdAt":"$DATE"}"""
        const val INVITE = """{"link":"fixture","address":"fixture","code":"fixture","expiresAt":"$DATE"}"""
        val date: OffsetDateTime = OffsetDateTime.parse(DATE)
    }
}
