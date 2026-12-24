package com.ensignenterprises.audio.updates

import com.ensignenterprises.audio.api.models.ServerUpdate

/** Says in one sentence where the server's update stands. Keep in step with UpdateText.swift. */
internal fun UpdateSnapshot.headline(): String {
    val update = update
    return when {
        !supported || update?.state == ServerUpdate.State.off -> "This server can’t update itself yet."
        installing && !answering -> "The server is restarting. This can take a few minutes."
        !answering -> "Your server isn’t answering."
        update == null || update.state == ServerUpdate.State.checking -> "Looking for a new version…"
        installing -> step(update)
        update.state == ServerUpdate.State.available -> "Version ${update.version} is ready."
        update.state == ServerUpdate.State.current -> "Your server is up to date."
        else -> problem(update.problem)
    }
}

private fun step(update: ServerUpdate) =
    when (update.step) {
        "downloading" -> "Downloading version ${update.version}…"
        "backing-up" -> "Backing up the server…"
        "testing" -> "Trying the new version…"
        "restarting" -> "Restarting the server…"
        "rolling-back" -> "Going back to the previous version…"
        else -> "Updating the server…"
    }

private fun problem(problem: String?) =
    when (problem) {
        null -> "Looking for a new version…"
        "not-verified" -> "The newest version couldn’t be verified, so the server refused it."
        "not-set-up" -> "This server is set to a fixed version, so it gets no updates."
        else -> "The server couldn’t look for a new version. Try again later."
    }

/** Explains an update that didn't work, until another one does. */
internal fun UpdateSnapshot.setback(): String? {
    val last = update?.last?.takeUnless { busy } ?: return null
    return when (last.outcome) {
        "installed" -> null
        "rolled-back" ->
            "Version ${last.version} didn’t work, so the server went back to the one before. Nothing was lost."
        else -> "The update to ${last.version} couldn’t start. Nothing was changed."
    }
}
