package com.ensignenterprises.audio.reader

import com.ensignenterprises.audio.platform.ShelfPreferences

internal class NarratorChoice(
    private val preferences: ShelfPreferences,
) {
    fun select(name: String) = preferences.update("voice" to name)

    fun resolve(available: List<String>): String? = preferredNarrator(available, preferences.getString("voice", null))
}
