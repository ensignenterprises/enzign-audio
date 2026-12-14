package com.ensignenterprises.audio.library

import com.ensignenterprises.audio.favorites.ServerFavorites
import com.ensignenterprises.audio.progress.ServerListening

/** The profile's listening state that album and book screens read and change. */
internal class Listening(
    val history: ListeningHistory,
    val server: ServerListening,
    val favorites: ServerFavorites,
)
