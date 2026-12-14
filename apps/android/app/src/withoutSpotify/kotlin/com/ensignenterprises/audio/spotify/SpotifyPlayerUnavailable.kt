package com.ensignenterprises.audio.spotify

import android.app.Activity
import kotlinx.coroutines.CoroutineScope

/** A build without Spotify configuration ships without App Remote. */
@Suppress("UnusedParameter")
internal fun SpotifyServices.createPlayer(
    activity: Activity,
    scope: CoroutineScope,
): SpotifyPlayer? = null
