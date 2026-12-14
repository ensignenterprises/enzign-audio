package com.ensignenterprises.audio.welcome

import com.ensignenterprises.audio.R
import com.ensignenterprises.audio.pairing.LostConnection
import com.ensignenterprises.audio.pairing.PairingState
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
    fun backCannotLeaveWhileAPairingIsBeingRedeemed() {
        assertFalse(leavesConnectOnBack(pairingBusy = true))
        assertTrue(leavesConnectOnBack(pairingBusy = false))
    }

    @Test
    fun theServerLinkIsTheNasInstallStepsOnMain() {
        val link = URI(SERVER_INSTALL_URL)
        assertEquals("https", link.scheme)
        assertEquals("github.com", link.host)
        assertEquals("/ensignenterprises/enzign-audio/blob/main/docs/architecture.md", link.path)
        assertEquals("install-on-a-nas", link.fragment)
        assertNull(link.query)
    }

    @Test
    fun aLostPairingExplainsItself() {
        assertEquals(R.string.pairing_revoked, LostConnection.REVOKED.message)
        assertEquals(R.string.pairing_storage, LostConnection.STORAGE.message)
    }
}
