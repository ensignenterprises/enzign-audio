package com.ensignenterprises.audio.platform

import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow

internal class AndroidPreferences(
    private val source: SharedPreferences,
) : ShelfPreferences {
    override val keys: Set<String> get() = source.all.keys

    override val changes = callbackFlow {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> trySend(Unit) }
        source.registerOnSharedPreferenceChangeListener(listener)
        trySend(Unit)
        awaitClose { source.unregisterOnSharedPreferenceChangeListener(listener) }
    }.buffer(Channel.CONFLATED)

    override fun getString(
        key: String,
        default: String?,
    ): String? = source.getString(key, default)

    override fun getBoolean(
        key: String,
        default: Boolean,
    ): Boolean = source.getBoolean(key, default)

    override fun getLong(
        key: String,
        default: Long,
    ): Long = source.getLong(key, default)

    override fun getFloat(
        key: String,
        default: Float,
    ): Float = source.getFloat(key, default)

    override fun update(vararg values: Pair<String, Any?>) {
        source.edit {
            for ((key, value) in values) {
                when (value) {
                    null -> remove(key)
                    is String -> putString(key, value)
                    is Boolean -> putBoolean(key, value)
                    is Long -> putLong(key, value)
                    is Float -> putFloat(key, value)
                    else -> error("Unsupported preference value")
                }
            }
        }
    }
}
