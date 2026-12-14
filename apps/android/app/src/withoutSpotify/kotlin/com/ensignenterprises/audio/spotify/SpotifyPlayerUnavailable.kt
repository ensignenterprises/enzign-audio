package com.ensignenterprises.audio.spotify

import android.app.Activity
import kotlinx.coroutines.CoroutineScope

/** A build without Spotify configuration ships without App Remote. */
@Suppress("FunctionOnlyReturningConstant", "UNUSED_PARAMETER")
internal fun SpotifyServices.createPlayer(
    activity: Activity,
    scope: CoroutineScope,
): SpotifyPlayer? = null
