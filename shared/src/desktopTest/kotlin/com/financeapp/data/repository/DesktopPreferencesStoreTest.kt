package com.financeapp.data.repository

import kotlinx.coroutines.test.runTest
import java.io.File
import java.nio.file.Files
import kotlin.test.*

class DesktopPreferencesStoreTest {

    private lateinit var dir: File
    private lateinit var file: File

    @BeforeTest fun setUp() {
        dir = Files.createTempDirectory("prefs-test").toFile()
        file = File(dir, "nested/preferences.properties")
    }

    @AfterTest fun tearDown() { dir.deleteRecursively() }

    @Test
    fun `a fresh install has no preferences and creates the folder`() = runTest {
        val store = DesktopPreferencesStore(file)
        assertNull(store.getString("theme_mode"))
        assertTrue(file.parentFile.isDirectory)
    }

    @Test
    fun `saved preferences survive a restart`() = runTest {
        DesktopPreferencesStore(file).putString("theme_mode", "DARK")
        DesktopPreferencesStore(file).putString("dashboard_config", "a=b, c:d")   // characters properties escape

        val reopened = DesktopPreferencesStore(file)
        assertEquals("DARK", reopened.getString("theme_mode"))
        assertEquals("a=b, c:d", reopened.getString("dashboard_config"))
    }

    @Test
    fun `a removed preference stays removed after a restart`() = runTest {
        val store = DesktopPreferencesStore(file)
        store.putString("theme_mode", "DARK")
        store.putString("keep", "1")
        store.remove("theme_mode")

        val reopened = DesktopPreferencesStore(file)
        assertNull(reopened.getString("theme_mode"))
        assertEquals("1", reopened.getString("keep"))
    }
}
