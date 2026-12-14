package com.ensignenterprises.audio.spotify

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.spotify.android.appremote.api.SpotifyAppRemote

private const val SPOTIFY_PACKAGE = "com.spotify.music"
private const val GET_SPOTIFY = "https://play.google.com/store/apps/details?id=$SPOTIFY_PACKAGE"

internal fun spotifyInstalled(context: Context) = SpotifyAppRemote.isSpotifyInstalled(context)

/** Opens [item] in the Spotify app, or on Spotify's website when the app isn't installed. */
internal fun openInSpotify(
    context: Context,
    item: SpotifyItem,
) {
    val target = if (spotifyInstalled(context)) item.uri else item.link ?: return
    view(context, Uri.parse(target))
}

/** The brand guidelines' closing link: open the Spotify app, or get it when it isn't installed. */
internal fun openSpotifyApp(context: Context) {
    val launch = context.packageManager.getLaunchIntentForPackage(SPOTIFY_PACKAGE)
    if (launch != null) {
        start(context, launch)
    } else {
        view(context, Uri.parse(GET_SPOTIFY))
    }
}

private fun view(
    context: Context,
    uri: Uri,
) = start(context, Intent(Intent.ACTION_VIEW, uri))

private fun start(
    context: Context,
    intent: Intent,
) {
    try {
        context.startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        // Nothing on this phone can open it.
    }
}
