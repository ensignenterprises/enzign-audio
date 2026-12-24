package com.ensignenterprises.audio.welcome

import com.ensignenterprises.audio.connection.DeviceConnection
import com.ensignenterprises.audio.connection.NoTunnels
import com.ensignenterprises.audio.connection.PairingRecord
import com.ensignenterprises.audio.connection.RemoteConnection
import com.ensignenterprises.audio.pairing.LostConnection
import com.ensignenterprises.audio.pairing.PairingState
import com.ensignenterprises.audio.pairing.PairingText
import com.ensignenterprises.audio.pairing.message
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URI

class WelcomeRouteTest {
    @Test
    fun anUnpairedPhoneShowsTheWelcomePageUntilTheUserChoosesToConnect() {
        assertTrue(showsWelcome(PairingState.Unpaired(), connecting = false))
        assertTrue(showsWelcome(PairingState.Unpaired(LostConnection.REVOKED), connecting = false))
        assertFalse(showsWelcome(PairingState.Unpaired(), connecting = true))
    }

    @Test
    fun restoringASavedPairingNeverFlashesTheWelcomePage() {
        assertFalse(showsWelcome(PairingState.Restoring, connecting = false))
    }

    @Test
    fun aSavedPairingSkipsWelcomeEvenWhileApprovalIsPending() {
        val record = PairingRecord(remote = RemoteConnection("tcMAIN", "privkey:synthetic"))
        DeviceConnection(record, NoTunnels) { error("Unexpected revocation") }.use { connection ->
            assertFalse(showsWelcome(PairingState.AwaitingApproval(connection, "fingerprint"), connecting = false))
            assertFalse(showsWelcome(PairingState.Connected(connection), connecting = false))
        }
    }

    @Test
    fun backCannotLeaveWhileAPairingIsBeingRedeemed() {
        assertFalse(leavesConnectOnBack(pairingBusy = true))
        assertTrue(leavesConnectOnBack(pairingBusy = false))
    }

    @Test
    fun theServerLinkIsTheInstallGuideOnMain() {
        val link = URI(SERVER_INSTALL_URL)
        assertEquals("https", link.scheme)
        assertEquals("github.com", link.host)
        assertEquals("/ensignenterprises/enzign-audio/blob/main/deploy/README.md", link.path)
        assertNull(link.fragment)
        assertEquals("update", URI(SERVER_UPDATE_URL).fragment)
        assertNull(link.query)
    }

    @Test
    fun aLostPairingExplainsItself() {
        assertEquals(PairingText.PAIRING_REVOKED, LostConnection.REVOKED.message)
        assertEquals(PairingText.PAIRING_STORAGE, LostConnection.STORAGE.message)
        assertEquals(PairingText.PAIRING_NOT_APPROVED, LostConnection.NOT_APPROVED.message)
    }
}
