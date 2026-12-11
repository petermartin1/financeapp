package com.financeapp.test

import com.financeapp.data.repository.PreferencesStore

/** In-memory [PreferencesStore] for tests (the real one writes ~/.financeapp/preferences.properties). */
class MapPreferencesStore : PreferencesStore {
    val values = mutableMapOf<String, String>()
    override suspend fun getString(key: String) = values[key]
    override suspend fun putString(key: String, value: String) { values[key] = value }
    override suspend fun remove(key: String) { values.remove(key) }
}
