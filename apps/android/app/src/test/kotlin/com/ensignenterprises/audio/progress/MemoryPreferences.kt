package com.ensignenterprises.audio.progress

import android.content.SharedPreferences

private typealias Listener = SharedPreferences.OnSharedPreferenceChangeListener

/** An in-memory SharedPreferences for JVM tests. */
internal class MemoryPreferences(
    initial: Map<String, Any> = emptyMap(),
) : SharedPreferences {
    val values = initial.toMutableMap()

    override fun getAll(): Map<String, *> = values.toMap()

    override fun getString(
        key: String,
        defValue: String?,
    ) = values[key] as? String ?: defValue

    override fun getStringSet(
        key: String,
        defValues: Set<String>?,
    ) = defValues

    override fun getInt(
        key: String,
        defValue: Int,
    ) = values[key] as? Int ?: defValue

    override fun getLong(
        key: String,
        defValue: Long,
    ) = values[key] as? Long ?: defValue

    override fun getFloat(
        key: String,
        defValue: Float,
    ) = values[key] as? Float ?: defValue

    override fun getBoolean(
        key: String,
        defValue: Boolean,
    ) = values[key] as? Boolean ?: defValue

    override fun contains(key: String) = key in values

    override fun edit(): SharedPreferences.Editor = Editor()

    override fun registerOnSharedPreferenceChangeListener(listener: Listener) = Unit

    override fun unregisterOnSharedPreferenceChangeListener(listener: Listener) = Unit

    private inner class Editor : SharedPreferences.Editor {
        private val changes = mutableMapOf<String, Any?>()

        override fun putString(
            key: String,
            value: String?,
        ) = apply { changes[key] = value }

        override fun putStringSet(
            key: String,
            values: Set<String>?,
        ) = apply { changes[key] = values }

        override fun putInt(
            key: String,
            value: Int,
        ) = apply { changes[key] = value }

        override fun putLong(
            key: String,
            value: Long,
        ) = apply { changes[key] = value }

        override fun putFloat(
            key: String,
            value: Float,
        ) = apply { changes[key] = value }

        override fun putBoolean(
            key: String,
            value: Boolean,
        ) = apply { changes[key] = value }

        override fun remove(key: String) = apply { changes[key] = null }

        override fun clear() = apply { values.keys.forEach { changes[it] = null } }

        override fun commit(): Boolean {
            apply()
            return true
        }

        override fun apply() {
            changes.forEach { (key, value) -> if (value == null) values.remove(key) else values[key] = value }
        }
    }
}
