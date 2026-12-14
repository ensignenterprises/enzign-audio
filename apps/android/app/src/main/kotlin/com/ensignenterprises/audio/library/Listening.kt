package com.ensignenterprises.audio.library

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.ensignenterprises.audio.connection.DeviceConnection
import com.ensignenterprises.audio.favorites.ServerFavorites
import com.ensignenterprises.audio.progress.ServerListening

/** The profile's listening state that album and book screens read and change. */
internal class Listening(
    val history: ListeningHistory,
    val server: ServerListening,
    val favorites: ServerFavorites,
)

/** Loads the profile's favorites and progress from the server for this pairing. */
@Composable
internal fun rememberListening(connection: DeviceConnection): Listening {
    val context = LocalContext.current.applicationContext
    val listening =
        remember(connection) {
            val preferences = context.getSharedPreferences("shelf-" + connection.libraryKey, 0)
            val history = ListeningHistory(preferences)
            Listening(
                history,
                ServerListening(connection.progress, history, preferences),
                ServerFavorites(connection.favorites, { history.deviceFavorites }, history::forgetDeviceFavorites),
            )
        }
    LaunchedEffect(listening) { listening.favorites.refresh() }
    LaunchedEffect(listening) { listening.server.refresh() }
    return listening
}
