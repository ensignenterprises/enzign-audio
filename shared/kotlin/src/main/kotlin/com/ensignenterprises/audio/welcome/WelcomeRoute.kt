package com.ensignenterprises.audio.welcome

import com.ensignenterprises.audio.pairing.PairingState

/**
 * Whether the welcome page is up. It shows whenever the phone isn't paired, until
 * the user chooses to connect. Pending approval, restoring a saved pairing and
 * already paired connections all have their own screens.
 */
internal fun showsWelcome(
    state: PairingState,
    connecting: Boolean,
): Boolean = state is PairingState.Unpaired && !connecting

/**
 * Back from the pairing flow returns to the welcome page, except while a pairing is
 * being redeemed: that work keeps running, and leaving would let it finish unseen.
 */
internal fun leavesConnectOnBack(pairingBusy: Boolean): Boolean = !pairingBusy

/** The page that explains how to run a server, on the main branch. */
internal const val SERVER_INSTALL_URL = "https://github.com/ensignenterprises/enzign-audio/blob/main/deploy/README.md"

/** Where that page explains how to update one. */
internal const val SERVER_UPDATE_URL = "$SERVER_INSTALL_URL#update"
