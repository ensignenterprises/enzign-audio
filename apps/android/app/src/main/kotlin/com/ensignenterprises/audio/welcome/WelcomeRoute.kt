package com.ensignenterprises.audio.welcome

import com.ensignenterprises.audio.pairing.PairingState

/**
 * Whether the welcome page is up. It shows whenever the phone isn't paired, until
 * the user chooses to connect; from then the QR pairing flow takes over. Restoring
 * a saved pairing and a paired phone never show it.
 */
internal fun showsWelcome(
    state: PairingState,
    connecting: Boolean,
): Boolean = state is PairingState.Unpaired && !connecting

/** The page that explains how to run a server: the NAS install steps, on the main branch. */
internal const val SERVER_INSTALL_URL =
    "https://github.com/ensignenterprises/enzign-audio/blob/main/docs/architecture.md#install-on-a-nas"
