package com.financeapp.data.repository

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Properties

class DesktopPreferencesStore(
    // Injectable so tests can use a temp file instead of the real ~/.financeapp.
    private val prefsFile: File = File(System.getProperty("user.home"), ".financeapp/preferences.properties")
) : PreferencesStore {

    private val properties = Properties()
    private val mutex = Mutex()

    init {
        prefsFile.parentFile?.mkdirs()
        if (prefsFile.exists()) {
            prefsFile.inputStream().use { properties.load(it) }
        }
    }

    override suspend fun getString(key: String): String? = mutex.withLock {
        properties.getProperty(key)
    }

    override suspend fun putString(key: String, value: String) = mutex.withLock {
        withContext(Dispatchers.IO) {
            properties.setProperty(key, value)
            save()
        }
    }

    override suspend fun remove(key: String) = mutex.withLock {
        withContext(Dispatchers.IO) {
            properties.remove(key)
            save()
        }
    }

    /** Crash-safe replace, so a power cut mid-save can't empty the preferences (TODO 0.47). */
    private fun save() {
        val bytes = java.io.ByteArrayOutputStream().also { properties.store(it, null) }.toByteArray()
        com.financeapp.security.DurableFile.write(prefsFile, bytes, ownerOnly = true)
    }
}
