package com.ensignenterprises.audio.connection

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test

class PairingRecordTest {
    @Test
    fun readsTheEarlierHomeOnlyFormatAndRoundTrips() {
        SyntheticHttpsServer().use { home ->
            val legacy =
                """{"address":"${home.address}","pin":"${home.pin}","credential":"${home.credential}"}"""
            assertEquals(PairingRecord(lan = home.record), decodePairingRecord(legacy))

            val remote = RemoteConnection("tcMAIN", "privkey:secret")
            val both = PairingRecord(home.record, remote, PendingApproval("ABCD-EFGH-IJKL-MNOP", 42))
            assertEquals(both, decodePairingRecord(both.encode()))
            assertFalse("secret" in both.toString() || home.credential in both.toString())
        }
    }

    @Test
    fun rejectsEmptyOrUnknownRecords() {
        assertThrows(IllegalArgumentException::class.java) { PairingRecord() }
        assertThrows(IllegalArgumentException::class.java) { decodePairingRecord("""{"version":3}""") }
        assertThrows(IllegalArgumentException::class.java) { decodePairingRecord("""{"version":2}""") }
    }
}
