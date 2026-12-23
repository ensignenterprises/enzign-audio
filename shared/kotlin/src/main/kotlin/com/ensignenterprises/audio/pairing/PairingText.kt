package com.ensignenterprises.audio.pairing

internal object PairingText {
    const val APP_NAME = "Enzign Archive"
    const val PAIRING_REVOKED = "This device’s access was revoked."
    const val PAIRING_STORAGE = "Couldn’t open the saved pairing."
    const val PAIRING_NOT_APPROVED =
        "This phone wasn’t approved within a day, or the owner dismissed it. Ask for a new " +
            "invite."
    const val INVALID_QR = "Scan or paste a pairing link from Enzign Archive."
    const val PAIRING_TLS_FAILURE = "Couldn’t verify the server. Generate and scan a fresh QR on the server."
    const val PAIRING_REJECTED = "Pairing was rejected. Generate a new QR."
    const val PAIRING_UNAVAILABLE = "Couldn’t complete pairing. Check your connection and ask for a fresh invite."
    const val AWAITING_APPROVAL = "Ask the server’s owner to approve this phone. They’ll see this code:"
    const val CANCEL_PAIRING = "Cancel"
    const val PAIRING_REMOVAL_FAILED = "Couldn’t remove the saved profile. Try again."
    const val SAVED_PROFILES = "Profiles"
    const val UNNAMED_PROFILE = "Saved profile"
    const val ADMIN_PROFILE = "Admin"
    const val ACTIVE_PROFILE = "Active profile"
    const val ADD_PROFILE = "Add profile"
    const val PROFILE_LIMIT = "This device already has eight saved profiles."
    const val REMOVE_PROFILE = "Remove"
    const val REMOVE_PROFILE_CONFIRMATION = "Remove this profile from this device?"
    const val REMOTE_SERVER_LABEL = "Server %1\$s"
    const val ADMIN_SCREEN_LOCK_REQUIRED = "Set a device screen lock to switch to an admin."
    const val PROFILE_SWITCH_FAILED = "Couldn’t open the saved profile. Try again."
    const val HOUSEHOLD = "Household"
    const val ON_DEVICE_LIBRARY = "On this device"
    const val ON_DEVICE_HINT = "Music and audiobooks kept in this app"
    const val ADD_ON_DEVICE = "Play music on this device"
    const val ON_DEVICE_FAILED = "Couldn’t open the library on this device. Try again."
    const val DELETE_ON_DEVICE = "Delete"
    const val DELETE_ON_DEVICE_CONFIRMATION =
        "Delete all the music, audiobooks, playlists and saved places in this app? " +
            "The original files you added aren’t touched."
    const val SHARE_INVITE = "Share invite link"
    const val CANCEL = "Cancel"
}
