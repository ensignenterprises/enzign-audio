package com.ensignenterprises.audio.connection

import com.ensignenterprises.audio.api.models.SystemInfo

/** Whether this app and the paired server are close enough in age to work together, if the server answers. */
internal enum class ServerFit { OK, SERVER_TOO_OLD, APP_TOO_OLD, NO_ANSWER }

/**
 * The server's `apiRevision` this app needs. Raise it, here and in ServerFit.swift,
 * when the app starts to depend on something an older server lacks. 0 also accepts
 * servers from before they reported a revision.
 */
private const val NEEDED_REVISION = 0
private const val API_VERSION = "v1"

internal fun serverFit(
    info: SystemInfo,
    needed: Int = NEEDED_REVISION,
): ServerFit =
    when {
        API_VERSION !in info.apiVersions -> ServerFit.APP_TOO_OLD
        (info.apiRevision ?: 0) < needed -> ServerFit.SERVER_TOO_OLD
        else -> ServerFit.OK
    }

/** What to tell this person; only an [owner] can update the server. */
internal fun ServerFit.message(owner: Boolean): String? =
    when (this) {
        ServerFit.OK, ServerFit.NO_ANSWER -> null
        ServerFit.APP_TOO_OLD -> "This app is too old for your server. Update the app to keep using it."
        ServerFit.SERVER_TOO_OLD ->
            "Your server is older than this app, so some features won’t work. " +
                if (owner) "Update the server to fix this." else "Ask its owner to update it."
    }
